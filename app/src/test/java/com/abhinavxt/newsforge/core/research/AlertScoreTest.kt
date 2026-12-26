package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.filings.PledgeReading
import com.abhinavxt.newsforge.core.filings.SastDeal
import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AlertScoreTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    @Test
    fun aReadOfTheFilingsCannotRaiseABandAlert() {
        val bars = (0 until 250).map { i ->
            val c = 100.0 + i * 0.4
            Candle(now - (250 - i) * day, c, c + 1, c - 1, c, 1000.0)
        }
        val plain = StrengthInputs("A", now, bars = bars, technicals = Technicals.from(bars, null))
        val read = plain.copy(
            insidersRead = true,
            insiderTrades = listOf(InsiderTrade("A", "A", "P", "Promoter", false, "Sell", 100_000, 5e8, 10.0, "Market Sale", null, now - day, null)),
            sast = listOf(SastDeal("A", "A", "F", false, 100_000, 3.0, 2.0, "Open Market", false, now - day, null)),
            pledge = PledgeReading("A", 50.0, 80.0, null),
        )
        assertNotEquals(BuyStrengthScorer.score(plain).score, BuyStrengthScorer.score(read).score)
        assertEquals(BuyStrengthScorer.score(plain), BuyStrengthScorer.alertScore(read))
        val before = StrengthSnapshot.of(BuyStrengthScorer.alertScore(plain), "2026-12-24")
        val after = StrengthSnapshot.of(BuyStrengthScorer.alertScore(read), "2026-12-25")
        assertEquals(emptyList<StrengthChange>(), StrengthChanges.diff(mapOf("A" to before), listOf(after)))
    }
}
