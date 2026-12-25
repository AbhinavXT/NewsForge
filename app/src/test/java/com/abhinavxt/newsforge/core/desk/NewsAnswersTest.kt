package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.desk.NewsAnswers.Headline
import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.filings.PledgeReading
import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.DeliveryHistory
import com.abhinavxt.newsforge.core.ta.OrderBlock
import com.abhinavxt.newsforge.core.ta.ZoneAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class NewsAnswersTest {

    private val now = 1_766_650_000_000L
    private val hour = 60L * 60 * 1000

    private fun trade(symbol: String, buy: Boolean?, rupees: Double?, person: String = "A") = InsiderTrade(
        symbol, symbol, person, "Promoter", buy, "x", 100, rupees, null, "", LocalDate.of(2026, 12, 1), now, null,
    )

    @Test fun newsIsNewestFirstAndCapped() {
        val stories = (1..12).map { Headline("Story $it", "Mint", now - it * hour) }.reversed()
        val lines = NewsAnswers.news("BEL", stories, now).text.lines()
        assertEquals(9, lines.size)
        assertEquals("Story 1 (Mint, 1h ago)", lines[1])
        assertEquals(
            "No news on BEL on the phone, and Google News returned nothing.",
            NewsAnswers.news("BEL", emptyList(), now).text,
        )
    }

    @Test fun searchCountsWhatItCutsAndNamesStocks() {
        val answer = NewsAnswers.search("order", (1..13).map { Headline("Win $it", "Mint", now, listOf("BEL")) })
        assertTrue(answer.text.startsWith("13 matches for \"order\":"))
        assertTrue(answer.text.contains("· Win 1 (BEL)"))
        assertTrue(answer.text.endsWith("and 3 more"))
        assertEquals(listOf("BEL"), answer.symbols)
        assertEquals("Nothing matches \"zz\".", NewsAnswers.search("zz", emptyList()).text)
    }

    @Test fun noAnswerIsNotNoTrades() {
        fun one(unread: Int, unanswered: Boolean) =
            NewsAnswers.insider("BEL", emptyList(), unread, 0, null, unanswered, pledgeUnanswered = false).text
        val failed = one(0, true)
        assertTrue(failed.startsWith("NSE did not answer for BEL"))
        assertFalse(failed.contains("No insider trades"))
        assertTrue(one(0, false).startsWith("No insider trades filed"))
        assertTrue(one(2, false).contains("could not be read"))
    }

    @Test fun insiderNetAndPledge() {
        val text = NewsAnswers.insider(
            "BEL",
            listOf(trade("BEL", true, 1e7, "A"), trade("BEL", false, 3e7, "B")),
            0,
            0,
            PledgeReading("BEL", 51.2, 12.0, "30-Sep-2026"),
            false,
            false,
        ).text
        assertTrue(text, text.contains("bought ₹1.00 Cr, sold ₹3.00 Cr, net -₹2.00 Cr"))
        assertTrue(text, text.contains("Promoters hold 51.2%; 12.0% of the promoters' stake is pledged (as of 30-Sep-2026)."))
    }

    @Test fun insiderForYoursCutsAndCounts() {
        val checked = (10..39).map { "S$it" }
        val trades = checked.take(12).map { trade(it, true, 1e7) }
        val text = mineText(checked, left = 5, trades = trades, unanswered = setOf("S39"))
        assertTrue(text, text.contains("S10: 1 buy, net +₹1.00 Cr"))
        assertTrue(text, text.contains("and 4 more"))
        assertTrue(text, text.contains("NSE did not answer for S39."))
        val none = mineText(listOf("BEL"), unanswered = setOf("BEL"))
        assertEquals("NSE did not answer for the filings, so no insider trades are known.", none)
    }

    private fun mineText(
        checked: List<String>,
        left: Int = 0,
        trades: List<InsiderTrade> = emptyList(),
        pledges: Map<String, PledgeReading> = emptyMap(),
        unanswered: Set<String> = emptySet(),
    ) = NewsAnswers.insiderMine(checked, left, trades, emptyList(), emptyList(), pledges, unanswered, emptySet()).text

    @Test fun bareInsiderAsksAboutTenHeldFirstAndSaysSo() {
        val mine = (10..33).map { "S$it" }
        val checked = NewsAnswers.insiderStocks(held = listOf("S33", "S32"), mine = mine)
        assertEquals(listOf("S32", "S33") + mine.take(8), checked)
        val text = mineText(checked, left = mine.size - checked.size)
        assertTrue(text, text.contains("Checked 10 of 24, held ones first. For another, type `insider SYM`."))
    }

    @Test fun aPledgeDoesNotHideThatNoFilingListCame() {
        val text = mineText(listOf("BEL"), pledges = mapOf("BEL" to PledgeReading("BEL", 51.0, 12.0, null)), unanswered = setOf("BEL"))
        assertTrue(text, text.startsWith("NSE did not answer for the filings"))
        assertTrue(text, text.contains("BEL: 12.0% pledged"))
    }

    @Test fun filingsPastTheCapAreNotCalledUnreadable() {
        val text = NewsAnswers.insider("BEL", listOf(trade("BEL", true, 1e7)), 3, 3, null, false, false).text
        assertTrue(text, text.contains("3 filings not read: only the newest are opened."))
        assertFalse(text, text.contains("could not be read"))
    }

    @Test fun anUnansweredPledgeRequestIsNotNoPledge() {
        val failed = NewsAnswers.insider("BEL", emptyList(), 0, 0, null, false, pledgeUnanswered = true).text
        assertTrue(failed, failed.contains("NSE did not answer for BEL's pledge figures."))
        assertFalse(failed, failed.contains("listed no pledge"))
    }

    @Test fun deliveryAgainstUsual() {
        val days = (1..7).map { DeliveryDay(LocalDate.of(2026, 12, it), if (it == 7) 300.0 else 100.0, 50.0, 110.0, 100.0) }
        val spike = DeliveryHistory.spike("BEL", days)!!
        val text = NewsAnswers.delivery("BEL", spike, days.size).text
        assertTrue(text, text.contains("on 7 Dec") && text.contains("3.0× the usual shares: heavy buying to hold"))
        assertTrue(NewsAnswers.delivery("BEL", null, 3).text.startsWith("Only 3 days"))
        assertTrue(NewsAnswers.delivery("BEL", null, 0).text.contains("not in NSE's delivery files"))
        val many = (1..12).map { spike.copy(symbol = "S$it") }
        assertTrue(NewsAnswers.deliveryMine(LocalDate.of(2026, 12, 7), 20, many).text.endsWith("and 2 more"))
        assertEquals(
            "None of your 4 stocks had 2.0× its usual delivery on 7 Dec.",
            NewsAnswers.deliveryMine(LocalDate.of(2026, 12, 7), 4, emptyList()).text,
        )
    }

    @Test fun orderBlockSaysWhereThePriceIsAndWhen() {
        val block = OrderBlock(true, 408.0, 400.0, 0, 1, now, 2.0)
        val zones = ZoneAnalysis(
            block, null, block, 0.5, -1.0, null, null, emptyList(), emptyList(), emptyList(), null, false, 8.0,
        )
        val text = NewsAnswers.orderBlock("BEL", zones, 412.0, "last close", now, null, null).text
        assertTrue(text, text.contains("bullish order block ₹400.00 to ₹408.00 in play; price ₹412.00 is 1.00% above it."))
        assertTrue(text, text.contains("Price: last close, 25 Dec"))
        assertTrue(text, text.contains("No live bearish block."))
        assertEquals("No live order block for BEL.", NewsAnswers.orderBlock("BEL", null, 412.0, "NSE", now, null, null).text)
    }
}
