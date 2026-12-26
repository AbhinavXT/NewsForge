package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.ScreenerParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Locale
import kotlin.math.pow

class RecordScreensTest {

    private val now = MarketClock.closeMillis(LocalDate.of(2026, 12, 26))
    private val bars = listOf(Candle(MarketClock.closeMillis(LocalDate.of(2026, 12, 24)), 100.0, 100.0, 100.0, 100.0, 1.0))

    /** Made-up accounts that pass every screen: row name to figures, oldest first and ending at the newest period. */
    private val years = (0..10).toList()
    private fun rising(from: Double) = years.map { from * 1.15.pow(it) }
    private val profitAndLoss = mapOf(
        "Sales" to rising(1000.0),
        "Net Profit" to rising(100.0),
        "EPS in Rs" to rising(5.0),
        "Dividend Payout %" to years.map { 30.0 },
        "Interest" to years.map { 10.0 },
        "Profit before tax" to years.map { 400.0 },
    )
    private val balance = mapOf("Borrowings" to listOf(200.0, 200.0, 150.0, 100.0), "Fixed Assets" to listOf(100.0, 100.0, 100.0, 150.0))
    private val ratios = mapOf("ROCE %" to years.map { 30.0 })
    private val quarters = mapOf("Net Profit" to listOf(10.0, 11.0, 12.0, 13.0))
    private val holdings = mapOf("FIIs" to listOf(2.0, 2.0, 2.0, 3.5))
    private val facts = mapOf(
        Formula.Fact.ROE to 20.0, Formula.Fact.ROCE to 30.0, Formula.Fact.MARKET_CAP to 2000.0,
        Formula.Fact.PB to 3.0, Formula.Fact.DEBT_EQUITY to 0.1,
    )

    private fun table(columns: List<String>, rows: Map<String, List<Double>>) =
        "<table class=\"data-table\"><thead><tr><th></th>" + columns.joinToString("") { "<th>$it</th>" } + "</tr></thead><tbody>" +
            rows.entries.joinToString("") { (name, cells) ->
                "<tr><td>$name</td>" + cells.joinToString("") { "<td>${String.format(Locale.US, "%.4f", it)}</td>" } + "</tr>"
            } + "</tbody></table>"

    /** The good company, with [change] rows replaced and [drop] rows left off the page. */
    private fun page(change: Map<String, List<Double>>, drop: String?): Fundamentals {
        fun rows(of: Map<String, List<Double>>, section: String) =
            of.mapValues { (name, cells) -> change["$section$name"] ?: cells }.filterKeys { "$section$it" != drop }
        val annual = years.map { "Mar ${2016 + it}" }
        val three = listOf("Dec 2025", "Mar 2026", "Jun 2026", "Sep 2026")
        val html = "<ul id=\"top-ratios\"><li><span class=\"name\">Current Price</span><span class=\"number\">10</span></li></ul>" +
            listOf(
                "profit-loss" to table(annual, rows(profitAndLoss, "")),
                "balance-sheet" to table(annual.takeLast(4), rows(balance, "")),
                "ratios" to table(annual, rows(ratios, "")),
                "quarters" to table(three, rows(quarters, "q:")),
                "shareholding" to table(three, rows(holdings, "")),
            ).joinToString("") { (id, t) -> "<section id=\"$id\">$t</section>" }
        return requireNotNull(ScreenerParser.parse("X", html, 1L))
    }

    private fun screen(id: String) = ScanRule.RECORD_SCREENS.single { it.id == "screen:$id" }

    private fun judge(id: String, page: Fundamentals, known: Map<Formula.Fact, Double>): Boolean? =
        Formula.judge(screen(id).formula!!, ScanInput(bars, DatedFacts(known, emptyMap(), data = StockData(page)), nowMillis = now), 0)

    private fun check(id: String, failing: Pair<String, List<Double>>, missing: String) {
        assertEquals("$id passes", true, judge(id, page(emptyMap(), null), facts))
        assertEquals("$id fails", false, judge(id, page(mapOf(failing), null), facts))
        assertNull("$id missing", judge(id, page(emptyMap(), missing), facts))
    }

    @Test
    fun `each screen passes, fails and does not match on a missing figure`() {
        check("coffee-can", "Sales" to years.map { 1000.0 }, "ROCE %")
        check("ten-year-earnings", "Dividend Payout %" to years.map { 10.0 }, "Net Profit")
        check("quarterly-growers", "q:Net Profit" to listOf(10.0, 11.0, 13.0, 12.0), "q:Net Profit")
        check("fii-buying", "FIIs" to listOf(2.0, 2.0, 2.0, 2.5), "FIIs")
        check("returns-price", "Profit before tax" to years.map { 100.0 }, "Interest")
        check("growth-per-share", "EPS in Rs" to years.map { 5.0 * 1.12.pow(it) }, "EPS in Rs")
        check("less-debt", "Borrowings" to listOf(200.0, 200.0, 150.0, 250.0), "Fixed Assets")
    }

    @Test
    fun `a company that lost money over ten years is not cheap`() =
        assertEquals(false, judge("ten-year-earnings", page(mapOf("Net Profit" to years.map { -100.0 }), null), facts))

    @Test
    fun `four shrinking losses are not growth`() =
        assertEquals(false, judge("quarterly-growers", page(mapOf("q:Net Profit" to listOf(-40.0, -30.0, -20.0, -10.0)), null), facts))

    @Test
    fun `quarter screens do not call an old quarter recent`() {
        for (id in listOf("quarterly-growers", "fii-buying")) {
            val note = screen(id).note
            assertTrue(note, "up to nine months old" in note)
            assertTrue(note, listOf("last three", "a quarter ago", "since").none { it in note })
        }
        assertTrue("must be a profit" in screen("quarterly-growers").note)
    }

    @Test
    fun `they know today only, need just the accounts and have their own ids`() {
        assertTrue(ScanRule.RECORD_SCREENS.all { it.noStreak && it.onlyToday && it.accountsOnly && it in ScanRule.SCREENS })
        val ids = (ScanRule.SCREENS + ScanRule.BUILT_IN + ScanRule.MOVES).map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(
            listOf("coffee-can", "ten-year-earnings", "quarterly-growers", "fii-buying", "returns-price", "growth-per-share", "less-debt"),
            ScanRule.RECORD_SCREENS.map { it.id.removePrefix(ScanRule.SCREEN_PREFIX) },
        )
    }

    /*
     * Worked out from the saved pages, none passes:
     * TCS: sales up 4.6% last year (255,324 to 267,021) and 9.4% a year over ten; 916,462 is 24.5 times the
     * ten-year average profit of 37,391; profit fell 13,784 to 13,420 two quarters back; FIIs 9.07 to 9.01;
     * 65,487 + 1,227 is 7.2% of 916,462 + 11,283; debt 11,283 against 7,688.
     * SBIN: sales up 5.0% last year and 8.8% a year over ten; 1,002,646 is 26.7 times 37,620; profit fell
     * 22,176 to 20,508; FIIs held 10.81; ROCE 6.13; debt 777,302 against 521,152.
     */
    @Test
    fun `the saved pages`() {
        for ((name, known) in listOf(
            "tcs" to mapOf(Formula.Fact.ROE to 51.8, Formula.Fact.ROCE to 63.0, Formula.Fact.MARKET_CAP to 916_462.0, Formula.Fact.PB to 2533.0 / 329, Formula.Fact.DEBT_EQUITY to 0.1),
            "sbin" to mapOf(Formula.Fact.ROE to 15.4, Formula.Fact.ROCE to 6.13, Formula.Fact.MARKET_CAP to 1_002_646.0, Formula.Fact.PB to 1086.0 / 728, Formula.Fact.DEBT_EQUITY to 1.1),
        )) {
            val html = requireNotNull(javaClass.getResourceAsStream("/research/screener-$name.html")).use { it.readBytes().decodeToString() }
            val saved = requireNotNull(ScreenerParser.parse("X", html, 1L))
            for (rule in ScanRule.RECORD_SCREENS) {
                assertEquals("$name ${rule.id}", false, judge(rule.id.removePrefix(ScanRule.SCREEN_PREFIX), saved, known))
            }
        }
    }
}
