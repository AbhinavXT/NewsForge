package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.ExchangeQuotes
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.ScreenerParser
import com.abhinavxt.newsforge.core.scan.DatedFacts
import com.abhinavxt.newsforge.core.scan.Formula.Fact
import com.abhinavxt.newsforge.core.scan.StockData
import com.abhinavxt.newsforge.data.net.NseJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class HomeListsTest {

    private val rows = ExchangeQuotes.fromRows(
        NseJson.rows(javaClass.getResourceAsStream("/nse/home-rows.json")!!.readBytes()), emptySet(), 0L,
    ).associateBy { it.symbol }
    private val universe = rows.keys.filter { ' ' !in it }

    private fun names(list: HomeList, top: Int = 5) = HomeLists.fromRows(list, universe, rows, top = top).entries.map { it.symbol }

    private fun row(
        symbol: String = "A", last: Double? = 100.0, previous: Double? = 100.0, open: Double? = 100.0,
        high: Double? = 101.0, low: Double? = 99.0, yearHigh: Double? = null, yearLow: Double? = null, volume: Long? = 10,
    ) = DeskPayload(
        symbol = symbol, kind = DeskPayload.KIND_EXCHANGE, timestampMillis = 0, ltp = last, previousClose = previous,
        dayOpen = open, dayHigh = high, dayLow = low, yearHigh = yearHigh, yearLow = yearLow, volume = volume,
    )

    // A Monday, so the session before it is the Friday.
    private val today = LocalDate.of(2026, 12, 21)
    private val friday = today.minusDays(3)

    private fun matches(list: HomeList, row: DeskPayload, prior: PriorDay? = null, day: LocalDate? = null) = HomeLists
        .fromRows(list, listOf("A"), mapOf("A" to row), prior?.let { mapOf("A" to it) }.orEmpty(), day = day).entries.isNotEmpty()

    @Test
    fun `ids are stable and unique`() {
        assertEquals(
            listOf(
                "most-active", "intraday-bullish", "intraday-bearish", "gap-up", "gap-down", "near-52w-low", "near-52w-high",
                "recovery", "high-near-open", "low-near-open", "debt-free", "quality-value", "dividend-cash",
                "quality-compounders", "growth", "growth-quality", "small-cap-growth", "large-cap-stability", "market-cap", "low-pe",
            ),
            HomeList.entries.map { it.id },
        )
        assertEquals(HomeList.GAP_UP, HomeList.byId("gap-up"))
        assertEquals(null, HomeList.byId("gone"))
    }

    @Test
    fun `price lists from the fixture`() {
        assertEquals(listOf("BOUNCE", "ATLOW", "BEAR", "BULL", "GAPUP"), names(HomeList.MOST_ACTIVE))
        assertEquals(listOf("BULL"), names(HomeList.BULLISH))
        assertEquals(listOf("BEAR"), names(HomeList.BEARISH))
        assertEquals(listOf("GAPUP", "BULL"), names(HomeList.GAP_UP))
        assertEquals(listOf("BOUNCE", "BEAR"), names(HomeList.GAP_DOWN))
        assertEquals(listOf("BEAR", "ATLOW"), names(HomeList.NEAR_LOW))
        assertEquals(listOf("GAPUP"), names(HomeList.NEAR_HIGH))
        assertEquals(listOf("BOUNCE"), names(HomeList.RECOVERY))
        assertEquals(listOf("ATHIGH"), names(HomeList.OPEN_HIGH))
        assertEquals(listOf("ATLOW"), names(HomeList.OPEN_LOW))
    }

    @Test
    fun `coverage counts only rows the list could judge`() {
        val gap = HomeLists.fromRows(HomeList.GAP_UP, universe + "ABSENT", rows)
        assertEquals(6, gap.considered)
        assertEquals(8, gap.universe)
        // ATHIGH and UNOPENED traded nothing.
        assertEquals(5, HomeLists.fromRows(HomeList.MOST_ACTIVE, universe, rows).considered)
    }

    @Test
    fun `missing or zero figures are not judged`() {
        for (list in listOf(HomeList.BULLISH, HomeList.GAP_UP, HomeList.GAP_DOWN, HomeList.OPEN_HIGH, HomeList.OPEN_LOW)) {
            for (open in listOf(null, 0.0)) {
                assertEquals(list.id, 0, HomeLists.fromRows(list, listOf("A"), mapOf("A" to row(open = open))).considered)
            }
        }
        assertEquals(0, HomeLists.fromRows(HomeList.MOST_ACTIVE, listOf("A"), mapOf("A" to row(last = null))).considered)
    }

    @Test
    fun `empty input gives no results`() {
        for (list in HomeList.entries.filterNot { it.fromPages }) {
            assertEquals(HomeListResult(emptyList(), 0, 0), HomeLists.fromRows(list, emptyList(), rows))
        }
        for (list in HomeList.entries.filter { it.fromPages }) {
            assertEquals(HomeListResult(emptyList(), 0, 1), HomeLists.fromPages(list, listOf("A"), emptyMap(), 0L))
        }
    }

    @Test
    fun `thresholds are inclusive`() {
        assertTrue(matches(HomeList.GAP_UP, row(open = 101.0)))
        assertTrue(!matches(HomeList.GAP_UP, row(open = 100.99)))
        assertTrue(matches(HomeList.GAP_DOWN, row(open = 99.0)))
        assertTrue(matches(HomeList.NEAR_LOW, row(last = 105.0, yearLow = 100.0)))
        assertTrue(!matches(HomeList.NEAR_LOW, row(last = 105.1, yearLow = 100.0)))
        assertTrue(matches(HomeList.NEAR_HIGH, row(last = 95.0, yearHigh = 100.0)))
        assertTrue(!matches(HomeList.NEAR_HIGH, row(last = 94.9, yearHigh = 100.0)))
        assertTrue(matches(HomeList.RECOVERY, row(last = 98.94, low = 97.0)))
        assertTrue(!matches(HomeList.RECOVERY, row(last = 99.5, low = 97.1)))
        assertTrue(matches(HomeList.OPEN_HIGH, row(last = 99.5, high = 100.1)))
        assertTrue(!matches(HomeList.OPEN_HIGH, row(high = 100.2)))
    }

    @Test
    fun `a gap is measured from the prior day's range when held`() {
        val open = row(open = 102.0)
        assertTrue(matches(HomeList.GAP_UP, open))
        assertTrue(!matches(HomeList.GAP_UP, open, PriorDay(friday, high = 101.5, low = 99.0)))
        assertTrue(!matches(HomeList.GAP_DOWN, row(open = 98.0), PriorDay(friday, high = 101.0, low = 98.5)))
    }

    @Test
    fun `a prior day the previous close is not inside is ignored`() {
        // Before a 1 to 5 split, or a file several sessions old.
        val old = PriorDay(friday, high = 520.0, low = 500.0)
        assertTrue(!matches(HomeList.GAP_DOWN, row(open = 100.0), old))
        assertTrue(matches(HomeList.GAP_UP, row(open = 102.0), old))
        // The close may be a shade outside the range.
        assertTrue(!matches(HomeList.GAP_UP, row(open = 102.0), PriorDay(friday, high = 101.5, low = 100.4)))
    }

    @Test
    fun `a prior day that is not the session before the row's is ignored`() {
        val open = row(open = 102.0)
        fun prior(date: LocalDate) = PriorDay(date, high = 101.5, low = 99.0)
        assertTrue(!matches(HomeList.GAP_UP, open, prior(friday), today))
        assertTrue(matches(HomeList.GAP_UP, open, prior(friday.minusDays(1)), today))
        assertTrue(matches(HomeList.GAP_UP, open, prior(today), today))
    }

    @Test
    fun `the prior day is the latest bar before the row's day`() {
        fun bar(date: LocalDate, high: Double) = Candle(MarketClock.closeMillis(date), high, high, high - 1, high, 1.0)
        val bars = listOf(bar(today, 130.0), bar(friday, 120.0), bar(friday.minusDays(1), 110.0))
        assertEquals(PriorDay(friday, 120.0, 119.0), PriorDay.before(bars, today))
        assertEquals(null, PriorDay.before(bars, friday.minusDays(1)))
    }

    @Test
    fun `a price far past its 52 week range is not near it`() {
        assertTrue(matches(HomeList.NEAR_LOW, row(last = 98.0, yearLow = 100.0)))
        assertTrue(matches(HomeList.NEAR_HIGH, row(last = 102.0, yearHigh = 100.0)))
        for ((list, stale) in listOf(HomeList.NEAR_LOW to row(last = 20.0, yearLow = 100.0), HomeList.NEAR_HIGH to row(last = 103.0, yearHigh = 100.0))) {
            assertEquals(HomeListResult(emptyList(), 0, 1), HomeLists.fromRows(list, listOf("A"), mapOf("A" to stale)))
        }
    }

    @Test
    fun `a page without the figure a list needs is not considered`() {
        val figures = mapOf("A" to good(), "B" to good() - Fact.PE)
        assertEquals(1, HomeLists.fromPages(HomeList.LOW_PE, figures.keys, figures, 0L).considered)
        assertEquals(2, HomeLists.fromPages(HomeList.MARKET_CAP, figures.keys, figures, 0L).considered)
        // No accounts, so nothing to judge ten years on.
        assertEquals(0, HomeLists.fromPages(HomeList.QUALITY_COMPOUNDERS, figures.keys, figures, 0L).considered)
    }

    @Test
    fun `a company with ten good years is a Coffee Can stock`() {
        val years = (2016..2026).toList()
        fun section(id: String, name: String, cells: List<Int>) = "<section id=\"$id\"><table class=\"data-table\"><thead><tr><th></th>" +
            years.joinToString("") { "<th>Mar $it</th>" } + "</tr></thead><tbody><tr><td>$name</td>" +
            cells.joinToString("") { "<td>$it</td>" } + "</tr></tbody></table></section>"
        val html = "<ul id=\"top-ratios\"><li><span class=\"name\">Current Price</span><span class=\"number\">1,450</span></li></ul>" +
            section("profit-loss", "Sales", listOf(4200, 4700, 5400, 6300, 6600, 6400, 7900, 9600, 10900, 12100, 13800)) +
            section("ratios", "ROCE %", listOf(21, 23, 24, 26, 22, 17, 24, 27, 25, 23, 24))
        val figures = DatedFacts(
            mapOf(Fact.ROE to 19.0, Fact.MARKET_CAP to 18500.0), emptyMap(),
            data = StockData(ScreenerParser.parse("A", html, 1L)),
        )
        val now = MarketClock.closeMillis(today)
        val result = HomeLists.fromPages(HomeList.QUALITY_COMPOUNDERS, listOf("A"), mapOf("A" to figures), now)
        assertEquals(listOf("A"), result.entries.map { it.symbol })
        assertEquals(1, result.considered)
    }

    @Test
    fun `too few pages is a share of a small universe`() {
        fun few(considered: Int, universe: Int) = HomeListResult(emptyList(), considered, universe).tooFewPages
        assertTrue(!few(19, 20))
        assertTrue(!few(12, 20))
        assertTrue(few(11, 20))
        assertTrue(!few(25, 500))
        assertTrue(few(24, 500))
        assertTrue(!few(1, 1))
        assertTrue(few(0, 1))
        assertTrue(!few(0, 0))
    }

    @Test
    fun `a day with no range is neither bullish nor at its open`() {
        val flat = row(last = 105.0, open = 105.0, high = 105.0, low = 105.0)
        for (list in listOf(HomeList.BULLISH, HomeList.OPEN_HIGH, HomeList.OPEN_LOW)) assertTrue(!matches(list, flat))
    }

    @Test
    fun `equal figures go by symbol and the list stops at the top`() {
        val same = ('A'..'G').map { "$it" }.associateWith { row(symbol = it) }
        val result = HomeLists.fromRows(HomeList.MOST_ACTIVE, same.keys.reversed(), same)
        assertEquals(listOf("A", "B", "C", "D", "E"), result.entries.map { it.symbol })
        assertEquals(7, result.considered)
    }

    private fun good(vararg change: Pair<Fact, Double>) = mapOf(
        Fact.SALES_GROWTH to 20.0, Fact.PROFIT_GROWTH to 20.0, Fact.ROCE to 25.0, Fact.ROE to 20.0,
        Fact.DEBT_EQUITY to 0.05, Fact.MARKET_CAP to 60000.0, Fact.PE to 30.0, Fact.MARGIN to 10.0,
        Fact.SALES_YOY to 20.0, Fact.PROFIT_YOY to 30.0, Fact.OPERATING_MARGIN to 20.0, Fact.CASH_SHARE to 100.0,
        Fact.FREE_CASH to 50.0, Fact.YIELD to 3.0, Fact.PAYOUT to 40.0,
    ) + change

    private fun pages(list: HomeList, figures: Map<String, Map<Fact, Double>>) =
        HomeLists.fromPages(list, figures.keys, figures, 0L).entries.map { it.symbol }

    @Test
    fun `company lists pass and fail on saved figures`() {
        val failing = mapOf(
            HomeList.DEBT_FREE to (Fact.DEBT_EQUITY to 0.1),
            HomeList.QUALITY_VALUE to (Fact.MARGIN to -1.0),
            HomeList.DIVIDEND_CASH to (Fact.FREE_CASH to -1.0),
            HomeList.GROWTH to (Fact.PROFIT_YOY to 25.0),
            HomeList.GROWTH_QUALITY to (Fact.ROCE to 18.0),
            HomeList.LARGE_STABLE to (Fact.MARKET_CAP to 50000.0),
            HomeList.LOW_PE to (Fact.PE to -4.0),
        )
        for ((list, change) in failing) assertEquals(list.id, listOf("GOOD"), pages(list, mapOf("GOOD" to good(), "BAD" to good(change))))
        assertEquals(
            listOf("SMALL"),
            pages(HomeList.SMALL_GROWTH, mapOf("SMALL" to good(Fact.MARKET_CAP to 4999.0), "BIG" to good(Fact.MARKET_CAP to 5000.0))),
        )
        // Needs both of its screens.
        assertEquals(emptyList<String>(), pages(HomeList.DIVIDEND_CASH, mapOf("A" to good(Fact.YIELD to 2.0))))
        // Ten years of accounts are not figures that can be given here.
        assertEquals(emptyList<String>(), pages(HomeList.QUALITY_COMPOUNDERS, mapOf("A" to good())))
    }

    @Test
    fun `market value goes down and P E goes up`() {
        val figures = mapOf("A" to good(Fact.MARKET_CAP to 10.0, Fact.PE to 5.0), "B" to good(Fact.MARKET_CAP to 20.0, Fact.PE to 8.0))
        assertEquals(listOf("B", "A"), pages(HomeList.MARKET_CAP, figures))
        assertEquals(listOf("A", "B"), pages(HomeList.LOW_PE, figures))
    }

    @Test
    fun `company coverage and too few pages`() {
        val universe = (1..100).map { "S$it" }
        val figures = universe.associateWith { emptyMap<Fact, Double>() } + universe.take(24).associateWith { good() }
        val result = HomeLists.fromPages(HomeList.MARKET_CAP, universe, figures, 0L)
        assertEquals(24, result.considered)
        assertEquals(100, result.universe)
        assertEquals(5, result.entries.size)
        assertTrue(result.tooFewPages)
        assertTrue(!HomeLists.fromPages(HomeList.MARKET_CAP, universe.take(10), figures, 0L).tooFewPages)
    }
}
