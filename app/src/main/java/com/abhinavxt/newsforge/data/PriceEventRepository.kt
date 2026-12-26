package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * The whole market's price-changing ex-dates, as known for [from] to [to]. [to] is the day of
 * the last good answer: later ex-dates may be listed, but more can still be announced.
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
 * answered request a day for the recent weeks and the days ahead. A refused answer changes
 * nothing, and an event once known is kept until it is two years old, even if NSE stops listing it.
 */
class PriceEventRepository(
    /** NSE's rows for ex-dates from the first day to the second; null when it will not answer. */
    private val fetch: suspend (LocalDate, LocalDate) -> List<Map<String, String?>>?,
    cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    // shortcut: a floor for the first answer, which has nothing to be compared with (NSE lists about 2,000 rows a year).
    private val minYearRows: Int = 1000,
) {
    private val file = File(cacheDir, "price_events.txt")
    private val lock = Mutex()
    private val triesFile = File(cacheDir, "price_events_tries.txt")
    private var held: PriceEvents? = null
    private var tries = Tries()
    private var read = false

    /** Kept on disk, so that restarts do not reset the request budget. */
    private data class Tries(
        val day: LocalDate = LocalDate.MIN,
        val failed: Int = 0,
        val failedAt: Long = 0,
        val refusedDays: Int = 0,
        val refusedOn: LocalDate = LocalDate.MIN,
    )

    /** The last good answer, refreshed first when it is from an earlier day; null when there has never been one. */
    suspend fun events(): PriceEvents? = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!read) {
                held = load()
                tries = loadTries()
                read = true
            }
            val now = clock()
            val today = Instant.ofEpochMilli(now).atZone(IST).toLocalDate()
            val failed = if (tries.day == today) tries.failed else 0
            val waiting = tries.failed > 0 && now - tries.failedAt in 0 until RETRY_MS
            if (held?.to != today && failed < MAX_TRIES && !waiting) {
                // Counted as failed before asking, so that a process killed mid-request has still spent it.
                tries = tries.copy(day = today, failed = failed + 1, failedAt = now)
                saveTries()
                refresh(held, today)?.let {
                    held = it
                    save(it)
                    tries = Tries()
                    saveTries()
                }
            }
            held
        }
    }

    /** Null when NSE will not answer or the answer is refused. */
    private suspend fun refresh(last: PriceEvents?, today: LocalDate): PriceEvents? {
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
            val shared = maxOf(start, last.from)..today
            val before = last.rows.filterKeys { it in shared }.values.sum()
            val after = counts.filterKeys { it in shared }.values.sum()
            val earlierDays = tries.refusedDays - if (tries.refusedOn == today) 1 else 0
            // Clearly fewer rows for the same days is a partial answer, until NSE has said so for days.
            if (after * 100L < before * MIN_PERCENT && earlierDays < REFUSAL_DAYS) {
                tries = tries.copy(refusedDays = earlierDays + 1, refusedOn = today)
                saveTries()
                return null
            }
        }
        val since = if (whole) from else maxOf(last!!.from, from)
        // Joined, never replaced: at worst a stock is left out needlessly, and a moved event stays on both dates.
        val events = (last?.all.orEmpty() + Dividends.priceEvents(rows))
            .filter { it.exDate >= since }.distinct().sortedBy { it.exDate }
        val kept = last?.rows.orEmpty().filterKeys { it >= since && it < start }
        return PriceEvents(since, today, events, kept + counts)
    }

    /**
     * NSE's rows for ex-dates from [start] to [end], or null for an answer that is visibly not
     * whole up to [pastEnd]: unreadable, a month with nothing, or nothing near the end. This
     * cannot see rows thinned out evenly, or a few days missing inside a month or at its start.
     */
    private suspend fun ask(start: LocalDate, end: LocalDate, pastEnd: LocalDate, minRows: Int): List<Map<String, String?>>? {
        val rows = fetch(start, end)?.takeIf { it.size >= minRows } ?: return null
        val dates = rows.mapNotNull { Dividends.rowDate(it) }
        if ((rows.size - dates.size) * 100L > rows.size * (100L - MIN_PERCENT)) return null
        val past = dates.filter { it in start..pastEnd }
        val latest = past.maxOrNull() ?: return null
        val months = past.mapTo(HashSet()) { YearMonth.from(it) }
        val everyMonth = generateSequence(YearMonth.from(start)) { it.plusMonths(1) }
            .takeWhile { it.atEndOfMonth() <= pastEnd }
            .all { it.atDay(1) < start || it in months }
        return rows.takeIf { everyMonth && latest >= pastEnd.minusDays(MAX_GAP_DAYS) }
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
            val (date, action, symbol) = line.split(' ', limit = 3)
            PriceEvent(symbol, LocalDate.parse(date), PriceAction.valueOf(action))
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
            events.all.forEach { append("\n${it.exDate} ${it.action} ${it.symbol}") }
        },
    )

    private fun loadTries(): Tries = try {
        val (day, failed, failedAt, refusedDays, refusedOn) = triesFile.readText().split(' ')
        Tries(LocalDate.parse(day), failed.toInt(), failedAt.toLong(), refusedDays.toInt(), LocalDate.parse(refusedOn))
    } catch (_: IOException) {
        Tries()
    } catch (_: RuntimeException) {
        Tries()
    }

    private fun saveTries() = with(tries) { write(triesFile, "$day $failed $failedAt $refusedDays $refusedOn") }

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
        const val MIN_PERCENT = 95
        const val REFUSAL_DAYS = 3
        // Real answers go at most 9 days without an ex-date.
        const val MAX_GAP_DAYS = 10L
    }
}
