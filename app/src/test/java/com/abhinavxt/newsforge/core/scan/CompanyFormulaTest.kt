package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.ScreenerParser
import com.abhinavxt.newsforge.core.strategy.FormulaStrategy
import com.abhinavxt.newsforge.core.ta.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CompanyFormulaTest {

    private fun saved(name: String): Fundamentals {
        val html = requireNotNull(javaClass.getResourceAsStream("/research/$name")).use { it.readBytes().decodeToString() }
        return requireNotNull(ScreenerParser.parse("X", html, 1L))
    }

    private val tcs = saved("screener-tcs.html")
    private val sbin = saved("screener-sbin.html")

    /** Weekdays up to Thu 24 December 2026. */
    private val dates = generateSequence(LocalDate.of(2026, 12, 24)) { it.minusDays(1) }
        .filter(MarketClock::isTradingDay).take(300).toList().reversed()
    private val bars = dates.mapIndexed { i, d -> close(d, 100.0 + i % 7) }
    private val nifty = bars.associate { day(it) to it.close * 10 }
    private val later = MarketClock.closeMillis(LocalDate.of(2026, 12, 26))

    private fun close(d: LocalDate, price: Double) = Candle(MarketClock.closeMillis(d), price, price, price, price, 1_000_000.0)

    private fun day(bar: Candle) = java.time.Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()

    private fun facts(page: Fundamentals? = tcs, delivery: Boolean = true) = DatedFacts(
        mapOf(Formula.Fact.PE to 20.0, Formula.Fact.ROE to 50.0, Formula.Fact.ROCE to 60.0, Formula.Fact.MARKET_CAP to 800_000.0, Formula.Fact.PB to 10.0, Formula.Fact.DEBT_EQUITY to 0.1),
        emptyMap(),
        data = StockData(
            page,
            if (delivery) dates.takeLast(22).map { DeliveryDay(it, 1.0, 40.0, 1.0, 1.0) } else emptyList(),
            if (delivery) dates.takeLast(22).toSet() else emptySet(),
            nifty,
        ),
    )

    private fun input(facts: Map<Formula.Fact, Double> = facts(), own: List<Candle> = bars, breaks: Set<Int> = emptySet(), now: Long = later) =
        ScanInput(own, facts, breaks, now)

    private fun query(text: String): Formula.Query = when (val read = Formula.parse(text)) {
        is Formula.Parsed.Ok -> read.query
        is Formula.Parsed.Error -> throw AssertionError("$text: ${read.message}")
    }

    private fun value(text: String, input: ScanInput = input()): Double? =
        Formula.value(query("$text > 0").conditions.single().left, input, input.size - 1)

    private fun error(text: String): String = (Formula.parse(text) as? Formula.Parsed.Error)?.message ?: throw AssertionError("parsed: $text")

    @Test
    fun `company words parse, print and read the saved pages`() {
        assertEquals(9.41, value("growth(sales, 10)")!!, 0.005)
        assertEquals(53.1, value("avg(roce, 10)")!!, 1e-9)
        assertEquals(51.5, value("median(roce, 10)")!!, 1e-9)
        assertEquals(7_688.0, value("ago(debt, 3)")!!, 0.0)
        assertEquals(13_784.0, value("ago(quarterly(profit), 2)")!!, 0.0)
        assertEquals(267_021.0, value("sales")!!, 0.0)
        assertEquals(9.01, value("quarterly(fii)")!!, 0.0)
        assertEquals(43.0, value("avg(roe, 10)")!!, 0.0)
        assertEquals(2 * 267_021.0, value("2 * sales")!!, 0.0)
        assertEquals(267_021.0 - 7_688.0, value("sales - ago(debt, 3)")!!, 0.0)
        val bank = input(facts(sbin))
        assertNull(value("growth(profit, 9)", bank))
        assertNull(value("avg(roce, 3)", bank))
        for (text in listOf(
            "growth(sales, 10) > 10", "avg(roce, 7) > 20", "median(opm, 5) > 1", "ago(quarterly(fii), 1) < 5",
            "growth(quarterly(profit), 4) > 0", "debt < ago(debt, 3)", "2 * sales > profit sort by growth(eps, 3) top 5",
            "quarterly(profit) > 0", "delivery(5) > 1 and volatility(240) < 30 and beta(240) < 1 and cagr(3) > 0",
            "avg(turnover, 21) > 1",
        )) assertEquals(text, Formula.format(query(text)))
        // Words that were already facts stay facts.
        assertEquals(setOf(Formula.Fact.ROCE, Formula.Fact.PROMOTER), query("roce > 1 and promoter > 1").facts)
        for (entry in Formula.COMPANY_HELP.flatMap { it.second }) query(entry.example)
    }

    @Test
    fun `unknown never matches`() {
        for (text in listOf("growth(profit, 9) > 0", "not growth(profit, 9) > 0", "growth(profit, 9) + 1 > 0")) {
            assertFalse(text, Formula.holds(query(text), input(facts(sbin)), bars.lastIndex))
        }
        assertNull(value("sales", ScanInput(bars)))
    }

    @Test
    fun `screens from the design give a result on TCS`() {
        val screens = listOf(
            "growth(sales, 1) > 10 and growth(sales, 10) > 10 and roe > 15 and avg(roce, 10) > 15 and mcap > 1000",
            "mcap / avg(profit, 10) < 15 and avg(payout, 3) > 20 and debtequity < 0.2 and avg(roce, 7) > 20",
            "quarterly(profit) > ago(quarterly(profit), 1) and ago(quarterly(profit), 1) > ago(quarterly(profit), 2) and " +
                "ago(quarterly(profit), 2) > ago(quarterly(profit), 3)",
            "quarterly(fii) - ago(quarterly(fii), 1) > 1 and ago(quarterly(fii), 1) < 5",
            "sma(50) crosses above sma(200)",
            "roce > 25 and (pbt + interest) / (mcap + debt) * 100 > 15 and pb > 0",
            "growth(sales, 10) > 10 and avg(roce, 10) > 10 and growth(eps, 10) >= growth(profit, 10) - 1 and mcap > 100",
            "debt < ago(debt, 3) and fixedassets > 1.2 * ago(fixedassets, 1)",
        )
        for (text in screens) assertNotNull(text, Formula.judge(query(text), input(), bars.lastIndex))
    }

    @Test
    fun `refusals say why`() {
        assertTrue(error("growth(roce, 3) > 1").contains("percentage"))
        assertTrue(error("growth(close, 3) > 1").contains("ret(n)"))
        assertTrue(error("median(close, 3) > 1").contains("company figure"))
        assertTrue(error("growth(pe, 3) > 1").contains("today's pe"))
        assertTrue(error("avg(roe, 4) > 1").contains("3, 5 and 10"))
        assertTrue(error("fii > 1").contains("quarter"))
        assertTrue(error("quarterly(roce) > 1").contains("quarterly results"))
        assertTrue(error("quarterly(rsi(14)) > 1").contains("company figure"))
        assertTrue(error("growth(sales) > 1").contains("number of years"))
        assertTrue(error("avg(ago(debt, 1), 3) > 1").contains("another function"))
        assertTrue(error("ago(ago(debt, 1), 1) > 1").contains("another function"))
        assertTrue(error("weekly(sales) > 1").contains("price value"))
        assertTrue(error("ago(delivery(5), 1) > 1").contains("today only"))
        assertTrue(error("avg(beta(240), 3) > 1").contains("today only"))
        assertTrue(error("weekly(volatility(20)) > 1").contains("days only"))
        assertTrue(error("streak(sales > 1) > 1").contains("today only"))
        assertTrue(error("within(3, delivery(5) > 1)").contains("today only", ignoreCase = true))
        assertTrue(error("close crosses above sales").contains("today only"))
        assertTrue(error("delivery(21) > 1").contains("1–20"))
        assertTrue(error("cagr(2) > 1").contains("1, 3, 5 and 10"))
    }

    @Test
    fun `alerts and the tester refuse what has no past`() {
        for ((text, why) in listOf("sales > 1" to "Company", "cagr(3) > 1" to "Company", "delivery(5) > 1" to "Delivery", "beta(240) < 1" to "Beta")) {
            val alert = IndicatorAlerts.problem(query(text), Timeframe.DAY)!!
            assertTrue(alert, alert.startsWith(why))
            assertNotNull(text, FormulaStrategy.problem(query(text)))
        }
        assertNull(IndicatorAlerts.problem(query("volatility(20) < 30 and avg(turnover, 5) > 1"), Timeframe.DAY))
        assertNull(FormulaStrategy.problem(query("volatility(20) < 30")))
    }

    @Test
    fun `old accounts are unknown and the period is shown`() {
        val late = input(now = MarketClock.closeMillis(LocalDate.of(2027, 10, 5)))
        assertNull(value("sales", late))
        assertNull(value("quarterly(profit)", late))
        val reading = Formula.explain(query("sales > 1"), late, bars.lastIndex).single()
        assertTrue(reading.values, reading.values.contains("accounts end Mar 2026"))
        assertNotNull(value("sales", input(now = MarketClock.closeMillis(LocalDate.of(2027, 9, 1)))))
    }

    @Test
    fun `price measures`() {
        assertEquals(40.0, value("delivery(5)")!!, 1e-9)
        assertNull(value("delivery(5)", input(facts(delivery = false))))
        assertEquals(1.0, value("beta(240)")!!, 1e-9)
        assertEquals(tcs.priceCagr["5 Years"]!!, value("cagr(5)")!!, 0.0)
        assertEquals(PriceMeasures.turnover(bars.last())!!, value("turnover")!!, 1e-9)
    }

    @Test
    fun `an unfinished bar is left out of volatility and beta`() {
        val wild = bars + close(LocalDate.of(2026, 12, 28), 500.0)
        val during = MarketClock.closeMillis(LocalDate.of(2026, 12, 28)) - 3_600_000
        for (text in listOf("volatility(20)", "beta(240)")) {
            assertEquals(text, value(text)!!, value(text, input(own = wild, now = during))!!, 1e-9)
        }
        assertTrue(value("volatility(20)", input(own = wild, now = during + 7_200_000))!! > value("volatility(20)")!! * 2)
    }

    @Test
    fun `a bonus in the window leaves them unknown and a doubtful one is marked`() {
        val broken = input(breaks = setOf(bars.lastIndex - 5))
        assertNull(value("volatility(20)", broken))
        assertNull(value("beta(240)", broken))
        val rule = ScanRule("q", "Q", emptyList(), formula = query("volatility(20) > 0"))
        val doubtful = EventGaps.of("X", bars.toMutableList().also { list -> for (i in list.size - 5 until list.size) list[i] = close(dates[i], 50.0) }) { _, _, _ -> null }
        assertTrue(doubtful.doubtful.isNotEmpty())
        val hit = ScanEngine.run("X", bars, listOf(rule), gaps = doubtful).single()
        assertTrue(hit.bonusUnchecked)
    }

    @Test
    fun `results say delivery is still loading`() {
        val rule = ScanRule("q", "Q", emptyList(), formula = query("delivery(5) > 1"))
        val results = ScanResults.of(setOf("X"), mapOf("X" to bars), emptyMap(), listOf(rule), mapOf("X" to facts(delivery = false)), later)
        assertEquals(0, results.judged(listOf(rule)))
        assertTrue(results.emptyNote(rule), results.emptyNote(rule).endsWith("Delivery figures are still loading."))
        assertTrue(rule.onlyToday && rule.noStreak && !rule.needsAccounts)
        val accounts = ScanRule("a", "A", emptyList(), formula = query("sales > 1 and cagr(3) > 0"))
        assertTrue(accounts.needsAccounts && accounts.accountsOnly)
    }

    @Test
    fun `one missing delivery file leaves stocks unchecked, not unmatched`() {
        val rule = ScanRule("q", "Q", emptyList(), formula = query("delivery(5) > 50"))
        val published = dates.takeLast(22).toSet() - dates[dates.lastIndex - 2]
        val facts = DatedFacts(emptyMap(), emptyMap(), data = StockData(delivery = published.map { DeliveryDay(it, 1.0, 40.0, 1.0, 1.0) }, published = published))
        val results = ScanResults.of(setOf("X"), mapOf("X" to bars), emptyMap(), listOf(rule), mapOf("X" to facts), later)
        assertEquals(0, results.judged(listOf(rule)))
        assertTrue(results.emptyNote(rule), results.emptyNote(rule).startsWith("No match among the 0 of 1 stocks checked."))
        // A gap further back than the rule looks does not matter to it.
        val short = ScanRule("s", "S", emptyList(), formula = query("delivery(2) > 50"))
        assertEquals(1, results.judged(listOf(short)))
    }

    @Test
    fun `a digest claims no age for a rule that has none`() {
        val rule = ScanRule("g", "Growers", emptyList(), formula = query("growth(sales, 10) > 5"))
        val hit = ScanEngine.run("TCS", bars, listOf(rule), facts = facts()).single()
        assertEquals(listOf("TCS · Growers"), ScanDigest.lines(listOf(hit)))
        assertEquals(listOf("TCS · Growers"), ScanDigest.lines(listOf(hit.copy(streak = 1))))
    }

    @Test
    fun `why shows the year the figure is of`() {
        fun period(text: String) = Formula.explain(query("$text > 0"), input(), bars.lastIndex).single().values
        assertTrue(period("ago(roce, 3)"), period("ago(roce, 3)").contains("accounts for Mar 2023"))
        assertTrue(period("ago(quarterly(profit), 2)"), period("ago(quarterly(profit), 2)").contains("accounts for Mar 2026"))
        assertTrue(period("sales"), period("sales").contains("accounts to Mar 2026"))
    }

    /** Counted, not timed: a slow machine reads no more bars than a fast one. */
    @Test
    fun `volatility is worked out only for the bars a scan looks at`() {
        val rule = ScanRule("v", "V", emptyList(), formula = query("volatility(160) > 0"))
        val years = generateSequence(LocalDate.of(2026, 12, 24)) { it.minusDays(1) }
            .filter(MarketClock::isTradingDay).take(750).toList().reversed().mapIndexed { i, d -> close(d, 100.0 + i % 7) }
        var reads = 0
        val counted = object : AbstractList<Candle>() {
            override val size get() = years.size
            override fun get(index: Int) = years[index].also { reads++ }
        }
        assertEquals(1, ScanEngine.run("S", counted, listOf(rule)).size)
        // The newest bar and a streak of 99, each looking back 161 bars, and a few passes over the list; all 750 would be over 90,000.
        assertTrue("$reads reads", reads < 100 * 161 + 5 * years.size)
    }

    @Test
    fun `scans of company and delivery values alone never ring`() {
        fun rings(text: String) = !ScanRule("r", "R", emptyList(), formula = query(text)).neverRings
        for (text in listOf("growth(sales, 10) > 5", "roe > 15 and delivery(5) > 50 sort by rs", "cagr(3) > 0 and beta(240) < 1")) assertFalse(text, rings(text))
        for (text in listOf("delivery(5) > 50 and close > sma(200)", "rs > 75", "volatility(20) < 30", "streak(change > 0) > 2")) assertTrue(text, rings(text))
    }

    @Test
    fun `an incomplete file is named once loading has ended`() {
        val rule = ScanRule("q", "Q", emptyList(), formula = query("delivery(5) > 50"))
        fun over(loading: Boolean, closed: Set<LocalDate> = emptySet()): ScanResults {
            val published = dates.takeLast(22).toSet() - dates[dates.lastIndex - 2]
            val data = StockData(delivery = published.map { DeliveryDay(it, 1.0, 60.0, 1.0, 1.0) }, published = published, closed = closed, loading = loading)
            return ScanResults.of(setOf("X"), mapOf("X" to bars), emptyMap(), listOf(rule), mapOf("X" to DatedFacts(emptyMap(), emptyMap(), data = data)), later)
        }
        assertEquals("Delivery figures are still loading.", over(true).missingNote(listOf(rule)))
        assertEquals("NSE's delivery files are incomplete or could not be read.", over(false).missingNote(listOf(rule)))
        // A day found to be a holiday is not a gap.
        assertEquals(1, over(false, setOf(dates[dates.lastIndex - 2])).judged(listOf(rule)))
    }

    private fun old(newest: LocalDate, prices: LocalDate): Pair<ScanRule, ScanResults> {
        val own = bars.filter { day(it) <= prices }
        val published = dates.filter { it <= newest }.takeLast(22).toSet()
        val data = StockData(delivery = published.map { DeliveryDay(it, 1.0, 40.0, 1.0, 1.0) }, published = published, loading = false)
        val rule = ScanRule("q", "Q", emptyList(), formula = query("delivery(5) > 50"))
        val now = MarketClock.closeMillis(prices) + 3_600_000
        return rule to ScanResults.of(setOf("X"), mapOf("X" to own), emptyMap(), listOf(rule), mapOf("X" to DatedFacts(emptyMap(), emptyMap(), data = data)), now)
    }

    @Test
    fun `delivery files more than a session behind the prices are not today's figure`() {
        val (rule, results) = old(LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 19))
        assertEquals("No match among the 0 of 1 stocks checked. NSE's newest delivery file on the phone is of 9 Jan, too old for these prices.", results.emptyNote(rule))
        val (_, one) = old(LocalDate.of(2026, 1, 16), LocalDate.of(2026, 1, 19))
        assertEquals("Nothing matches on 19 Jan.", one.emptyNote(rule))
        val published = dates.takeLast(22).toSet()
        val read = DatedFacts(emptyMap(), emptyMap(), data = StockData(delivery = published.map { DeliveryDay(it, 1.0, 40.0, 1.0, 1.0) }, published = published, loading = false))
        val stale = input(read, own = bars + close(LocalDate.of(2026, 12, 28), 100.0) + close(LocalDate.of(2026, 12, 29), 100.0), now = MarketClock.closeMillis(LocalDate.of(2026, 12, 30)))
        assertNull(value("delivery(5)", stale))
        assertTrue(stale.asOf(query("delivery(5) > 1").conditions.single().left)!!.contains("24 Dec"))
        // The second day's bar is still forming, so only one finished session is without a file.
        val forming = input(read, own = stale.candles, now = MarketClock.closeMillis(LocalDate.of(2026, 12, 29)) - 3_600_000)
        assertEquals(40.0, value("delivery(5)", forming)!!, 1e-9)
    }

    @Test
    fun `one note at a time says how much was checked`() {
        val names = (0..9).map { "S$it" }
        val nine = names.dropLast(1)
        fun notes(text: String, withBars: List<String>, withPage: List<String>, delivery: Boolean, index: Boolean): String {
            val rule = ScanRule("q", "Q", emptyList(), formula = query(text))
            val published = if (delivery) dates.takeLast(22).toSet() else dates.takeLast(22).toSet() - dates[dates.lastIndex - 2]
            val known = names.associateWith { s ->
                val today = if (s in withPage) mapOf(Formula.Fact.MARKET_CAP to 1.0, Formula.Fact.ROE to 20.0) else emptyMap()
                DatedFacts(today, emptyMap(), data = StockData(tcs.takeIf { s in withPage }, published.map { DeliveryDay(it, 1.0, 60.0, 1.0, 1.0) }, published, if (index) nifty else emptyMap(), loading = false))
            }
            val results = ScanResults.of(names.toSet(), withBars.associateWith { bars }, emptyMap(), listOf(rule), known, later)
            val shown = listOfNotNull(results.checkedNote(rule), results.emptyNote(rule).takeIf { results.hits["q"].isNullOrEmpty() })
            assertTrue("$text: $shown", Regex("[Cc]hecked \\d+ of|the \\d+ of").findAll(shown.joinToString(" ")).count() <= 1)
            return shown.single()
        }
        for ((all, none) in listOf(
            "close > 0" to "close < 0", "roe > 15" to "roe > 30", "beta(240) > 0" to "beta(240) < 0",
            "delivery(5) > 50" to "delivery(5) > 70", "roe > 15 and delivery(5) > 50" to "roe > 15 and delivery(5) > 70",
        )) {
            val company = "roe" in all
            val some = notes(all, if (company) names else nine, if (company) nine else names, delivery = true, index = true)
            assertTrue(some, some.startsWith("Checked 9 of 10 ${if (company) "companies" else "stocks"}"))
            val empty = notes(none, if (company) names else nine, if (company) nine else names, delivery = true, index = true)
            assertTrue(empty, empty.startsWith("No match among the 9 of 10 stocks checked."))
        }
        // Accounts for seven and history for another seven leave four with both.
        val both = notes("roe > 15 and close > 0", names.take(7), names.drop(3), delivery = true, index = true)
        assertTrue(both, both.startsWith("Checked 4 of 10 companies"))
        assertEquals(
            "NSE's delivery files are incomplete or could not be read.",
            notes("close > 0 or delivery(5) > 50", names, names, delivery = false, index = true),
        )
        val file = "No match among the 0 of 10 stocks checked. NSE's delivery files are incomplete or could not be read."
        assertEquals(file, notes("delivery(5) > 50", names, names, delivery = false, index = true))
        assertEquals(file, notes("roe > 15 and delivery(5) > 50", names, nine, delivery = false, index = true))
        assertEquals("No match among the 0 of 10 stocks checked. The Nifty's prices could not be read, so no beta is known.", notes("beta(240) > 0", names, names, delivery = true, index = false))
    }
}
