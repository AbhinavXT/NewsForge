package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.NseSymbolQuotes
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanRule

/** What the score reads from price, put together one way for the stock's page and the Portfolio. */
data class PriceView(val quote: DeskPayload?, val technicals: Technicals?, val hits: List<ScanHit>) {
    companion object {
        private const val FRESH_BAR_MS = 5L * 24 * 60 * 60 * 1000

        /** [snapshot], the stock's own live quote, is preferred to the [polled] one. */
        fun of(
            symbol: String,
            bars: List<Candle>,
            snapshot: SymbolSnapshot?,
            polled: DeskPayload?,
            averageVolume: Double?,
            nowMillis: Long,
        ): PriceView {
            val quote = snapshot?.let { NseSymbolQuotes.toPayload(it, averageVolume, nowMillis) } ?: polled
            val hits = if (bars.isEmpty()) emptyList() else ScanEngine.run(symbol, bars, ScanRule.BUILT_IN, newerThanMillis = nowMillis - FRESH_BAR_MS)
            return PriceView(quote, Technicals.from(bars, snapshot?.ltp ?: quote?.ltp), hits)
        }
    }
}
