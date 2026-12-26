package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.DeliveryHistory
import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Daily bars of many stocks over the same sessions, held as numbers; a stock's [Candle]s are made when asked for. */
class SessionBars(
    /** Oldest first. */
    val sessions: List<LocalDate>,
    /** By symbol, [FIELDS] numbers a session; a NaN open marks a session the stock has no bar for. */
    private val held: Map<String, DoubleArray>,
) {
    val symbols: Set<String> get() = held.keys

    /** Oldest first and as traded; a session without a bar is left out, never filled in. */
    fun bars(symbol: String): List<Candle> {
        val v = held[symbol] ?: return emptyList()
        return sessions.indices.mapNotNull { i ->
            val at = i * FIELDS
            if (v[at].isNaN()) null else Candle(SessionFile.openTime(sessions[i]), v[at], v[at + 1], v[at + 2], v[at + 3], v[at + 4])
        }
    }

    companion object {
        const val FIELDS = 5
    }
}

/** What asking for a day's file gave; [kept] when [session] is stored. */
class AskedFile(val answer: DayFile, val session: SessionFile? = null, val kept: Boolean = false)

/**
 * NSE's daily price files, one trimmed gzip a session: the newest [KEEP] of them. Every request for
 * one goes through [ask], so that no two readers ask for the same day.
 */
class SessionFileRepository(
    private val folder: File,
    /** Where delivery kept whole copies before this store. */
    private val old: File,
    private val fetch: suspend (LocalDate) -> DayFile,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val loading = Mutex()
    private val asking = ConcurrentHashMap<LocalDate, Mutex>()
    private val told = ConcurrentHashMap<LocalDate, Told>()
    @Volatile private var askedAt: Long? = null

    private class Told(val answer: DayFile, val at: Long, val byLoad: Boolean)

    /** Goes up when a load has brought new sessions. */
    val version = MutableStateFlow(0)

    /** True for an hour after NSE turned a request away. */
    fun paused(): Boolean = noted(PAUSE) - clock() in 1..HOUR_MS

    private fun today() = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE)

    /**
     * The one way a day's file is asked of NSE. What is stored, or what the other reader was told of the day
     * within the hour, is given without a request. A usable file is stored. Null while [paused].
     */
    suspend fun ask(day: LocalDate, forLoad: Boolean = false): AskedFile? = asking.getOrPut(day) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            read(day)?.let { return@withContext AskedFile(DayFile.Csv(""), it, kept = true) }
            // The load also remembers its own for a while: its stages must not each ask for a file not out yet.
            told[day]?.takeIf { clock() - it.at in 0 until if (it.byLoad != forLoad) HOUR_MS else if (forLoad) AGAIN_MS else 0L }
                ?.let { return@withContext AskedFile(it.answer) }
            // A day the load has proven closed; delivery's own marks it asks again by its own rules.
            if (!forLoad && marked(day)?.endsWith(BY_LOAD) == true && clock() - noted("$day$NONE") in 0 until WEEK_MS) return@withContext AskedFile(DayFile.OtherDay)
            if (paused()) return@withContext null
            askedAt = clock()
            var answer = try {
                fetch(day)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                DayFile.Failed
            }
            val csv = (answer as? DayFile.Csv)?.text
            if (csv != null && (DeliveryHistory.dateOf(csv) ?: day) != day) answer = DayFile.OtherDay
            val session = csv?.let { SessionFile.parse(it, day) }
            var latest = today().toLocalDate()
            while (!MarketClock.isTradingDay(latest)) latest = latest.minusDays(1)
            // Another day's file proves there was no session, except that the latest day's may just not be out.
            if (answer == DayFile.OtherDay && day < latest) note("$day$NONE", clock(), if (forLoad) BY_LOAD else "")
            if (answer == DayFile.Refused) note(PAUSE, clock() + HOUR_MS)
            told[day] = Told(answer, clock(), forLoad)
            AskedFile(answer, session, kept = session != null && write(session))
        }
    }

    /** The sessions held, oldest first. */
    fun days(): List<LocalDate> = folder.list().orEmpty().filter { it.endsWith(SUFFIX) }.mapNotNull(::dayOf).sorted()

    fun has(day: LocalDate) = file(day).exists()

    /** Null when not held. A damaged file is removed, so that it is asked for again. */
    fun read(day: LocalDate): SessionFile? {
        val file = file(day)
        if (!file.exists()) return null
        val session = try {
            SessionFile.read(GZIPInputStream(file.inputStream()).bufferedReader().use { it.readText() })?.takeIf { it.day == day }
        } catch (_: IOException) {
            null
        }
        if (session == null) file.delete()
        return session
    }

    /** Written aside and renamed into place; false when that failed. */
    fun write(session: SessionFile): Boolean {
        var part: File? = null
        val done = try {
            folder.mkdirs()
            val to = File.createTempFile("${session.day}", PART, folder).also { part = it }
            GZIPOutputStream(to.outputStream()).bufferedWriter().use { it.write(session.write()) }
            to.renameTo(file(session.day))
        } catch (_: IOException) {
            false
        }
        if (!done) part?.delete()
        prune()
        return done
    }

    /** Takes over the copies delivery kept, without asking NSE; one that cannot be read is left where it is. */
    @Synchronized
    fun adopt() {
        // Half files of a killed app; one being written now is younger than this.
        folder.listFiles()?.filter { it.name.endsWith(PART) && System.currentTimeMillis() - it.lastModified() > HOUR_MS }?.forEach(File::delete)
        for (copy in old.listFiles().orEmpty().filter { it.name.endsWith(".csv") }) {
            val day = dayOf(copy.name) ?: continue
            if (!has(day)) runCatching { SessionFile.parse(copy.readText(), day) }.getOrNull()?.let(::write)
            if (has(day)) copy.delete()
        }
    }

    /** The newest [count] sessions held, of [symbols] or of every stock. Only [AT_ONCE] files' rows are in memory as objects. */
    suspend fun bars(count: Int, symbols: Set<String>? = null): SessionBars = withContext(Dispatchers.IO) {
        adopt()
        val days = days().takeLast(count)
        val held = HashMap<String, DoubleArray>()
        for ((n, some) in days.chunked(AT_ONCE).withIndex()) for ((j, file) in some.map { async { read(it) } }.awaitAll().withIndex()) {
            val i = n * AT_ONCE + j
            for (r in file?.rows.orEmpty()) {
                if (symbols != null && r.symbol !in symbols) continue
                val bar = SessionFile.bar(0, r) ?: continue
                val v = held.getOrPut(r.symbol) { DoubleArray(days.size * SessionBars.FIELDS) { Double.NaN } }
                val at = i * SessionBars.FIELDS
                v[at] = bar.open
                v[at + 1] = bar.high
                v[at + 2] = bar.low
                v[at + 3] = bar.close
                v[at + 4] = bar.volume
            }
        }
        SessionBars(days, held)
    }

    /**
     * Asks for what is missing of the newest [count] sessions, newest first, one request a second at most.
     * A refusal, or [MAX_ABSENT] days running without a file, stops it for an hour, also across restarts.
     * A day answered with another day's file was no session, however many there are in a row.
     * What has come stays, so the next call goes on from there. [progress] gets the sessions held and wanted.
     * @return the sessions held of those wanted.
     */
    suspend fun load(count: Int, progress: (Int, Int) -> Unit = { _, _ -> }): Int = loading.withLock {
        withContext(Dispatchers.IO) {
            adopt()
            val held = days()
            try {
                fill(minOf(count, KEEP), progress)
            } finally {
                if (days() != held) version.value++
            }
        }
    }

    private suspend fun fill(wanted: Int, progress: (Int, Int) -> Unit): Int {
        val today = today().toLocalDate()
        val first = today.minusDays(wanted * 2L + 30)
        var day = today
        var got = 0
        var requests = wanted + 30
        // Days without a file: not sessions only once an older one answers.
        val absent = ArrayList<LocalDate>()
        fun found() {
            for (d in absent) note("$d$NONE", clock(), BY_LOAD)
            absent.clear()
            progress(++got, wanted)
        }
        while (got < wanted && day >= first) {
            val d = day
            day = d.minusDays(1)
            if (!MarketClock.isTradingDay(d)) continue
            if (has(d)) {
                found()
                continue
            }
            // Asked again after a week, in case NSE was wrong.
            if (clock() - noted("$d$NONE") in 0 until WEEK_MS) continue
            // NSE has no file of a session still trading.
            if (d == today && today().hour < FILE_HOUR) continue
            if (paused() || requests <= 0) break
            askedAt?.let { last -> (last + GAP_MS - clock()).takeIf { it > 0 }?.let { sleep(minOf(it, GAP_MS)) } }
            val asked = ask(d, forLoad = true) ?: break
            if (asked.answer != DayFile.OtherDay) requests--
            if (asked.session != null) {
                // A full disk: nothing more would be kept either.
                if (!asked.kept) break
                found()
                continue
            }
            if (asked.answer == DayFile.OtherDay) continue
            if (asked.answer == DayFile.Absent) {
                // Today's file may just not be out yet.
                if (d == today) continue
                absent += d
                if (absent.size < MAX_ABSENT) continue
            }
            note(PAUSE, clock() + HOUR_MS)
            break
        }
        return got
    }

    private fun note(name: String, time: Long, by: String = "") {
        runCatching { folder.mkdirs(); File(folder, name).writeText("$time$by") }
    }

    private fun marked(day: LocalDate): String? = runCatching { File(folder, "$day$NONE").readText() }.getOrNull()

    private fun noted(name: String): Long = runCatching { File(folder, name).readText().substringBefore(' ').toLong() }.getOrDefault(0L)

    @Synchronized
    private fun prune() {
        val days = days()
        if (days.size <= KEEP) return
        val oldest = days[days.size - KEEP]
        folder.listFiles()?.filter { f -> !f.name.endsWith(PART) && dayOf(f.name)?.let { it < oldest } == true }?.forEach(File::delete)
    }

    private fun file(day: LocalDate) = File(folder, "$day$SUFFIX")

    private fun dayOf(name: String) = runCatching { LocalDate.parse(name.take(10)) }.getOrNull()

    companion object {
        /** A year of sessions and a week over. */
        const val KEEP = 260
        const val GAP_MS = 1_000L
        private const val AT_ONCE = 4
        private const val SUFFIX = ".csv.gz"
        private const val PART = ".part"
        private const val NONE = ".none"
        private const val PAUSE = "pause"
        private const val BY_LOAD = " load"
        private const val MAX_ABSENT = 3
        private const val FILE_HOUR = 16
        private const val AGAIN_MS = 10L * 60 * 1000
        private const val HOUR_MS = 60L * 60 * 1000
        private const val WEEK_MS = 7 * 24 * HOUR_MS
    }
}
