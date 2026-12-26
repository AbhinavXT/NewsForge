package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.DeliveryHistory
import com.abhinavxt.newsforge.core.market.DeliverySpike
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.flow.update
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
import java.util.concurrent.atomic.AtomicInteger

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
    /** Where the sessions themselves are kept. */
    private val files: SessionFileRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(fetch: suspend (LocalDate) -> DayFile, cacheDir: File, scope: CoroutineScope, clock: () -> Long = System::currentTimeMillis) :
        this(fetch, cacheDir, scope, SessionFileRepository(File(cacheDir, "sessions"), File(cacheDir, "delivery"), fetch, clock), clock)

    /** The closed days, and the copies of files that earlier versions kept. */
    private val folder = File(cacheDir, "delivery")
    @Volatile private var days: Map<LocalDate, Map<String, DeliveryDay>> = emptyMap()
    /** Days found not to be sessions, and when each is asked for again in case NSE was wrong. */
    @Volatile private var closed: Map<LocalDate, Wait> = emptyMap()
    @Volatile private var loaded = false

    /** Goes up as days are read and when a load ends. */
    val written = kotlinx.coroutines.flow.MutableStateFlow(0)
    private var job: Job? = null

    /** Days whose last answer was "no such file". */
    private val absent: MutableSet<LocalDate> = ConcurrentHashMap.newKeySet()
    private val waits = ConcurrentHashMap<LocalDate, Wait>()
    /** Days answered with another day's file: proof of no session, however many there are. */
    private val proven: MutableSet<LocalDate> = ConcurrentHashMap.newKeySet()

    /** After [times] such answers, the last asked for [at]. */
    private class Wait(val times: Int, val at: Long, val until: Long) {
        /** A time ahead of the clock means the clock was set back, which must not hold a day up for ever. */
        fun isOver(now: Long) = now !in at until until
    }

    /**
     * What is held, after loading what is missing when [fetch]; the wait ends at [waitMillis], the load does not.
     * [soon] is for a reader who is looking: a failed day is asked for again after one minute, however long its wait has grown.
     */
    suspend fun sessions(fetch: Boolean = true, waitMillis: Long = WAIT_MS, soon: Boolean = false): DeliveryFiles {
        if (fetch) load(waitMillis, soon)
        val loading = !loaded
        return DeliveryFiles(days, closed.keys, loading)
    }

    private val heldRows = ConcurrentHashMap<LocalDate, Map<String, DeliveryDay>>()

    /** The days in memory or on disk, asking NSE for nothing and leaving what [sessions] gives as it is. */
    suspend fun held(): DeliveryFiles = withContext(Dispatchers.IO) {
        files.adopt()
        for (d in files.days().takeLast(DeliveryHistory.SESSIONS + 2)) {
            if (d in days || heldRows.containsKey(d)) continue
            files.read(d)?.delivery()?.takeIf { it.isNotEmpty() }?.let { heldRows[d] = it }
        }
        DeliveryFiles((heldRows + days).toSortedMap(), closed.keys + remembered().keys, loading = false)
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

    private suspend fun load(waitMillis: Long, soon: Boolean) {
        val running = synchronized(this) {
            job?.takeIf { it.isActive } ?: scope.launch(Dispatchers.IO) { try { withTimeoutOrNull(LOAD_MS) { fill(soon) } } finally { loaded = true; written.update { it + 1 } } }.also { job = it }
        }
        withTimeoutOrNull(waitMillis) { running.join() }
    }

    /** Asks for each wanted day not held and not waiting out a failure, and again for closed days whose time has come. */
    private suspend fun fill(soon: Boolean) {
        val today = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        val weekdays = (0..LOOK_BACK_DAYS).map { today.minusDays(it) }.filter(MarketClock::isTradingDay)
        fun wanted() = weekdays.filter { it !in closed }.take(DeliveryHistory.SESSIONS + 2)
        val remembered = remembered()
        synchronized(this) { closed = remembered + closed }
        // Not of days an earlier load reached back to in vain: they would count against NSE for ever.
        absent.retainAll(wanted().toSet())
        waits.keys.retainAll(weekdays.toSet())
        files.adopt()
        val asked = HashSet<LocalDate>()
        val left = AtomicInteger(MAX_REQUESTS)
        val gone = HashSet<LocalDate>()
        while (true) {
            val now = clock()
            val wanted = wanted().toSet()
            val due = weekdays.filter { d ->
                val wait = waits[d]
                d !in days && d !in asked && (d in wanted || closed[d]?.let { it.isOver(now) || files.has(d) } == true) &&
                    (wait == null || wait.isOver(now) || soon && now - wait.at >= FIRST_WAIT_MS)
            }
            if (due.isEmpty()) break
            asked += due
            val (held, unheld) = due.partition(files::has)
            suspend fun takeAll(them: List<LocalDate>) = coroutineScope { val gate = Semaphore(4); for (d in them) launch { gate.withPermit { take(d, left) } } }
            takeAll(held)
            // Many at once only after one has come: a server that is down is asked for one file, not for a month of them.
            val tried = HashSet<LocalDate>()
            var up = unheld.size <= MAX_ABSENT + 1
            if (!up) {
                for (d in unheld - today) {
                    tried += d
                    take(d, left)
                    up = d in days
                    if (up || d !in absent || (tried - proven).size > MAX_ABSENT) break
                }
            }
            val rest = unheld - tried
            if (up) takeAll(rest) else { takeAll(rest.filter { it == today }); (rest - today).forEach(::hold) }
            // Today's file may just not be out yet.
            val missing = absent - today
            if ((missing - proven).size > MAX_ABSENT) {
                // NSE is answering wrongly, so none of these answers says anything about its day.
                synchronized(this) { closed = closed - missing }
                for (d in missing) File(folder, "$d$NONE").delete()
                gone.clear()
                break
            }
            // No file, and a later day has one: it was not a session. An older one then takes its place.
            val newest = days.keys.maxOrNull() ?: break
            val found = missing.filter { it < newest && it in asked && it !in gone }
            gone += found
            synchronized(this) {
                closed = closed + found.associateWith { d ->
                    val times = (closed[d]?.times ?: 0) + 1
                    Wait(times, now, now + if (times == 1) DAY_MS else 7 * DAY_MS)
                }
            }
            if (!up) break
        }
        // Written once no later round can take them back.
        for (d in gone) {
            closed[d]?.let { write("$d$NONE", "${it.times} ${it.at} ${it.until}") }
            waits -= d
            absent -= d
        }
        val oldest = wanted().lastOrNull() ?: return
        synchronized(this) {
            days = days.filterKeys { it >= oldest }
            closed = closed.filterKeys { it >= oldest }
        }
        folder.listFiles()?.filter { f -> dayOf(f.name)?.let { it < oldest } != false }?.forEach(File::delete)
    }

    /** The closed days on disk; one that cannot be read is due to be asked for again. */
    private fun remembered(): Map<LocalDate, Wait> = folder.listFiles().orEmpty().filter { it.name.endsWith(NONE) }.mapNotNull { file ->
        val (times, at, until) = runCatching { file.readText().split(' ').map(String::toLong) }.getOrNull()?.takeIf { it.size == 3 } ?: listOf(0L, 0L, 0L)
        dayOf(file.name)?.let { it to Wait(times.toInt(), at, until) }
    }.toMap()

    private suspend fun take(d: LocalDate, left: AtomicInteger) {
        files.read(d)?.delivery()?.takeIf { it.isNotEmpty() }?.let { return keep(d, it) }
        if (left.getAndDecrement() <= 0) return
        if (files.paused()) return
        // Noted before the request: one that is cut off has had its turn.
        hold(d)
        val got = files.ask(d) ?: return
        val rows = got.session?.delivery().orEmpty()
        if (rows.isEmpty()) {
            if (got.answer == DayFile.OtherDay) proven += d
            if (got.answer == DayFile.Absent || got.answer == DayFile.OtherDay) absent += d else absent -= d
            return
        }
        // An old copy that could not be converted is replaced, and converted at the next load.
        val csv = (got.answer as? DayFile.Csv)?.text.orEmpty()
        if (csv.isNotEmpty() && File(folder, "$d.csv").exists()) write("$d.csv", csv)
        keep(d, rows)
    }

    /** Not asked for again until a wait is over, which doubles each time. */
    private fun hold(d: LocalDate) {
        val times = (waits[d]?.times ?: 0) + 1
        val now = clock()
        waits[d] = Wait(times, now, now + minOf(FIRST_WAIT_MS shl minOf(times - 1, 6), MAX_WAIT_MS))
    }

    /** Written whole and renamed into place, so that a full disk or a killed app leaves no half file to be read as a whole one. */
    private fun write(name: String, text: String) {
        val part = File(folder, "$name.part")
        val done = runCatching { folder.mkdirs(); part.writeText(text); part.renameTo(File(folder, name)) }.getOrDefault(false)
        if (!done) part.delete()
    }

    private fun keep(d: LocalDate, rows: Map<String, DeliveryDay>) {
        synchronized(this) {
            days = (days + (d to rows)).toSortedMap()
            closed = closed - d
        }
        File(folder, "$d$NONE").delete()
        waits -= d
        absent -= d
        written.update { it + 1 }
    }

    private fun dayOf(name: String) = runCatching { LocalDate.parse(name.substringBefore('.')) }.getOrNull()

    companion object {
        /** How long a caller waits unless it says otherwise. */
        const val WAIT_MS = 60_000L
        /** The longest a load can take. */
        const val LOAD_MS = 5 * 60_000L
        private const val NONE = ".none"
        private const val FIRST_WAIT_MS = 60_000L
        private const val MAX_WAIT_MS = 60L * 60 * 1000
        private const val DAY_MS = 24L * 60 * 60 * 1000
        /** Requests in one load, and how far back it asks, whatever the answers are. */
        private const val MAX_REQUESTS = 30
        private const val LOOK_BACK_DAYS = 45L
        /** Holidays the app's list may lack in that time; more of them is a fault at NSE. */
        private const val MAX_ABSENT = 3
    }
}
