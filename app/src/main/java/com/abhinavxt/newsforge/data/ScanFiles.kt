package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.ScanBars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/** What the scans read from NSE's daily files. Nothing here asks a server for anything. */
class ScanFiles(
    val sessions: SessionFileRepository,
    /** What the app may use of the phone's memory. */
    private val memory: Long = Runtime.getRuntime().maxMemory(),
    /** The listed companies; null when the list is not on the phone. */
    private val companies: suspend () -> Set<String>?,
) {
    /** Shared while the page, the preview or a worker still uses it, and dropped with the last of them. */
    @Volatile private var last = WeakReference<SessionBars>(null)

    /** The company shares of the newest file, ETFs and the like left out; null when the company list cannot tell them apart. */
    suspend fun market(): Set<String>? = withContext(Dispatchers.IO) {
        val listed = companies() ?: return@withContext null
        sessions.adopt()
        sessions.days().lastOrNull()?.let(sessions::read)?.rows.orEmpty().mapNotNullTo(LinkedHashSet()) { row -> row.symbol.takeIf { it in listed } }
    }

    /** The sessions a scan can read in a row, oldest first. */
    suspend fun run(): List<java.time.LocalDate> = withContext(Dispatchers.IO) { sessions.run() }

    suspend fun hasCompanyList(): Boolean = withContext(Dispatchers.IO) { companies() != null }

    /**
     * The files' bars of [symbols], and perhaps of others.
     * @throws NotEnoughMemory when they would take more than a third of [memory]: a refresh holds them twice.
     */
    suspend fun read(symbols: Set<String>): SessionBars = scanAlone {
        withContext(Dispatchers.IO) {
            sessions.adopt()
            val days = sessions.run()
            last.get()?.takeIf { it.sessions == days && it.asked!!.containsAll(symbols) }?.let { return@withContext it }
            if (symbols.size.toLong() * days.size * SessionBars.FIELDS * Double.SIZE_BYTES > memory / 3) throw NotEnoughMemory()
            sessions.bars(SessionFileRepository.KEEP, symbols).also { last = WeakReference(it) }
        }
    }
}

/** A scan the phone has too little memory for; its message is for the reader. */
class NotEnoughMemory : Exception("There is not enough free memory on this phone to scan so many stocks. Choose a shorter list.")

private val scanning = Mutex()

/**
 * Lets one scan at a time through, whoever runs it, since each needs much of the memory an app gets.
 * [block] must not wait for a server, nor call this again.
 */
suspend fun <T> scanAlone(block: suspend () -> T): T = scanning.withLock {
    try {
        block()
    } catch (_: OutOfMemoryError) {
        throw NotEnoughMemory()
    }
}

/** [scanAlone] that gives way to [busy]: it waits while that is true, and begins again when that came in between. */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun <T> scanWhenIdle(busy: Flow<Boolean>, block: suspend () -> T): T = busy.transformLatest { if (!it) emit(scanAlone(block)) }.first()

/** [stored] with each stock's bars from [files] where the files have the better history. */
fun SessionBars.over(symbols: Set<String>, stored: Map<String, List<Candle>>, events: PriceEvents?, now: Long): Map<String, List<Candle>> =
    ScanBars.merged(symbols, stored, this.symbols, ::bars, events?.let { it::between }, now)

/** The stocks an alert on [list] judges: of an index its members alone, for the notification names it. */
suspend fun alertSymbols(list: ScanUniverse, followed: suspend () -> Set<String>, members: suspend (String) -> List<String>, files: ScanFiles?): Set<String> =
    list.index?.let { members(it).toSet() } ?: scanSymbols(list, followed(), members, files)

/** Every name the scans cover: the followed ones, plus the chosen list's. */
suspend fun scanSymbols(
    universe: ScanUniverse,
    followed: Set<String>,
    members: suspend (String) -> List<String>,
    files: ScanFiles?,
): Set<String> = followed + when {
    universe == ScanUniverse.ALL -> files?.market().orEmpty()
    else -> universe.index?.let { members(it) }.orEmpty()
}

/** What the Scans page reads: the stocks of the own list [named] alone, none once it is deleted; else [scanSymbols]. */
suspend fun pageSymbols(
    universe: ScanUniverse,
    named: String?,
    lists: List<NamedList>,
    followed: suspend () -> Set<String>,
    members: suspend (String) -> List<String>,
    files: ScanFiles?,
): Set<String> =
    if (named != null) lists.firstOrNull { it.id == named }?.symbols.orEmpty().toSet()
    else scanSymbols(universe, followed(), members, files)
