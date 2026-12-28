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
 * A filing is downloaded once; a revised one replaces what it revises.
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
    private val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Filings that could not be read, so they are not downloaded again while the app runs. */
    private val unreadable = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    val book: StateFlow<Map<String, List<QuarterFigures>>> = bookState.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        writing.withLock {
            if (loaded) return@withLock
            val lines = if (file.exists()) file.readLines().mapNotNull(ResultFigures::decode) else emptyList()
            bookState.value = bounded(lines)
            loaded = true
        }
    }

    /** Asks NSE for the last quarter to have ended and the same quarter a year before. Older quarters are not read. */
    suspend fun check(symbol: String): ResultsCheckOutcome = withContext(Dispatchers.IO) {
        load()
        val key = symbol.trim().uppercase()
        val rows = nse.list("integrated-filing-results?index=equities&symbol=${URLEncoder.encode(key, "UTF-8")}")
            ?: return@withContext ResultsCheckOutcome.FAILED
        val wanted = Segments.wanted(Segments.filings(rows).filter { it.symbol == key })
        val newest = wanted.firstOrNull()
        if (newest == null || newest.quarter != ended()) return@withContext ResultsCheckOutcome.NOT_YET
        // The year before first, so the new quarter is not seen without it.
        val answered = wanted.asReversed().map { read(it) }.all { it }
        when {
            !answered -> ResultsCheckOutcome.FAILED
            held(newest) -> ResultsCheckOutcome.HELD
            else -> ResultsCheckOutcome.NOT_YET
        }
    }

    /** For a company's page: asks at most once while the app runs, unless NSE did not answer, and not when the quarter is held. */
    suspend fun ensure(symbol: String) {
        load()
        val key = symbol.trim().uppercase()
        val quarter = ended()
        if (bookState.value[key].orEmpty().any { it.quarterEnd == quarter } || !asked.add(key)) return
        var answered = false
        try {
            answered = check(key) != ResultsCheckOutcome.FAILED
        } finally {
            // Leaving the page part-way counts as not asked.
            if (!answered) asked.remove(key)
        }
    }

    /** The last quarter to have ended by now. */
    fun ended() = Segments.ended(Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate())

    /** False when NSE did not answer. */
    private suspend fun read(filing: ResultFiling): Boolean {
        if (held(filing) || filing.url in unreadable) return true
        val bytes = nse.get(filing.url) ?: return false
        val figures = ResultFigures.parse(bytes, filing)
        if (figures == null) unreadable.add(filing.url) else keep(figures)
        return true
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

    private companion object {
        const val PER_SYMBOL = 6
        const val MOST = 600
        val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    }
}
