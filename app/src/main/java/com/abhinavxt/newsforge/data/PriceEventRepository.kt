package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs

/**
 * The whole market's price-changing ex-dates, as known for [from] to [to]. [to] is the last day
 * the answers reached, never after today: later ex-dates may be listed, but more can still be announced.
 */
class PriceEvents(
    val from: LocalDate,
    val to: LocalDate,
    events: List<PriceEvent>,
    /** NSE's rows of all kinds for each ex-date answered: what the next answer is measured against once it is past. */
    val rows: Map<LocalDate, Int> = emptyMap(),
) {
    val all: List<PriceEvent> = events
    private val bySymbol = events.groupBy { it.symbol }

    /**
     * [symbol]'s events with an ex-date from [start] to [end], both included. Empty means there
     * were none; null means not known, since none is listed and the answer does not cover the span.
     */
    fun between(symbol: String, start: LocalDate, end: LocalDate): List<PriceEvent>? {
        val found = bySymbol[symbol].orEmpty().filter { it.exDate in start..end }
        return found.ifEmpty { if (start >= from && end <= to) found else null }
    }
}

/**
 * Keeps [PriceEvents] in [cacheDir]: two one-year requests the first time, then at most one
 * answered request a day for the recent weeks and the days ahead, and never more than four
 * requests a day without a good answer. A refused answer changes nothing, and an event once known is kept until it is two years old, even if NSE stops listing it.
 */
class PriceEventRepository(
    /** NSE's rows for ex-dates from the first day to the second; null when it will not answer. */
    private val fetch: suspend (LocalDate, LocalDate) -> List<Map<String, String?>>?,
    cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    // shortcut: a floor for the first answer, which has nothing to be compared with (NSE lists about 2,000 rows a year).
    private val minYearRows: Int = 1000,
    /**
     * The rows of every answer kept, all kinds, and the ex-dates they answer for. It asks for
     * nothing, and whatever it throws is dropped: the price events never depend on it.
     */
    private val seen: (List<Map<String, String?>>, LocalDate, LocalDate) -> Unit = { _, _, _ -> },
) {
    private val file = File(cacheDir, "price_events.txt")
    private val lock = Mutex()

    /** Goes up as a newer list of ex-dates arrives. */
    val written = kotlinx.coroutines.flow.MutableStateFlow(0)
    private val triesFile = File(cacheDir, "price_events_tries.txt")
    @Volatile
    private var held: PriceEvents? = null
    private var tries = Tries()
    private var read = false

    /** Kept on disk, so that restarts do not reset the request budget. */
    private data class Tries(
        val day: LocalDate = LocalDate.MIN,
        /** Requests made on [day] since the last good answer. */
        val asked: Int = 0,
        val failedAt: Long = 0,
        val answeredOn: LocalDate = LocalDate.MIN,
        val refusedDays: Int = 0,
        val refusedOn: LocalDate = LocalDate.MIN,
        /** Rows the first refused answer of this run had for the days already covered. */
        val refusedRows: Int = 0,
    )

    /** The last good answer, refreshed first when it is from an earlier day; null when there has never been one. */
    suspend fun events(): PriceEvents? = withContext(Dispatchers.IO) {
        var heard: Answer? = null
        val events = lock.withLock {
            if (!read) {
                held = load()
                tries = loadTries()
                read = true
            }
            val now = clock()
            val today = Instant.ofEpochMilli(now).atZone(IST).toLocalDate()
            if (tries.day != today) tries = tries.copy(day = today, asked = 0)
            val waiting = now - tries.failedAt in 0 until RETRY_MS
            if ((held == null || tries.answeredOn != today) && tries.asked < MAX_TRIES && !waiting) {
                // Failed until answered, so that a process killed mid-request still waits.
                tries = tries.copy(failedAt = now)
                refresh(held, today)?.let { answer ->
                    val it = answer.events
                    heard = answer
                    held = it
                    save(it)
                    tries = Tries(answeredOn = today)
                    saveTries()
                    written.update { n -> n + 1 }
                }
            }
            usable()
        }
        // Outside the lock: whoever waits for the price events does not wait for the listener.
        heard?.let { runCatching { seen(it.rows, it.start, it.events.to) } }
        events
    }

    /** The list as last saved, without asking NSE. */
    suspend fun held(): PriceEvents? = withContext(Dispatchers.IO) { usable(held ?: load()) }

    /** As [events], or the list already held when that takes longer than [limitMillis]; the request then goes on in [scope], for the next caller. */
    suspend fun eventsWithin(limitMillis: Long, scope: CoroutineScope): PriceEvents? {
        val asked = scope.async { events() }
        return withTimeoutOrNull(limitMillis) { asked.await() } ?: usable()
    }

    /** One dated ahead of the clock was read at an unknown time, so it covers no day up to now. */
    private fun usable(list: PriceEvents? = held): PriceEvents? =
        list?.let { if (it.to > Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate()) PriceEvents(it.from, it.from, it.all, it.rows) else it }

    /** A kept answer: the list it makes, and its [rows], asked for ex-dates from [start] on. */
    private data class Answer(val events: PriceEvents, val rows: List<Map<String, String?>>, val start: LocalDate)

    /** Null when NSE will not answer or the answer is refused. */
    private suspend fun refresh(last: PriceEvents?, today: LocalDate): Answer? {
        // Too old an answer to top up, or one dated ahead of the clock, is fetched whole again.
        val whole = last == null || last.to > today || last.to < today.minusDays(STALE_DAYS)
        val from = today.minusYears(2)
        val start = if (whole) from else last!!.to.minusDays(OVERLAP_DAYS)
        val rows = if (whole) {
            val middle = today.minusYears(1)
            val older = ask(from, middle, middle, minYearRows) ?: return null
            older + (ask(middle.plusDays(1), today.plusDays(AHEAD_DAYS), today, minYearRows) ?: return null)
        } else {
            ask(start, today.plusDays(AHEAD_DAYS), today, 1) ?: return null
        }
        val counts = rows.mapNotNull { Dividends.rowDate(it) }.groupingBy { it }.eachCount()
        if (last != null) {
            // Days gone by since then count too: what was announced for them should still be listed.
            val shared = last.rows.keys.filter { it in maxOf(start, last.from)..today }
            val covered = shared.filter { it <= last.to }
            fun now(days: List<LocalDate>) = days.sumOf { counts[it] ?: 0 }
            // Month by month, and apart from the days since: rows listed anew must not hide lost ones.
            val short = (covered.groupBy { YearMonth.from(it) }.values + listOf(shared))
                .any { days -> now(days) * 100L < days.sumOf { last.rows.getValue(it) } * MIN_PERCENT }
            val n = now(covered)
            val agrees = abs(n - tries.refusedRows) * 100L <= tries.refusedRows * (100L - MIN_PERCENT)
            val earlierDays = if (agrees) tries.refusedDays - if (tries.refusedOn == today) 1 else 0 else 0
            // Clearly fewer rows for the same days is a partial answer, until NSE has said the same for days.
            if (short && earlierDays < REFUSAL_DAYS) {
                val first = if (earlierDays == 0) n else tries.refusedRows
                tries = tries.copy(refusedDays = earlierDays + 1, refusedOn = today, refusedRows = first)
                saveTries()
                return null
            }
        }
        val since = if (whole) from else maxOf(last!!.from, from)
        // Joined, never replaced: at worst a stock is left out needlessly, and a moved event stays on both dates.
        val events = (last?.all.orEmpty() + Dividends.priceEvents(rows))
            .filter { it.exDate >= since }.distinct().sortedBy { it.exDate }
        val kept = last?.rows.orEmpty().filterKeys { it >= since && it < start }
        // Up to today only if the answer reaches it; otherwise the days after its last ex-date were not seen.
        return Answer(PriceEvents(since, minOf(today, counts.keys.max()), events, kept + counts), rows, start)
    }

    /**
     * NSE's rows for ex-dates from [start] to [end], or null for an answer that is visibly not
     * whole up to [pastEnd]: unreadable, a month with nothing, or nothing near the end. This
     * cannot see rows thinned out evenly, or a few days missing inside a month or at its start.
     */
    private suspend fun ask(start: LocalDate, end: LocalDate, pastEnd: LocalDate, minRows: Int): List<Map<String, String?>>? {
        if (tries.asked >= MAX_TRIES) return null
        tries = tries.copy(asked = tries.asked + 1)
        saveTries()
        val rows = fetch(start, end)?.takeIf { it.size >= minRows } ?: return null
        return rows.takeIf { wholeAnswer(it, start, pastEnd) }
    }

    /** Null for a missing or damaged file: the header carries the numbers of lines that must follow. */
    private fun load(): PriceEvents? = try {
        val lines = file.readLines()
        val (from, to, count, days) = lines.first().split(' ')
        val rows = lines.subList(1, 1 + days.toInt()).associate { line ->
            val (date, n) = line.split(' ')
            LocalDate.parse(date) to n.toInt()
        }
        val events = lines.drop(1 + days.toInt()).map { line ->
            // A file from before the factors were kept has three parts: damaged, and so fetched again.
            val (date, action, factor, symbol) = line.split(' ', limit = 4)
            PriceEvent(symbol, LocalDate.parse(date), PriceAction.valueOf(action), if (factor == "-") null else factor.toDouble())
        }
        PriceEvents(LocalDate.parse(from), LocalDate.parse(to), events, rows).takeIf { events.size == count.toInt() }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun save(events: PriceEvents) = write(
        file,
        buildString {
            append("${events.from} ${events.to} ${events.all.size} ${events.rows.size}")
            events.rows.forEach { (date, n) -> append("\n$date $n") }
            events.all.forEach { append("\n${it.exDate} ${it.action} ${it.factor ?: "-"} ${it.symbol}") }
        },
    )

    private fun loadTries(): Tries = try {
        val f = triesFile.readText().split(' ')
        Tries(
            LocalDate.parse(f[0]), f[1].toInt(), f[2].toLong(), LocalDate.parse(f[3]),
            f[4].toInt(), LocalDate.parse(f[5]), f[6].toInt(),
        )
    } catch (_: IOException) {
        Tries()
    } catch (_: RuntimeException) {
        Tries()
    }

    private fun saveTries() = with(tries) { write(triesFile, "$day $asked $failedAt $answeredOn $refusedDays $refusedOn $refusedRows") }

    private fun write(to: File, text: String) {
        try {
            val part = File(to.path + ".part")
            part.writeText(text)
            if (!part.renameTo(to)) part.delete()
        } catch (_: IOException) {
            // Held in memory all the same; the next launch asks again.
        }
    }

    private companion object {
        val IST: ZoneId = ZoneId.of("Asia/Kolkata")
        const val AHEAD_DAYS = 30L
        const val OVERLAP_DAYS = 30L
        const val STALE_DAYS = 300L
        const val RETRY_MS = 60L * 60 * 1000
        const val MAX_TRIES = 4
        const val REFUSAL_DAYS = 3
    }
}

private const val MIN_PERCENT = 95
// Real answers go at most 9 days without an ex-date.
private const val MAX_GAP_DAYS = 10L

/**
 * Whether [rows] look like the whole answer for ex-dates from [start] to at least [pastEnd]: dates
 * readable, no month without an ex-date, and one near the end.
 */
internal fun wholeAnswer(rows: List<Map<String, String?>>, start: LocalDate, pastEnd: LocalDate): Boolean {
    val dates = rows.mapNotNull { Dividends.rowDate(it) }
    if ((rows.size - dates.size) * 100L > rows.size * (100L - MIN_PERCENT)) return false
    val past = dates.filter { it in start..pastEnd }
    val latest = past.maxOrNull() ?: return false
    val months = past.mapTo(HashSet()) { YearMonth.from(it) }
    val everyMonth = generateSequence(YearMonth.from(start)) { it.plusMonths(1) }
        .takeWhile { it.atEndOfMonth() <= pastEnd }
        .all { it.atDay(1) < start || it in months }
    return everyMonth && latest >= pastEnd.minusDays(MAX_GAP_DAYS)
}
