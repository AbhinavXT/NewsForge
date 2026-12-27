package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * One stock's live quote from NSE's own quote page: for readers without a broker login.
 *
 * The index list carries price and range but no VWAP; this call carries VWAP (NSE calls
 * it the average price), the order book's resting buy and sell totals, the day's
 * delivery so far, and the circuit band. It runs a minute or so delayed.
 */
data class SymbolSnapshot(
    val symbol: String,
    val ltp: Double,
    val previousClose: Double?,
    val open: Double?,
    val high: Double?,
    val low: Double?,
    val vwap: Double?,
    val volume: Long?,
    val yearHigh: Double?,
    val yearLow: Double?,
    /** Resting buy and sell quantity across the whole book. */
    val totalBuyQuantity: Long?,
    val totalSellQuantity: Long?,
    /** Delivery as a share of traded quantity, as NSE last published it today. */
    val deliveryPercent: Double?,
    val bandLow: Double?,
    val bandHigh: Double?,
    /** NSE's daily volatility figure, in per cent. */
    val dailyVolatility: Double?,
    val sectorIndex: String?,
    val pe: Double?,
    val sectorPe: Double?,
    val updatedAtMillis: Long?,
    /** When the phone read it, which [updatedAtMillis], NSE's stamp of the last trade, does not say. */
    val fetchedAtMillis: Long = 0,
    /** The series the quote is of: BE while the stock is trade-to-trade. */
    val series: String? = null,
    /** NSE's names of the indices the stock is in; empty when in none, null when NSE did not say. */
    val indices: List<String>? = null,
) {
    /** Share of the resting book on the buy side, 0–1; above a half leans to buyers. */
    val buyShare: Double?
        get() {
            val buy = totalBuyQuantity ?: return null
            val sell = totalSellQuantity ?: return null
            if (buy + sell <= 0) return null
            return buy.toDouble() / (buy + sell)
        }

    /** Distance to the upper circuit, per cent of price; null without a band. */
    val toUpperCircuitPercent: Double? get() = bandHigh?.let { (it - ltp) / ltp * 100.0 }
    val toLowerCircuitPercent: Double? get() = bandLow?.let { (ltp - it) / ltp * 100.0 }
}

object NseSymbolQuotes {

    fun url(symbol: String, series: String = NseSeries.EQ): String =
        "https://www.nseindia.com/api/NextApi/apiClient/GetQuoteApi?functionName=getSymbolData&marketType=N&series=$series&symbol=" +
            URLEncoder.encode(symbol.trim().uppercase(Locale.US), "UTF-8")

    /**
     * @param fields the response's `equityResponse[0]` with its sections (metaData,
     *   tradeInfo, priceInfo, orderBook, secInfo) flattened into one map, and `indexList`
     *   as one line per name.
     */
    fun parse(fields: Map<String, String?>, zone: ZoneId = MarketClock.ZONE): SymbolSnapshot? {
        val symbol = fields["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        val ltp = num(fields["lastPrice"])?.takeIf { it > 0 } ?: return null
        val band = fields["priceBand"]?.split('-')?.mapNotNull { num(it) }
        return SymbolSnapshot(
            symbol = symbol,
            ltp = ltp,
            previousClose = num(fields["previousClose"])?.takeIf { it > 0 },
            open = num(fields["open"])?.takeIf { it > 0 },
            high = num(fields["dayHigh"])?.takeIf { it > 0 },
            low = num(fields["dayLow"])?.takeIf { it > 0 },
            vwap = num(fields["averagePrice"])?.takeIf { it > 0 },
            volume = num(fields["totalTradedVolume"])?.toLong(),
            yearHigh = num(fields["yearHigh"])?.takeIf { it > 0 },
            yearLow = num(fields["yearLow"])?.takeIf { it > 0 },
            totalBuyQuantity = num(fields["totalBuyQuantity"])?.toLong(),
            totalSellQuantity = num(fields["totalSellQuantity"])?.toLong(),
            // In BE every share is delivered, and NSE gives 0.
            deliveryPercent = num(fields["deliveryToTradedQuantity"] ?: fields["deliveryTotradedQuantity"]).takeUnless { fields["series"]?.trim() == NseSeries.BE },
            bandLow = band?.takeIf { it.size == 2 }?.get(0),
            bandHigh = band?.takeIf { it.size == 2 }?.get(1),
            dailyVolatility = num(fields["cmDailyVolatility"]),
            sectorIndex = fields["pdSectorInd"]?.trim()?.takeIf { it.isNotEmpty() && it != "null" },
            pe = num(fields["pdSymbolPe"]),
            // NSE gives 0 for a sector it has no figure for.
            sectorPe = num(fields["pdSectorPe"])?.takeIf { it > 0 },
            updatedAtMillis = fields["lastUpdateTime"]?.let { stamp(it, zone) },
            series = fields["series"]?.trim(),
            indices = fields["indexList"]?.split('\n')?.filter { it.isNotBlank() },
        )
    }

    /**
     * Into the quote shape the rest of the app reads, as an exchange quote.
     *
     * Relative volume is estimated from the stock's own twenty-day average, scaled by how
     * much of a normal day's volume has usually traded by now — see [sessionShare]. The
     * desk's figure, built from the minute-by-minute profile, is better; this is close
     * enough to tell a quiet stock from one doing three times its usual business.
     */
    fun toPayload(snapshot: SymbolSnapshot, averageDailyVolume: Double?, nowMillis: Long): DeskPayload {
        val relative = relativeVolume(snapshot.volume, averageDailyVolume, nowMillis)
        return DeskPayload(
            symbol = snapshot.symbol,
            kind = DeskPayload.KIND_EXCHANGE,
            timestampMillis = snapshot.updatedAtMillis ?: nowMillis,
            ltp = snapshot.ltp,
            previousClose = snapshot.previousClose,
            vwap = snapshot.vwap,
            dayOpen = snapshot.open,
            dayHigh = snapshot.high,
            dayLow = snapshot.low,
            yearHigh = snapshot.yearHigh,
            yearLow = snapshot.yearLow,
            volume = snapshot.volume,
            relativeVolume = relative,
            timeKnown = snapshot.updatedAtMillis != null,
        )
    }

    /** Volume against what is normal by this time of day; null when either side is unknown. */
    fun relativeVolume(volume: Long?, averageDailyVolume: Double?, nowMillis: Long): Double? {
        val share = sessionShare(nowMillis) ?: return null
        if (volume == null || averageDailyVolume == null || averageDailyVolume <= 0) return null
        return volume / (averageDailyVolume * share)
    }

    /**
     * The share of a normal day's volume that has traded by [nowMillis], or null outside
     * the session.
     *
     * Volume is U-shaped through an Indian session: heavy in the first half hour, quiet at
     * lunch, heavy into the close. Modelled as a sixth of the day in the first fifteen
     * minutes and the rest spread evenly — crude, but it keeps a stock from reading as
     * "five times normal" at 09:20 merely because the day has barely started.
     */
    fun sessionShare(nowMillis: Long, zone: ZoneId = MarketClock.ZONE): Double? {
        val time = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalTime()
        val minutes = (time.hour * 60 + time.minute) - (9 * 60 + 15)
        if (minutes < 0) return null
        val session = 375.0
        if (minutes >= session) return 1.0
        val opening = 15.0
        val openingShare = 1.0 / 6
        return if (minutes < opening) {
            openingShare * maxOf(minutes, 1) / opening
        } else {
            openingShare + (1 - openingShare) * (minutes - opening) / (session - opening)
        }
    }

    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss", Locale.US)

    private fun stamp(text: String, zone: ZoneId): Long? = runCatching {
        LocalDateTime.parse(text.trim(), STAMP).atZone(zone).toInstant().toEpochMilli()
    }.getOrNull()

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}

/**
 * Intraday bars built from NSE's quote-page price line, for readers without the desk.
 *
 * The line is a price roughly every minute with no volume, so the bars have open, high,
 * low and close and zero volume. Enough for an opening range, pivots and a chart; not for
 * anything that needs volume, which treats a zero as "unknown" and steps aside.
 *
 * NSE stamps the points with India's wall-clock time written as if it were UTC, so
 * 09:15 arrives as 09:15Z. Corrected here, or every bar would sit five and a half hours
 * late.
 */
object NseIntradayBars {

    /** Pre-open points are the auction, not trading, and are left out. */
    const val NORMAL_MARKET = "NM"

    /** NSE's identifier is the symbol, the series and N, as its quote page gives it. */
    fun url(symbol: String, series: String = NseSeries.EQ): String =
        "https://www.nseindia.com/api/NextApi/apiClient/marketWatchApi?functionName=getSymbolgraphData&identifier=" +
            URLEncoder.encode(symbol.trim().uppercase(Locale.US) + "${series}N", "UTF-8") + "&flag=1D"

    data class Point(val wallMillis: Long, val price: Double, val phase: String?)

    fun bars(points: List<Point>, minutes: Int, zone: ZoneId = MarketClock.ZONE): List<Candle> {
        if (minutes < 1) return emptyList()
        val size = minutes * 60_000L
        val offset = zone.rules.getOffset(Instant.now()).totalSeconds * 1000L
        val trading = points.filter { (it.phase == null || it.phase == NORMAL_MARKET) && it.price > 0 }
            .map { it.copy(wallMillis = it.wallMillis - offset) }
            .sortedBy { it.wallMillis }
        return trading.groupBy { it.wallMillis - Math.floorMod(it.wallMillis, size) }
            .toSortedMap()
            .map { (start, group) ->
                Candle(
                    openTimeMillis = start,
                    open = group.first().price,
                    high = group.maxOf { it.price },
                    low = group.minOf { it.price },
                    close = group.last().price,
                    volume = 0.0,
                )
            }
    }
}

/** Gift Nifty and the rupee: the overnight cue before the Indian open. */
data class OvernightCue(
    val giftNifty: Double?,
    val giftNiftyChangePercent: Double?,
    val usdInr: Double?,
    val stampedAt: String?,
)
