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
import kotlinx.coroutines.flow.update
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
    /** The stocks they were read for; null for every one. */
    val asked: Set<String>? = null,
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

/** Why nothing is asked for now, and until when. After a refusal the reader cannot cut it short. */
data class Hold(val until: Long, val refused: Boolean)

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
    /** Held for one request at a time, so that a long load keeps no other waiting. */
    private val turn = Mutex()
    private val asking = ConcurrentHashMap<LocalDate, Mutex>()
    private val told = ConcurrentHashMap<LocalDate, Told>()
    @Volatile private var askedAt: Long? = null

    /** By the newer day, what [neighbours] found. */
    private val links = ConcurrentHashMap<LocalDate, Link>()

    private class Link(val older: LocalDate, val follows: Boolean?)

    private class Told(val answer: DayFile, val at: Long, val byLoad: Boolean)

    /** Goes up when a load, delivery or an old copy has brought new sessions. */
    val version = MutableStateFlow(0)

    /** Goes up when a wait is cut short. */
    val released = MutableStateFlow(0)

    /** True for an hour after NSE turned a request away, or had no file for days running. */
    fun paused(): Boolean = noted(PAUSE) - clock() in 1..HOUR_MS

    /** What keeps [load] from asking; delivery waits only for [paused]. */
    fun hold(): Hold? = when {
        paused() -> Hold(noted(PAUSE), refused = marked(PAUSE)?.endsWith(BY_REFUSAL) == true)
        noted(WAIT) - clock() in 1..MAX_WAIT_MS -> Hold(noted(WAIT), refused = false)
        else -> null
    }

    /** The phone is online again: a lost connection is no reason to wait any more. */
    fun online() {
        synchronized(released) { if (File(folder, WAIT).delete()) released.update { it + 1 } }
    }

    /** The reader asks to go on now; nothing happens after a refusal. */
    fun tryNow() {
        synchronized(released) {
            if (hold()?.refused != false) return
            File(folder, PAUSE).delete()
            File(folder, WAIT).delete()
            told.clear()
            released.update { it + 1 }
        }
    }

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
            if (!forLoad && marked("$day$NONE")?.endsWith(BY_LOAD) == true && closed(day)) return@withContext AskedFile(DayFile.OtherDay)
            if (paused()) return@withContext null
            askedAt = clock()
            var answer = try {
                fetch(day)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                DayFile.NoAnswer
            } catch (_: Exception) {
                DayFile.Failed
            }
            val csv = (answer as? DayFile.Csv)?.text
            if (csv != null && (DeliveryHistory.dateOf(csv) ?: day) != day) answer = DayFile.OtherDay
            val session = csv?.let { SessionFile.parse(it, day) }
            var latest = today().toLocalDate()
            while (!MarketClock.isTradingDay(latest)) latest = latest.minusDays(1)
            // Another day's file says there was no session, or that this one is late: [closed] tells which.
            if (answer == DayFile.OtherDay && day < latest) note("$day$NONE", clock(), if (forLoad) BY_LOAD else "")
            if (answer == DayFile.Refused) note(PAUSE, clock() + HOUR_MS, BY_REFUSAL)
            // A lost connection says nothing to the other reader, and a session is read from the store.
            if (answer != DayFile.NoAnswer && session == null) told[day] = Told(answer, clock(), forLoad)
            val kept = session != null && write(session)
            // A load tells of all it brought at its end.
            if (kept && !forLoad) version.update { it + 1 }
            AskedFile(answer, session, kept)
        }
    }

    /** The sessions held, oldest first. */
    fun days(): List<LocalDate> = folder.list().orEmpty().filter { it.endsWith(SUFFIX) }.mapNotNull(::dayOf).sorted()

    /**
     * The newest sessions held with none missing between them, oldest first: what a scan may read as
     * days in a row. The files themselves tell, by [neighbours]; where they cannot, a day known to have
     * had no session does not end the run and one not known does.
     */
    fun run(): List<LocalDate> {
        val days = days().asReversed()
        val run = ArrayList(days.take(1))
        for ((newer, older) in days.zipWithNext()) {
            val follows = neighbours(older, newer)
            // One was damaged, and is gone now.
            if (!has(older) || !has(newer)) return run()
            if (follows ?: between(older, newer).none { MarketClock.isTradingDay(it) && marked("$it$NONE") == null }) run += older else break
        }
        return run.asReversed()
    }

    private fun between(older: LocalDate, newer: LocalDate) = generateSequence(newer.minusDays(1)) { it.minusDays(1) }.takeWhile { it > older }

    /** [SessionFile.follows] for two days held, read from the files once and then remembered. */
    private fun neighbours(older: LocalDate, newer: LocalDate): Boolean? {
        links[newer]?.takeIf { it.older == older }?.let { return it.follows }
        val kept = marked("$newer$LINK")?.split(' ')?.takeIf { it.size == 2 && it[0] == "$older" }?.get(1)?.toBooleanStrictOrNull()
        val follows = kept ?: run {
            val after = read(newer) ?: return null
            val before = read(older) ?: return null
            after.follows(before).also { follows ->
                // Over a longer hole the market may well have grown.
                if (follows == false) return@also
                // shortcut: a day NSE really gives thin is asked for again each time and ends the run; accept it once seen twice if one turns up.
                val cut = if (after.cutShort(before)) after else before.takeIf { it.cutShort(after) } ?: return@also
                file(cut.day).delete()
                return null
            }
        }
        links[newer] = Link(older, follows)
        if (kept == null && follows != null) runCatching { File(folder, "$newer$LINK").writeText("$older $follows") }
        return follows
    }

    /** Whether [day], not held, had no session: by the files around it, else by what NSE said within the week. Nothing is sure before a later file. */
    private fun closed(day: LocalDate): Boolean {
        val held = days()
        val newer = held.firstOrNull { it > day } ?: return false
        return held.lastOrNull { it < day }?.let { neighbours(it, newer) } ?: (clock() - noted("$day$NONE") in 0 until WEEK_MS)
    }

    fun has(day: LocalDate) = file(day).exists()

    /** By symbol, the day and series of the newest file held; empty when that is more than a week old. */
    suspend fun latestSeries(): Map<String, Pair<LocalDate, String>> = withContext(Dispatchers.IO) {
        val day = days().lastOrNull()?.takeIf { it >= today().toLocalDate().minusDays(7) } ?: return@withContext emptyMap()
        read(day)?.rows?.associate { it.symbol to (day to it.series) }.orEmpty()
    }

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
        var taken = false
        for (copy in old.listFiles().orEmpty().filter { it.name.endsWith(".csv") }) {
            val day = dayOf(copy.name) ?: continue
            if (!has(day) && runCatching { SessionFile.parse(copy.readText(), day) }.getOrNull()?.let(::write) == true) taken = true
            if (has(day)) copy.delete()
        }
        if (taken) version.update { it + 1 }
    }

    /**
     * The newest [count] sessions of [run], of [symbols] or of every stock. Only [AT_ONCE] files' rows are in memory as objects.
     * A stock that was away for [AWAY] sessions or more and came back at another price was traded meanwhile in a
     * series not kept: its bars start where it came back.
     */
    suspend fun bars(count: Int, symbols: Set<String>? = null): SessionBars = withContext(Dispatchers.IO) {
        adopt()
        val days = run().takeLast(count)
        val held = HashMap<String, DoubleArray>()
        val newest = HashMap<String, Int>()
        // After the last file that could not be read: it would leave a hole.
        var start = 0
        for ((n, some) in days.chunked(AT_ONCE).withIndex()) for ((j, file) in some.map { async { read(it) } }.awaitAll().withIndex()) {
            val i = n * AT_ONCE + j
            if (file == null) start = i + 1
            for (r in file?.rows.orEmpty()) {
                if (symbols != null && r.symbol !in symbols) continue
                val bar = SessionFile.bar(0, r) ?: continue
                val v = held.getOrPut(r.symbol) { DoubleArray(days.size * SessionBars.FIELDS) { Double.NaN } }
                val at = i * SessionBars.FIELDS
                newest.put(r.symbol, i)?.let { last ->
                    if (i - last > AWAY && v[last * SessionBars.FIELDS + CLOSE] != r.previousClose) v.fill(Double.NaN, 0, at)
                }
                v[at] = bar.open
                v[at + 1] = bar.high
                v[at + 2] = bar.low
                v[at + CLOSE] = bar.close
                v[at + 4] = bar.volume
            }
        }
        if (start == 0) SessionBars(days, held, symbols)
        else SessionBars(days.drop(start), held.mapValues { it.value.copyOfRange(start * SessionBars.FIELDS, it.value.size) }, symbols)
    }

    /**
     * Asks for what is missing of the newest [count] sessions, newest first, one request a second at most.
     * A refusal, a page in place of a file, or [MAX_ABSENT] days running without one stops it for an hour;
     * no answer at all, or an end short of what is wanted, for a minute, longer each time. Both hold across restarts.
     * Where two files show a session missing between them, the days off there are asked for too, once a week.
     * What has come stays, so the next call goes on from there. [progress] gets the sessions held and wanted.
     * [limit] is asked before each request, and ends the load once so many are held.
     * @return the sessions of [run] among those wanted.
     */
    suspend fun load(count: Int, limit: () -> Int = { count }, progress: (Int, Int) -> Unit = { _, _ -> }): Int = withContext(Dispatchers.IO) {
        val seen = released.value
        adopt()
        val held = days()
        val target = minOf(count, KEEP)
        try {
            fill(target, limit, progress)
        } finally {
            if (days() != held) version.update { it + 1 }
        }
        val size = minOf(run().size, target)
        val short = size < limit()
        val afresh = days() != held
        // A wait cut short while this load was ending must not be set again.
        synchronized(released) {
            if (size == target) File(folder, WAIT).delete()
            else if (short && hold() == null && released.value == seen) wait(afresh)
        }
        size
    }

    private fun wait(afresh: Boolean) {
        val times = if (afresh) 0 else marked(WAIT)?.substringAfter(' ', "")?.toIntOrNull() ?: 0
        note(WAIT, clock() + minOf(FIRST_WAIT_MS shl minOf(times, 4), MAX_WAIT_MS), " ${times + 1}")
    }

    private suspend fun fill(wanted: Int, limit: () -> Int, progress: (Int, Int) -> Unit) {
        val today = today().toLocalDate()
        val first = today.minusDays(wanted * 2L + 30)
        var got = 0
        var requests = wanted + 30
        // Days without a file: not sessions only once an older one answers.
        val absent = ArrayList<LocalDate>()
        val tried = HashSet<LocalDate>()
        // Whether NSE has sent any file: one held already does not show that it is answering rightly.
        var answered = false

        /** False when the load must stop. */
        suspend fun want(d: LocalDate): Boolean {
            tried += d
            if (requests <= 0) return false
            val asked = turn.withLock {
                askedAt?.takeUnless { has(d) }?.let { last -> (last + GAP_MS - clock()).takeIf { it > 0 }?.let { sleep(minOf(it, GAP_MS)) } }
                if (got >= limit() || hold() != null) null else ask(d, forLoad = true)
            } ?: return false
            if (asked.answer != DayFile.OtherDay) requests--
            if (asked.session != null || asked.answer == DayFile.OtherDay) answered = true
            // A full disk: nothing more would be kept either.
            if (asked.session != null) return asked.kept
            if (asked.answer == DayFile.OtherDay) return true
            if (asked.answer == DayFile.Absent) {
                // Today's file may just not be out yet, and a day off has none.
                if (d == today || !MarketClock.isTradingDay(d)) return true
                absent += d
                if (absent.size < MAX_ABSENT) return true
            }
            if (asked.answer == DayFile.NoAnswer) wait(afresh = answered)
            else note(PAUSE, clock() + HOUR_MS, if (asked.answer == DayFile.Absent) "" else BY_REFUSAL)
            return false
        }

        var newer: LocalDate? = null
        var day = today
        while (got < wanted && day >= first) {
            val d = day
            day = d.minusDays(1)
            if (!has(d)) {
                // NSE has no file of a session still trading.
                if (!MarketClock.isTradingDay(d) || closed(d) || d == today && today().hour < FILE_HOUR) continue
                if (!want(d)) return
                if (!has(d)) continue
            }
            // Judged before it counts: with a session missing after it, that one is wanted first.
            val after = newer
            if (after != null) when (neighbours(d, after).takeIf { has(d) && has(after) }) {
                true -> absent.removeAll { it > d }
                // Not by a file just removed as damaged.
                null -> if (answered && has(d) && has(after)) {
                    for (gone in absent) note("$gone$NONE", clock(), BY_LOAD)
                    absent.clear()
                }
                false -> for (missing in between(d, after)) {
                    val off = !MarketClock.isTradingDay(missing)
                    if (missing in tried || has(missing) || off && clock() - noted("$missing$NONE") in 0 until WEEK_MS) continue
                    if (!want(missing)) return
                    if (has(missing)) progress(++got, wanted) else if (off) note("$missing$NONE", clock(), BY_LOAD)
                }
            }
            // Removed as damaged: asked again by a later load.
            if (!has(d)) continue
            newer = d
            if (got < wanted) progress(++got, wanted)
        }
    }

    private fun note(name: String, time: Long, by: String = "") {
        runCatching { folder.mkdirs(); File(folder, name).writeText("$time$by") }
    }

    private fun marked(name: String): String? = runCatching { File(folder, name).readText() }.getOrNull()

    private fun noted(name: String): Long = runCatching { File(folder, name).readText().substringBefore(' ').toLong() }.getOrDefault(0L)

    @Synchronized
    private fun prune() {
        val days = days()
        // By age as well: after a time away the old sessions would otherwise stay for ever behind the hole.
        // Never by the oldest one listed: another reader may just have written an older one.
        val byAge = days.lastOrNull()?.minusDays(KEEP_DAYS) ?: return
        val oldest = if (days.size > KEEP) maxOf(byAge, days[days.size - KEEP]) else byAge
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
        private const val LINK = ".link"
        private const val PAUSE = "pause"
        private const val WAIT = "wait"
        private const val BY_LOAD = " load"
        private const val BY_REFUSAL = " refused"
        private const val CLOSE = 3
        private const val AWAY = 5
        /** What [KEEP] sessions span, and some weeks over. */
        private const val KEEP_DAYS = 420L
        private const val FIRST_WAIT_MS = 60_000L
        private const val MAX_WAIT_MS = 15 * 60_000L
        private const val MAX_ABSENT = 3
        private const val FILE_HOUR = 16
        private const val AGAIN_MS = 10L * 60 * 1000
        private const val HOUR_MS = 60L * 60 * 1000
        private const val WEEK_MS = 7 * 24 * HOUR_MS
    }
}
