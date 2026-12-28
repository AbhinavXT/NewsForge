package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.research.QuarterFigures
import com.abhinavxt.newsforge.core.research.ResultFigures
import com.abhinavxt.newsforge.core.research.ResultFiling
import com.abhinavxt.newsforge.core.research.Segments
import com.abhinavxt.newsforge.data.net.NseFilingsClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId

/** What one look at NSE for a company's last ended quarter found. */
enum class ResultsCheckOutcome {
    /** NSE did not answer, for the list or a filing on it. */
    FAILED,

    /** The quarter is not filed yet, or its filing cannot be read. */
    NOT_YET,

    /** The quarter is held, and so is the year before where NSE has it. */
    HELD,
}

/**
 * The headline figures of followed companies' quarters, read from the filings at NSE and kept in [folder].
 * A filing is downloaded once. A revised one replaces what it revises if it is seen, but a quarter that is in is
 * not looked at again, so later revisions are left unread. At most [MOST_A_DAY] requests go to NSE in a day,
 * [KEPT_FOR_HOURLY] of them only for companies in their busy hours.
 */
class ResultsRepository(
    private val nse: NseFilingsClient,
    private val folder: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val file = File(folder, "results.jsonl")
    private val bookState = MutableStateFlow<Map<String, List<QuarterFigures>>>(emptyMap())
    private val writing = Mutex()
    private var loaded = false
    /** The day, in India, how many requests went out on it, and how many of those outside busy hours. */
    private val countFile = File(folder, "results-requests.txt")
    private val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * How often each filing has failed to come, and when last. At [GIVE_UP] the year before is not asked for again,
     * and the new quarter only once a day. A revision has a new address.
     */
    private val failures = java.util.concurrent.ConcurrentHashMap<String, Failures>()
    private val failuresFile = File(folder, "results-failed.txt")

    val book: StateFlow<Map<String, List<QuarterFigures>>> = bookState.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        writing.withLock {
            if (loaded) return@withLock
            val lines = if (file.exists()) file.readLines().mapNotNull(ResultFigures::decode) else emptyList()
            bookState.value = bounded(lines)
            if (failuresFile.exists()) for (line in failuresFile.readLines()) {
                val parts = line.split(' ', limit = 3)
                if (parts.size < 3) continue
                failures[parts[2]] = Failures(parts[0].toIntOrNull() ?: continue, parts[1].toLongOrNull() ?: continue)
            }
            loaded = true
        }
    }

    /** Asks NSE for the last quarter to have ended and the same quarter a year before. Older quarters are not read. */
    suspend fun check(symbol: String, hourly: Boolean = false): ResultsCheckOutcome = withContext(Dispatchers.IO) {
        load()
        val key = symbol.trim().uppercase()
        if (!spend(hourly)) return@withContext ResultsCheckOutcome.FAILED
        val rows = nse.list("integrated-filing-results?index=equities&symbol=${URLEncoder.encode(key, "UTF-8")}")
            ?: return@withContext ResultsCheckOutcome.FAILED
        val wanted = Segments.wanted(Segments.filings(rows).filter { it.symbol == key })
        val newest = wanted.firstOrNull()
        if (newest == null || newest.quarter != ended()) return@withContext ResultsCheckOutcome.NOT_YET
        // The year before first, so the new quarter is not seen without it.
        val answered = wanted.asReversed().map { read(it, current = it == newest, hourly) }.all { it }
        when {
            !answered -> ResultsCheckOutcome.FAILED
            held(newest) -> ResultsCheckOutcome.HELD
            else -> ResultsCheckOutcome.NOT_YET
        }
    }

    /**
     * For a company's page: asks at most once while the app runs, and not when the quarter is held. When NSE did not
     * answer it may be asked again, but not for an hour, restarts included.
     */
    suspend fun ensure(symbol: String) {
        load()
        val key = symbol.trim().uppercase()
        val quarter = ended()
        // Kept among the filings' failures, under a name no address can have.
        val page = "page:$key"
        if (failures[page]?.let { clock() - it.at in 0 until PAGE_RETRY_MS } == true) return
        if (bookState.value[key].orEmpty().any { it.quarterEnd == quarter } || !asked.add(key)) return
        var answered = false
        try {
            answered = check(key) != ResultsCheckOutcome.FAILED
            if (!answered) failed(page, 1)
        } finally {
            // Leaving the page part-way counts as not asked.
            if (!answered) asked.remove(key)
        }
    }

    /** The last quarter to have ended by now. */
    fun ended() = Segments.ended(today())

    private fun today() = Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate()

    /** Counts one request against the day's allowance; false when it is used up. */
    private suspend fun spend(hourly: Boolean): Boolean = writing.withLock {
        val day = today().toString()
        val saved = if (countFile.exists()) countFile.readText().split(' ') else emptyList()
        fun number(i: Int) = if (saved.getOrNull(0) == day) saved.getOrNull(i)?.toIntOrNull() ?: 0 else 0
        val count = number(1)
        val slow = number(2)
        if (count >= MOST_A_DAY || !hourly && slow >= MOST_A_DAY - KEPT_FOR_HOURLY) return@withLock false
        folder.mkdirs()
        countFile.writeText("$day ${count + 1} ${if (hourly) slow else slow + 1}")
        true
    }

    /** False when NSE did not answer and the filing is worth asking for again. */
    private suspend fun read(filing: ResultFiling, current: Boolean, hourly: Boolean): Boolean {
        if (held(filing)) return true
        val failed = failures[filing.url]
        if (failed != null && failed.count >= GIVE_UP) {
            // The archive may be down or the file late: the new quarter is worth another try a day on.
            if (!current || clock() - failed.at in 0 until RETRY_MS) return true
        }
        if (!spend(hourly)) return false
        val bytes = nse.get(filing.url) ?: return failed(filing.url, 1) >= GIVE_UP
        val figures = ResultFigures.parse(bytes, filing)
        // One that cannot be read will not read any better next time.
        if (figures == null) failed(filing.url, GIVE_UP) else keep(figures)
        return true
    }

    private suspend fun failed(url: String, times: Int): Int = writing.withLock {
        val count = (failures[url]?.count ?: 0) + times
        val at = clock()
        failures[url] = Failures(count, at)
        folder.mkdirs()
        // Appended, the later line standing; started afresh if it ever grows long.
        if (failuresFile.length() > MOST_FAILURE_BYTES) failuresFile.delete()
        failuresFile.appendText("\n$count $at $url")
        count
    }

    private fun held(filing: ResultFiling) = bookState.value[filing.symbol].orEmpty()
        .any { it.quarterEnd == filing.quarter && it.consolidated == filing.consolidated && it.filedAt >= filing.filedAt }

    private suspend fun keep(figures: QuarterFigures) = writing.withLock {
        val next = bounded(bookState.value.values.flatten() + figures)
        folder.mkdirs()
        // Written whole beside the old one and swapped in, so being stopped leaves one of the two.
        val part = File(folder, "${file.name}.part")
        part.writeText(next.values.flatten().joinToString("") { ResultFigures.encode(it) + "\n" })
        if (!part.renameTo(file)) part.delete()
        bookState.value = next
    }

    /** The later line of a quarter stands; each company keeps its newest few, and the file its newest overall. */
    private fun bounded(entries: List<QuarterFigures>): Map<String, List<QuarterFigures>> = entries
        .associateBy { Triple(it.symbol, it.quarterEnd, it.consolidated) }.values
        .groupBy { it.symbol }.values
        .flatMap { it.sortedByDescending(QuarterFigures::quarterEnd).take(PER_SYMBOL) }
        .sortedByDescending { it.filedAt }.take(MOST)
        .groupBy { it.symbol }

    private class Failures(val count: Int, val at: Long)

    private companion object {
        const val PER_SYMBOL = 6
        const val GIVE_UP = 3
        const val PAGE_RETRY_MS = 60L * 60 * 1000
        const val RETRY_MS = 24L * 60 * 60 * 1000
        const val MOST_A_DAY = 150
        const val KEPT_FOR_HOURLY = 60
        const val MOST_FAILURE_BYTES = 100_000L
        const val MOST = 600
        val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    }
}
