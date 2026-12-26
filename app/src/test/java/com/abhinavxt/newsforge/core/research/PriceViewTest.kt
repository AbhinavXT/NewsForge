package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

/** The stock's page and the Portfolio both score through [PriceView]; what they hold besides must not matter. */
class PriceViewTest {
    private val now = 1_800_000_000_000L
    private val bars = (0 until 250).map { i ->
        val c = 100.0 + i * 0.4
        Candle(now - (250 - i) * 86_400_000L, c, c + 1, c - 1, c, 1000.0)
    }
    private val snapshot = SymbolSnapshot("A", 210.0, 200.0, null, null, null, 205.0, 5000, null, null, null, null, null, null, null, null, null, null, null, null)

    private fun score(polled: DeskPayload?): BuyStrength {
        val view = PriceView.of("A", bars, snapshot, polled, 1000.0, now)
        return BuyStrengthScorer.score(
            StrengthInputs("A", now, bars = bars, technicals = view.technicals, snapshot = snapshot, quote = view.quote, scanHits = view.hits),
        )
    }

    @Test
    fun aPolledQuoteTheOtherScreenLacksChangesNothing() {
        // The Portfolio often holds a polled quote where the stock's page has only just read its own.
        val older = PriceView.of("A", bars, snapshot.copy(ltp = 150.0), null, null, now).quote
        assertEquals(score(null), score(older))
    }
}
