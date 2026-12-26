package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.DeliveryHistory
import com.abhinavxt.newsforge.core.market.DeliverySpike
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/** The sessions a file has been read for, each with its rows by symbol. */
class DeliveryFiles(
    val days: Map<LocalDate, Map<String, DeliveryDay>>,
    /** Days found not to be sessions, which the app's holiday list did not know. */
    val closed: Set<LocalDate>,
    /** No load has finished yet. */
    val loading: Boolean,
)

/** A month of NSE's daily price files, for how many shares were taken home each day. */
class DeliveryRepository(
    private val fetch: suspend (LocalDate) -> DayFile,
    cacheDir: File,
    /** Loads run here, so that a caller giving up does not stop one the others are waiting for. */
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val folder = File(cacheDir, "delivery")
    @Volatile private var days: Map<LocalDate, Map<String, DeliveryDay>> = emptyMap()
    @Volatile private var closed: Set<LocalDate> = emptySet()
    @Volatile private var loaded = false
    private var job: Job? = null

    /** Days whose last answer was "no such file". */
    private val absent: MutableSet<LocalDate> = ConcurrentHashMap.newKeySet()
    private val waits = ConcurrentHashMap<LocalDate, Wait>()

    private class Wait(val failures: Int, val until: Long)

    /** What is held, after loading what is missing when [fetch]; the wait ends at [waitMillis], the load does not. */
    suspend fun sessions(fetch: Boolean = true, waitMillis: Long = Long.MAX_VALUE): DeliveryFiles {
        if (fetch) load(waitMillis)
        val loading = !loaded
        return DeliveryFiles(days, closed, loading)
    }

    /** One stock's days, oldest first. */
    suspend fun history(symbol: String): List<DeliveryDay> = sessions().days.values.mapNotNull { it[symbol.trim().uppercase()] }

    /** The stocks whose delivery stood out most on the newest day, the biggest first. */
    suspend fun spikes(minRupees: Double = 5e7, limit: Int = 60): Pair<LocalDate?, List<DeliverySpike>> = sessions().days.values.toList().let { all ->
        withContext(Dispatchers.Default) {
            all.lastOrNull()?.values?.firstOrNull()?.day to all.lastOrNull().orEmpty().keys.mapNotNull { s -> DeliveryHistory.spike(s, all.mapNotNull { it[s] }) }
                // Ten times nothing is nothing: ₹5 crore taken home is the floor.
                .filter { it.times >= DeliveryHistory.SPIKE && it.latest.shares * it.latest.close >= minRupees }
                .sortedByDescending { it.times }.take(limit)
        }
    }

    private suspend fun load(waitMillis: Long) {
        val running = synchronized(this) {
            job?.takeIf { it.isActive } ?: scope.launch(Dispatchers.IO) { try { fill() } finally { loaded = true } }.also { job = it }
        }
        withTimeoutOrNull(waitMillis) { running.join() }
    }

    /** Asks for each wanted day not held and not waiting out a failure. */
    private suspend fun fill() {
        val today = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        closed = closed + folder.list().orEmpty().filter { it.endsWith(NONE) }.mapNotNull { dayOf(it) }
        val asked = HashSet<LocalDate>()
        val gate = Semaphore(4)
        var wanted: List<LocalDate>
        while (true) {
            wanted = generateSequence(today) { it.minusDays(1) }.filter { MarketClock.isTradingDay(it) && it !in closed }.take(DeliveryHistory.SESSIONS + 2).toList()
            val now = clock()
            val due = wanted.filter { it !in days && (waits[it]?.until ?: 0L) <= now && asked.add(it) }
            if (due.isEmpty()) break
            coroutineScope { for (d in due) launch { gate.withPermit { take(d) } } }
            // No file, and a later day has one: it was not a session. An older one then takes its place.
            val newest = days.keys.maxOrNull() ?: continue
            val gone = absent.filter { it < newest }
            closed = closed + gone
            absent.removeAll(gone.toSet())
            for (d in gone) runCatching { folder.mkdirs(); File(folder, "$d$NONE").createNewFile() }
        }
        val oldest = wanted.last()
        days = days.filterKeys { it >= oldest }
        folder.listFiles()?.filter { f -> dayOf(f.name)?.let { it < oldest } != false }?.forEach(File::delete)
    }

    private suspend fun take(d: LocalDate) {
        val file = File(folder, "$d.csv")
        if (file.exists()) {
            val held = runCatching { DeliveryHistory.parse(file.readText(), d) }.getOrDefault(emptyMap())
            if (held.isNotEmpty()) return keep(d, held)
        }
        val got = try {
            fetch(d)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            DayFile.Failed
        }
        val csv = (got as? DayFile.Csv)?.text
        val rows = csv?.let { DeliveryHistory.parse(it, d) }.orEmpty()
        if (csv == null || rows.isEmpty()) {
            if (got == DayFile.Absent) absent += d else absent -= d
            val failures = (waits[d]?.failures ?: 0) + 1
            waits[d] = Wait(failures, clock() + minOf(FIRST_WAIT_MS shl minOf(failures - 1, 6), MAX_WAIT_MS))
            return
        }
        runCatching { folder.mkdirs(); file.writeText(csv) }
        keep(d, rows)
    }

    private fun keep(d: LocalDate, rows: Map<String, DeliveryDay>) {
        synchronized(this) { days = (days + (d to rows)).toSortedMap() }
        waits -= d
        absent -= d
    }

    private fun dayOf(name: String) = runCatching { LocalDate.parse(name.substringBefore('.')) }.getOrNull()

    private companion object {
        const val NONE = ".none"
        const val FIRST_WAIT_MS = 60_000L
        const val MAX_WAIT_MS = 60L * 60 * 1000
    }
}
