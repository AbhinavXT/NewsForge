package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Test

class ExtraReasonsTest {
    private fun score(horizon: Horizon, vararg factors: Pair<String, String>) = horizon to
        StockScore("ABC", horizon, 50, Verdict.NEUTRAL, factors.map { Factor(it.first, -1.0, 1.0, it.second) }, 1.0)

    @Test
    fun onlyWhatBuyStrengthDoesNotSayIsKept() {
        val scores = mapOf(
            score(Horizon.SWING, "Trend" to "t", "Momentum" to "m", "RSI" to "r"),
            score(Horizon.LONG_TERM, "ROE" to "e", "Profit growth" to "p", "Sales growth" to "s"),
            score(Horizon.INTRADAY, "VWAP" to "v", "Circuit" to "1.0% from the lower circuit"),
        )
        assertEquals(listOf("Momentum", "Profit growth", "Sales growth", "Circuit"), ExtraReasons.of(scores).map { it.label })
    }

    @Test
    fun theUpperCircuitIsLeftToTheRedFlags() {
        val scores = mapOf(score(Horizon.INTRADAY, "Circuit" to "1.0% from the upper circuit: may freeze"))
        assertEquals(emptyList<Factor>(), ExtraReasons.of(scores))
    }
}
