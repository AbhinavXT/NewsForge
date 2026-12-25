package com.abhinavxt.newsforge.core.quote

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Daily bars from the exchange's own history endpoint, for when there is no desk.
 *
 * The OpenBB lesson — one interface, several providers, fall back when one is missing —
 * applied to the one series this app could not get without TickerForge. The desk stays
 * first: its bars are Kite's, adjusted and complete. This is the exchange's unadjusted
 * equity history, good enough for a scan or a chart when nothing better is running.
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
    fun nextApiUrlFor(symbol: String, to: LocalDate, days: Long = WINDOW_DAYS): String {
        val from = to.minusDays(days).format(REQUEST_DATE)
        val until = to.format(REQUEST_DATE)
        val encoded = java.net.URLEncoder.encode(symbol.trim().uppercase(Locale.US), "UTF-8")
        return "https://www.nseindia.com/api/NextApi/apiClient/GetQuoteApi?functionName=getHistoricalTradeData" +
            "&symbol=$encoded&series=EQ&fromDate=$from&toDate=$until"
    }

    /**
     * The newer route answers about a hundred days per request, so a year is asked for as
     * consecutive windows, newest first, ending at [today].
     */
    fun windowEnds(today: LocalDate, windows: Int = YEAR_WINDOWS): List<LocalDate> =
        (0 until windows).map { today.minusDays(it * (WINDOW_DAYS + 1)) }

    const val WINDOW_DAYS: Long = 90
    const val YEAR_WINDOWS: Int = 4

    /** Five years, for the strategy tester; the phone's own store keeps two. */
    const val MAX_WINDOWS: Int = 21

    fun parse(rows: List<Map<String, String?>>, zone: ZoneId = ZoneId.of("Asia/Kolkata")): List<Candle> =
        rows.mapNotNull { row ->
            val date = date(first(row, "CH_TIMESTAMP", "chTimestamp", "mTIMESTAMP", "mtimestamp")) ?: return@mapNotNull null
            val open = num(first(row, "CH_OPENING_PRICE", "chOpeningPrice")) ?: return@mapNotNull null
            val high = num(first(row, "CH_TRADE_HIGH_PRICE", "chTradeHighPrice")) ?: return@mapNotNull null
            val low = num(first(row, "CH_TRADE_LOW_PRICE", "chTradeLowPrice")) ?: return@mapNotNull null
            val close = num(first(row, "CH_CLOSING_PRICE", "chClosingPrice")) ?: return@mapNotNull null
            val volume = num(first(row, "CH_TOT_TRADED_QTY", "chTotTradedQty")) ?: 0.0
            Candle(date.atStartOfDay(zone).toInstant().toEpochMilli(), open, high, low, close, volume)
        }
            // One bar per day, the series NSE lists last for it winning — it re-sends
            // corrected rows rather than editing them.
            .associateBy { it.openTimeMillis }
            .values
            .sortedBy { it.openTimeMillis }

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
