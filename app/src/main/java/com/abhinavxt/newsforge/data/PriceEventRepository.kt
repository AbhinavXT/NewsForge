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
import java.time.ZoneId

/**
 * The whole market's price-changing ex-dates, as known for [from] to [to]. [to] is the day of
 * the last good answer: later ex-dates may be listed, but more can still be announced.
 */
class PriceEvents(val from: LocalDate, val to: LocalDate, events: List<PriceEvent>) {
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
 * answered request a day for the recent weeks and the days ahead. Only a whole answer replaces
 * what is held.
 */
class PriceEventRepository(
    /** NSE's rows for ex-dates from the first day to the second; null when it will not answer. */
    private val fetch: suspend (LocalDate, LocalDate) -> List<Map<String, String?>>?,
    cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    // shortcut: a cut-short year is told by its size alone (NSE lists about 2,000 rows); revisit if that halves.
    private val minYearRows: Int = 1000,
) {
    private val file = File(cacheDir, "price_events.txt")
    private val lock = Mutex()
    private var held: PriceEvents? = null
    private var read = false
    private var failedAt: Long? = null

    /** The last good answer, refreshed first when it is from an earlier day; null when there has never been one. */
    suspend fun events(): PriceEvents? = lock.withLock {
        withContext(Dispatchers.IO) {
            if (!read) {
                held = load()
                read = true
            }
            val now = clock()
            val today = Instant.ofEpochMilli(now).atZone(IST).toLocalDate()
            val last = held
            val waiting = failedAt?.let { now - it in 0 until RETRY_MS } == true
            if (last?.to != today && !waiting) {
                // Too old an answer to top up, or one dated ahead of the clock, is fetched whole again.
                val fresh = if (last == null || last.to > today || last.to < today.minusDays(STALE_DAYS)) full(today) else recent(last, today)
                if (fresh == null) {
                    failedAt = now
                } else {
                    held = fresh
                    failedAt = null
                    save(fresh)
                }
            }
            held
        }
    }

    private suspend fun full(today: LocalDate): PriceEvents? {
        val from = today.minusYears(2)
        val middle = today.minusYears(1)
        val older = fetch(from, middle)?.takeIf { it.size >= minYearRows } ?: return null
        val newer = fetch(middle.plusDays(1), today.plusDays(AHEAD_DAYS))?.takeIf { it.size >= minYearRows } ?: return null
        return PriceEvents(from, today, Dividends.priceEvents(older + newer).sortedBy { it.exDate })
    }

    private suspend fun recent(last: PriceEvents, today: LocalDate): PriceEvents? {
        val start = last.to.minusDays(OVERLAP_DAYS)
        val rows = fetch(start, today.plusDays(AHEAD_DAYS))?.takeIf { it.isNotEmpty() } ?: return null
        val new = Dividends.priceEvents(rows)
        // What had already gone ex does not get cancelled: an answer missing most of it is cut short.
        val known = last.all.filter { it.exDate in start..last.to }
        if (known.count { it in new } * 2 < known.size) return null
        val from = maxOf(last.from, today.minusYears(2))
        val kept = last.all.filter { it.exDate >= from && it.exDate < start }
        return PriceEvents(from, today, (kept + new).distinct().sortedBy { it.exDate })
    }

    /** Null for a missing or damaged file: the header carries the number of events that must follow. */
    private fun load(): PriceEvents? = try {
        val lines = file.readLines()
        val (from, to, count) = lines.first().split(' ')
        val events = lines.drop(1).map { line ->
            val (date, action, symbol) = line.split(' ', limit = 3)
            PriceEvent(symbol, LocalDate.parse(date), PriceAction.valueOf(action))
        }
        PriceEvents(LocalDate.parse(from), LocalDate.parse(to), events).takeIf { events.size == count.toInt() }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun save(events: PriceEvents) {
        val text = buildString {
            append("${events.from} ${events.to} ${events.all.size}")
            events.all.forEach { append("\n${it.exDate} ${it.action} ${it.symbol}") }
        }
        try {
            val part = File(file.path + ".part")
            part.writeText(text)
            if (!part.renameTo(file)) part.delete()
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
    }
}
