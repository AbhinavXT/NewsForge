package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.Studies
import java.time.Instant

/**
 * What the scans say about one company: PKScreener's "find a stock across scanners",
 * plus the levels a trader reads off before the open.
 */
data class SymbolSignals(
    /** Rules firing on the newest bar, fresh first. */
    val hits: List<ScanHit> = emptyList(),
    /** Each hit rule's record on this company alone, at [HORIZON] sessions. */
    val records: Map<String, ForwardStats> = emptyMap(),
    val pivots: Studies.Pivots? = null,
    /** Start of the session the pivots were taken from. */
    val pivotsFromMillis: Long? = null,
    /** VWAP since the newest story on the company, with what it was anchored to. */
    val storyVwap: Studies.AnchoredVwap? = null,
    val storyTitle: String? = null,
    /** True when [storyVwap] came from five-minute bars rather than daily ones. */
    val intradayVwap: Boolean = false,
    val last: Double? = null,
) {
    val isEmpty: Boolean get() = hits.isEmpty() && pivots == null && storyVwap == null

    companion object {
        const val HORIZON = 5
    }
}

object SymbolSignalsBuilder {

    /** A newest bar older than this means the series stopped updating. */
    private const val FRESH_BAR_MS = 5L * 24 * 60 * 60 * 1000

    fun build(
        symbol: String,
        daily: List<Candle>,
        intraday: List<Candle>,
        newestStory: Pair<Long, String>?,
        lastPrice: Double?,
        rules: List<ScanRule>,
        nowMillis: Long,
        /** From [EventGaps.of]; null while the list of ex-dates is still being read, and then no scan is reported. */
        gaps: EventGaps?,
    ): SymbolSignals {
        val hits = (if (gaps == null) emptyList() else ScanEngine.run(symbol, daily, rules, newerThanMillis = nowMillis - FRESH_BAR_MS, gaps = gaps))
            .sortedWith(compareBy({ !it.fresh }, { !it.rule.isPipe }, { it.rule.name }))
        val records = hits.mapNotNull { hit ->
            ScanEngine.backtest(hit.rule, mapOf(symbol to daily), listOf(SymbolSignals.HORIZON))
                .at(SymbolSignals.HORIZON)?.let { hit.rule.id to it }
        }.toMap()

        val session = completedSession(daily, nowMillis)
        val vwap = newestStory?.let { (at, _) ->
            Studies.anchoredVwap(intraday, at)?.let { it to true }
                ?: Studies.anchoredVwap(daily, at)?.let { it to false }
        }
        return SymbolSignals(
            hits = hits,
            records = records,
            pivots = session?.let(Studies::pivots),
            pivotsFromMillis = session?.openTimeMillis,
            storyVwap = vwap?.first,
            storyTitle = newestStory?.second?.takeIf { vwap != null },
            intradayVwap = vwap?.second == true,
            last = lastPrice ?: intraday.lastOrNull()?.close ?: daily.lastOrNull()?.close,
        )
    }

    /**
     * The newest session that has finished: the newest bar, unless it is today's and the
     * market is still open — a forming bar's high and low are not yet the day's.
     */
    fun completedSession(daily: List<Candle>, nowMillis: Long): Candle? {
        val newest = daily.lastOrNull() ?: return null
        val zone = MarketClock.ZONE
        val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
        val barDay = Instant.ofEpochMilli(newest.openTimeMillis).atZone(zone).toLocalDate()
        val forming = barDay == now.toLocalDate() && now.toLocalTime() < MarketClock.CLOSE_TIME
        return if (forming) daily.getOrNull(daily.size - 2) else newest
    }
}
