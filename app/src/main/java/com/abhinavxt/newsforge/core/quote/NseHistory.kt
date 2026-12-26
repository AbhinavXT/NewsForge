package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Daily bars from the exchange's own history endpoint, for when the broker has none to give.
 *
 * The OpenBB lesson — one interface, several providers, fall back when one is missing. Kite's
 * bars are adjusted and complete; this is the exchange's unadjusted equity history, good
 * enough for a scan or a chart when nothing better is signed in.
 *
 * NSE has served this under two schemas (`CH_CLOSING_PRICE` and `chClosingPrice`), so
 * both spellings are read.
 */
object NseHistory {

    private val REQUEST_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.US)

    /** Bars a year back from [today], equity series only. */
    fun urlFor(symbol: String, today: LocalDate, days: Long = 365): String {
        val from = today.minusDays(days).format(REQUEST_DATE)
        val to = today.format(REQUEST_DATE)
        val encoded = java.net.URLEncoder.encode(symbol.trim().uppercase(Locale.US), "UTF-8")
        return "https://www.nseindia.com/api/historical/cm/equity?symbol=$encoded" +
            "&series=%5B%22EQ%22%5D&from=$from&to=$to"
    }

    /**
     * The same history through the route NSE's current quote pages use. Tried first: the
     * older `historical/cm/equity` route has been answering 503.
     */
    fun nextApiUrlFor(symbol: String, to: LocalDate, days: Long = WINDOW_DAYS, series: String = NseSeries.EQ): String {
        val from = to.minusDays(days).format(REQUEST_DATE)
        val until = to.format(REQUEST_DATE)
        val encoded = java.net.URLEncoder.encode(symbol.trim().uppercase(Locale.US), "UTF-8")
        return "https://www.nseindia.com/api/NextApi/apiClient/GetQuoteApi?functionName=getHistoricalTradeData" +
            "&symbol=$encoded&series=$series&fromDate=$from&toDate=$until"
    }

    /**
     * The newer route answers about a hundred days per request, so a year is asked for as
     * consecutive windows, newest first.
     */
    const val WINDOW_DAYS: Long = 90
    const val YEAR_WINDOWS: Int = 4

    /** Five years, for the strategy tester; the phone's own store keeps two. */
    const val MAX_WINDOWS: Int = 21

    fun parse(rows: List<Map<String, String?>>, zone: ZoneId = MarketClock.ZONE): List<Candle> = days(rows, zone).map { it.bar }

    /** One session, in the [series] it was traded in; [previousClose] is as NSE gives it, whatever the series before. */
    class Day(val day: LocalDate, val bar: Candle, val previousClose: Double?, val series: String)

    /** Oldest first. */
    fun days(rows: List<Map<String, String?>>, zone: ZoneId = MarketClock.ZONE): List<Day> =
        rows.mapNotNull { row ->
            val date = date(first(row, "CH_TIMESTAMP", "chTimestamp", "mTIMESTAMP", "mtimestamp")) ?: return@mapNotNull null
            val open = num(first(row, "CH_OPENING_PRICE", "chOpeningPrice")) ?: return@mapNotNull null
            val high = num(first(row, "CH_TRADE_HIGH_PRICE", "chTradeHighPrice")) ?: return@mapNotNull null
            val low = num(first(row, "CH_TRADE_LOW_PRICE", "chTradeLowPrice")) ?: return@mapNotNull null
            val close = num(first(row, "CH_CLOSING_PRICE", "chClosingPrice")) ?: return@mapNotNull null
            val volume = num(first(row, "CH_TOT_TRADED_QTY", "chTotTradedQty")) ?: 0.0
            Day(
                date, Candle(date.atStartOfDay(zone).toInstant().toEpochMilli(), open, high, low, close, volume),
                num(first(row, "CH_PREVIOUS_CLS_PRICE", "chPreviousClsPrice")), first(row, "CH_SERIES", "chSeries")?.trim() ?: NseSeries.EQ,
            )
        }
            // One bar per day, the series NSE lists last for it winning — it re-sends
            // corrected rows rather than editing them.
            .associateBy { it.day }
            .values
            .sortedBy { it.day }

    private val ROW_DATES = listOf(
        DateTimeFormatter.ISO_LOCAL_DATE,
        DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.US),
    )

    private fun date(raw: String?): LocalDate? {
        val text = raw?.trim()?.take(11)?.takeIf { it.isNotEmpty() } ?: return null
        val candidates = listOf(text.take(10), text)
        for (format in ROW_DATES) for (c in candidates) {
            runCatching { return LocalDate.parse(c, format) }
        }
        return null
    }

    private fun first(row: Map<String, String?>, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { row[it]?.takeIf(String::isNotBlank) }

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}

/**
 * A stock's history over the series NSE has traded it in. Shares are moved from EQ to BE, trade-to-trade, and
 * back for weeks or months, and NSE's history answers for one series at a time.
 */
object NseSeries {
    const val EQ = "EQ"
    const val BE = "BE"

    /** More sessions running than this without a bar are taken for a hole, not for holidays the calendar does not know. */
    const val HOLE = 5
    private const val ROUNDING = 0.006

    fun other(series: String) = if (series == EQ) BE else EQ

    /** Trading days after [from] and before [to]. */
    fun sessionsBetween(from: LocalDate, to: LocalDate): Int =
        generateSequence(from.plusDays(1)) { it.plusDays(1) }.takeWhile { it < to }.count(MarketClock::isTradingDay)

    /**
     * Whether sessions are missing between two rows. NSE gives the previous close as traded, on an ex-date too
     * (BOSCHLTD, a split and bonus of 20 on 23 Dec 2026: 54735, the close before, over a close of 3270). So it matches over a
     * split, over days without trades and over a holiday the calendar does not know.
     */
    fun hole(older: NseHistory.Day, newer: NseHistory.Day): Boolean =
        newer.previousClose != null && kotlin.math.abs(newer.previousClose - older.bar.close) > ROUNDING && sessionsBetween(older.day, newer.day) > 0

    /**
     * Reads [windows] windows back from [today] in the series the stock traded in then, [start] being the newest.
     * The other series is asked only for sessions seen to be missing. A day in both keeps its EQ row.
     *
     * @param ask one series over the days up to a date; null when NSE did not answer, which ends the walk.
     * @param mayAsk whether to look for sessions missing just before a day, or before now for null.
     * @param asked told whether there were any.
     * @param cut called when part of it did not answer.
     */
    suspend fun walk(
        today: LocalDate,
        windows: Int,
        start: String,
        mayAsk: (before: LocalDate?) -> Boolean,
        asked: (before: LocalDate?, found: Boolean) -> Unit,
        cut: () -> Unit,
        ask: suspend (series: String, to: LocalDate, days: Long) -> List<NseHistory.Day>?,
    ): List<NseHistory.Day> {
        val step = NseHistory.WINDOW_DAYS + 1
        val floor = today.minusDays(windows * step - 1)
        val held = java.util.TreeMap<LocalDate, NseHistory.Day>()
        fun result() = held.values.toList()
        fun keep(days: List<NseHistory.Day>) = days.forEach { if (held[it.day]?.series != EQ || it.series == EQ) held[it.day] = it }

        /** Asks [series] for [from] to [to], newest first, until it has no more; false when it did not answer. */
        suspend fun fill(series: String, from: LocalDate, to: LocalDate, before: LocalDate?): Boolean {
            var end = to
            var found = false
            while (end >= from) {
                val page = ask(series, end, minOf(NseHistory.WINDOW_DAYS, java.time.temporal.ChronoUnit.DAYS.between(from, end))) ?: return false
                if (page.isEmpty()) break
                found = true
                keep(page)
                end = end.minusDays(step)
            }
            asked(before, found)
            return true
        }

        var series = start
        var to = today
        while (to >= floor) {
            val newer = held.firstEntry()?.value
            val page = ask(series, to, NseHistory.WINDOW_DAYS) ?: return result().also { cut() }
            keep(page)
            if (page.isEmpty()) {
                // Listed later than this, or in the other series until just before the oldest day held.
                if (!mayAsk(newer?.day)) return result()
                val end = newer?.day?.minusDays(1) ?: today
                series = other(series)
                if (!fill(series, end.minusDays(NseHistory.WINDOW_DAYS), end, newer?.day)) return result().also { cut() }
                if (held.firstEntry()?.value === newer) return result()
                to = end.minusDays(step)
                continue
            }
            for ((a, b) in (page + listOfNotNull(newer)).zipWithNext()) {
                if (hole(a, b) && mayAsk(b.day) && !fill(other(series), a.day.plusDays(1), b.day.minusDays(1), b.day)) return result().also { cut() }
            }
            // The newest session can be late in NSE's history, so one missing says something only of a stock last seen in BE.
            val last = page.last().day
            if (newer == null && sessionsBetween(last, today) >= (if (start == EQ) 2 else 1) && mayAsk(null) &&
                !fill(other(series), last.plusDays(1), today, null)
            ) return result().also { cut() }
            to = to.minusDays(step)
        }
        val oldest = held.firstKey()
        if (sessionsBetween(floor.minusDays(1), oldest) > HOLE && mayAsk(oldest) && !fill(other(held.getValue(oldest).series), floor, oldest.minusDays(1), oldest)) cut()
        return result()
    }
}
