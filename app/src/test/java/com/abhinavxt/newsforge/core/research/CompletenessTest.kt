package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.SymbolSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletenessTest {
    private val now = 1_800_000_000_000L
    private val quote = SymbolSnapshot("A", 100.0, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null)

    private fun accounts(ageHours: Long) = Fundamentals(
        "A", null, null, null, null, null, null, null, null, null, null, null, null, null,
        promoterHolding = null, promoterChange = null, fiiHolding = null, diiHolding = null,
        fetchedAtMillis = now - ageHours * 3_600_000,
    )

    private fun complete(fundamentals: Fundamentals?, none: Boolean = false) =
        BuyStrengthScorer.score(StrengthInputs("A", now, snapshot = quote, insidersRead = true, fundamentals = fundamentals, noAccounts = none)).complete

    @Test
    fun staleAccountsAreNotCompleteAndNoneToHaveIs() {
        assertTrue(complete(accounts(2)))
        assertFalse(complete(accounts(30)))
        assertFalse(complete(null))
        assertTrue(complete(null, none = true))
    }

    @Test
    fun aSymbolNseHasNoQuoteForIsNotWaitingForOne() {
        val inputs = StrengthInputs("A", now, insidersRead = true, fundamentals = accounts(2))
        assertFalse(BuyStrengthScorer.score(inputs).complete)
        assertTrue(BuyStrengthScorer.score(inputs.copy(noQuote = true)).complete)
    }

    @Test
    fun anEmptyRatioListMeansNoAccountsAndAnyOtherPageDoesNot() {
        val etf = """<ul id="top-ratios"><li><span class="name">Market Cap</span><span class="number"></span></li></ul>"""
        assertTrue(ScreenerParser.hasNoAccounts(etf))
        assertFalse(ScreenerParser.hasNoAccounts(etf.replace("<span class=\"number\"></span>", "<span class=\"number\">12</span>")))
        assertFalse(ScreenerParser.hasNoAccounts("<html>Please log in</html>"))
    }
}
