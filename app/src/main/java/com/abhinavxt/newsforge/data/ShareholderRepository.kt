package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.research.HoldingFiling
import com.abhinavxt.newsforge.core.research.Investor
import com.abhinavxt.newsforge.core.research.QuarterHolders
import com.abhinavxt.newsforge.core.research.Shareholders
import com.abhinavxt.newsforge.data.net.NseFilingsClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** How far a reading of many companies' filings has got. */
data class HolderScan(val done: Int = 0, val total: Int = 0, val running: Boolean = false, val problem: String? = null)

/**
 * Who owns more than 1% of each company, from the quarterly shareholding filings on NSE.
 *
 * A filing never changes, so each is read once and kept in [folder].
 */
class ShareholderRepository(
    private val nse: NseFilingsClient,
    private val folder: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Names the reader follows: their quarter before is read along with the known investors'. */
    private val followed: () -> List<Investor> = { emptyList() },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File(folder, "holders.jsonl")
    private val bookState = MutableStateFlow<Map<String, List<QuarterHolders>>>(emptyMap())
    private val scanState = MutableStateFlow(HolderScan())
    private val loading = Mutex()
    private var loaded = false
    private var job: Job? = null

    private var latest: Pair<Long, List<HoldingFiling>> = 0L to emptyList()

    /** Every quarter read so far, by symbol. */
    val book: StateFlow<Map<String, List<QuarterHolders>>> = bookState.asStateFlow()
    val scan: StateFlow<HolderScan> = scanState.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        loading.withLock {
            if (loaded) return@withLock
            val held = if (file.exists()) file.readLines().mapNotNull(Shareholders::decode) else emptyList()
            bookState.value = held.distinctBy { it.symbol to it.quarter }.groupBy { it.symbol }
            loaded = true
        }
    }

    private val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** For a company's page: asks NSE at most once while the app runs, and not at all when both quarters due are held. */
    suspend fun ensure(symbol: String) {
        load()
        val due = Shareholders.due(Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate())
        val quarters = bookState.value[symbol].orEmpty().map { it.quarter }
        if (due in quarters && Shareholders.before(due) in quarters) return
        askOnce(symbol)
    }

    /** [refresh] unless asked already. One that failed or was stopped half way is not counted as asked. */
    private suspend fun askOnce(symbol: String) {
        if (!asked.add(symbol)) return
        var answered = false
        try {
            answered = refresh(symbol)
        } finally {
            if (!answered) asked.remove(symbol)
        }
    }

    /** Reads [symbol]'s newest two quarters if they are not held. False when NSE did not answer. */
    suspend fun refresh(symbol: String): Boolean = withContext(Dispatchers.IO) {
        load()
        val key = symbol.trim().uppercase()
        val filings = Shareholders.filings(list("symbol=${URLEncoder.encode(key, "UTF-8")}") ?: return@withContext false).filter { it.symbol == key }
        val newest = filings.maxByOrNull { it.quarter } ?: return@withContext true
        listOfNotNull(newest, filings.firstOrNull { it.quarter == Shareholders.before(newest.quarter) }).all { read(it) }
    }

    /** Reads the newest filing of every one of [symbols], or of every company when null, that is not held, and the one before it wherever a known investor turns up. */
    fun start(symbols: (suspend () -> Collection<String>)?) = scan { read(symbols?.invoke()) }

    /** Companies [startPrevious] would read; those already asked about this run have no earlier filing to give. */
    fun lackingPrevious(book: Map<String, List<QuarterHolders>>): List<String> = Shareholders.lackingPrevious(book).filter { it !in asked }

    /** Reads the quarter before for every company read, to find who has sold out. */
    fun startPrevious() = scan { readPrevious() }

    private fun scan(work: suspend () -> String?) {
        if (job?.isActive == true) return
        scanState.value = HolderScan(running = true)
        job = scope.launch {
            val problem = try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "scan failed: ${e.javaClass.simpleName}")
                "Something went wrong. What was read is kept; start again to go on."
            }
            scanState.update { it.copy(running = false, problem = problem) }
        }
    }

    fun stop() {
        job?.cancel()
        scanState.update { it.copy(running = false) }
    }

    private suspend fun read(symbols: Collection<String>?): String? {
        load()
        if (symbols?.isEmpty() == true) return "The list of companies did not arrive. Try again in a minute."
        val wanted = symbols?.toSet()
        val filings = latest().filter { wanted == null || it.symbol in wanted }
        if (filings.isEmpty()) return "NSE did not answer. Try again in a few minutes."
        scanState.update { it.copy(done = filings.count(::held), total = filings.size) }
        var failures = 0
        for (filing in filings) {
            val isNew = !held(filing)
            if (read(filing)) {
                failures = 0
                // Held ones too: the last run may have been stopped between a filing and the one before it.
                if (wantsPrevious(filing)) askOnce(filing.symbol)
                if (isNew) scanState.update { it.copy(done = it.done + 1) }
            } else if (++failures >= MAX_FAILURES) {
                return STOPPED
            }
        }
        return null
    }

    private suspend fun readPrevious(): String? {
        load()
        val todo = lackingPrevious(bookState.value)
        scanState.update { it.copy(done = 0, total = todo.size) }
        var failures = 0
        for (symbol in todo) {
            if (refresh(symbol)) {
                failures = 0
                asked.add(symbol)
                scanState.update { it.copy(done = it.done + 1) }
            } else if (++failures >= MAX_FAILURES) {
                return STOPPED
            }
        }
        return null
    }

    private fun wantsPrevious(filing: HoldingFiling): Boolean {
        val quarters = bookState.value[filing.symbol].orEmpty()
        val latest = quarters.firstOrNull { it.quarter == filing.quarter } ?: return false
        return Shareholders.previous(quarters, latest) == null && latest.holders.any { h -> (Shareholders.KNOWN + followed()).any { it.owns(h.name) } }
    }

    private fun held(filing: HoldingFiling) = bookState.value[filing.symbol].orEmpty().any { it.quarter == filing.quarter }

    /** The newest filing of every company. Filed within three weeks of a quarter's end, so four months always hold one. */
    private suspend fun latest(): List<HoldingFiling> {
        if (clock() - latest.first < LIST_MAX_AGE_MS && latest.second.isNotEmpty()) return latest.second
        val today = Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate()
        val rows = list("from_date=${today.minusDays(120).format(DMY)}&to_date=${today.format(DMY)}") ?: return emptyList()
        val newest = Shareholders.filings(rows).groupBy { it.symbol }.map { (_, all) -> all.maxBy { it.quarter } }
        latest = clock() to newest
        return newest
    }

    private suspend fun list(query: String): List<Map<String, String?>>? =
        nse.list("corporate-share-holdings-master?index=equities&$query")

    /** True when the filing is held, just now or before. One that cannot be understood counts as read, or it would be asked for each time. */
    private suspend fun read(filing: HoldingFiling): Boolean {
        if (held(filing)) return true
        val bytes = nse.get(filing.url) ?: return false
        val holders = try {
            Shareholders.parse(bytes)
        } catch (e: Exception) {
            Log.w(TAG, "unreadable filing for ${filing.symbol} ${filing.quarter}")
            return true
        }
        val entry = QuarterHolders(filing.symbol, filing.quarter, holders)
        loading.withLock {
            if (held(filing)) return true
            folder.mkdirs()
            // A leading newline closes any line the app was stopped in the middle of.
            file.appendText("\n" + Shareholders.encode(entry))
            bookState.update { it + (filing.symbol to it[filing.symbol].orEmpty() + entry) }
        }
        return true
    }

    private companion object {
        const val TAG = "Shareholders"
        const val MAX_FAILURES = 4
        const val STOPPED = "NSE stopped answering. What was read is kept; start again in a few minutes."
        const val LIST_MAX_AGE_MS = 6L * 60 * 60 * 1000
        val IST: ZoneId = ZoneId.of("Asia/Kolkata")
        val DMY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy")
    }
}
