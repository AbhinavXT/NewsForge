package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.SessionFile
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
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

/** NSE's daily price files, one trimmed gzip a session: the newest [KEEP] of them. */
class SessionFileRepository(
    private val folder: File,
    /** Where delivery kept whole copies before this store. */
    private val old: File,
    private val fetch: suspend (LocalDate) -> DayFile,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val loading = Mutex()
    private var askedAt: Long? = null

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
     * What has come stays, so the next call goes on from there. [progress] gets the sessions held and wanted.
     * @return the sessions held of those wanted.
     */
    suspend fun load(count: Int, progress: (Int, Int) -> Unit = { _, _ -> }): Int = loading.withLock {
        withContext(Dispatchers.IO) {
            adopt()
            val wanted = minOf(count, KEEP)
            val today = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
            val first = today.minusDays(wanted * 2L + 30)
            var day = today
            var got = 0
            var requests = wanted + 30
            // Days without a file: not sessions only once an older one answers.
            val absent = ArrayList<LocalDate>()
            fun found() {
                for (d in absent) note("$d$NONE", clock())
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
                if (noted(PAUSE) - clock() in 1..HOUR_MS || requests-- <= 0) break
                askedAt?.let { last -> (last + GAP_MS - clock()).takeIf { it > 0 }?.let { sleep(minOf(it, GAP_MS)) } }
                askedAt = clock()
                val answer = try {
                    fetch(d)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    DayFile.Failed
                }
                // Today's file may just not be out yet.
                if (answer == DayFile.Absent && d == today) continue
                val session = (answer as? DayFile.Csv)?.let { SessionFile.parse(it.text, d) }
                if (session != null) {
                    // A full disk: nothing more would be kept either.
                    if (!write(session)) break
                    found()
                    continue
                }
                if (answer == DayFile.Absent) absent += d
                // shortcut: three unlisted holidays running would stop every load there; NSE has had two at most.
                if (answer != DayFile.Absent || absent.size >= MAX_ABSENT) {
                    note(PAUSE, clock() + HOUR_MS)
                    break
                }
            }
            got
        }
    }

    private fun note(name: String, time: Long) {
        runCatching { folder.mkdirs(); File(folder, name).writeText("$time") }
    }

    private fun noted(name: String): Long = runCatching { File(folder, name).readText().toLong() }.getOrDefault(0L)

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
        private const val MAX_ABSENT = 3
        private const val HOUR_MS = 60L * 60 * 1000
        private const val WEEK_MS = 7 * 24 * HOUR_MS
    }
}
