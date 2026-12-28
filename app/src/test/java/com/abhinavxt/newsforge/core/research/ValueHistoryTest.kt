package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.quote.BarSource
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CorporateActions
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ValueHistoryTest {

    private fun page(symbol: String): Fundamentals {
        val html = javaClass.classLoader!!.getResource("research/screener-${symbol.lowercase()}.html")!!.readText()
        return ScreenerParser.parse(symbol, html, 0L)!!
    }

    private val tcs = page("TCS")
    private val sbin = page("SBIN")
    private val today = LocalDate.of(2026, 12, 28)
    private val from = today.minusYears(5)
    private val none = ShareEvents(emptyList(), emptyList())

    private fun bar(date: String, close: Double, open: Double = close) =
        Candle(LocalDate.parse(date).atTime(9, 15).atZone(MarketClock.ZONE).toInstant().toEpochMilli(), open, close, close, close, 1_000.0)

    private fun ratios(f: Fundamentals, bars: List<Candle>, events: ShareEvents? = none) = ValueHistory.ratios(f, bars, events, from, today)

    @Test
    fun `face value is read from both pages`() {
        assertEquals(1.0, tcs.faceValue!!, 0.0)
        assertEquals(1.0, sbin.faceValue!!, 0.0)
    }

    @Test
    fun `tcs price to book and market cap to sales match a hand sum`() {
        val r = ratios(tcs, listOf(bar("2026-03-30", 2_400.0), bar("2026-06-30", 2_400.0)))
        // Shares: equity capital 362 crore over face value 1 = 362 crore.
        // At March 2026 the Mar 2026 accounts are not out, so Mar 2025's are used:
        // book = 362 + 94,394 = 94,756. 2,400 x 362 = 868,800. 868,800 / 94,756 = 9.1688.
        // Sales 255,324: 868,800 / 255,324 = 3.4027.
        val march = r.priceToBook.points.first()
        assertEquals("Mar 2025", march.accounts)
        assertEquals(9.1688, march.value!!, 0.0001)
        assertEquals(3.4027, r.capToSales.points.first().value!!, 0.0001)
        // By June they are: book = 362 + 106,878 = 107,240, and 868,800 / 107,240 = 8.1015.
        val june = r.priceToBook.points.last()
        assertEquals("Mar 2026", june.accounts)
        assertEquals(8.1015, june.value!!, 0.0001)
    }

    @Test
    fun `a year's accounts count from sixty days after it ends`() {
        val points = ratios(tcs, listOf(bar("2026-05-29", 2_400.0), bar("2026-06-01", 2_400.0))).priceToBook.points
        assertEquals(listOf("Mar 2025", "Mar 2026"), points.map { it.accounts })
    }

    @Test
    fun `a lender has price to book and no market cap to sales`() {
        val r = ratios(sbin, listOf(bar("2026-06-30", 1_000.0)))
        // 1,000 x 923 / (923 + 595,208) = 1.5483.
        assertEquals(1.5483, r.priceToBook.points.single().value!!, 0.0001)
        assertTrue(r.capToSales.points.isEmpty())
        assertNotNull(r.capToSales.notKnown)
    }

    @Test
    fun `shares that do not meet market cap over price give nothing`() {
        val r = ratios(tcs.copy(marketCapCrore = tcs.marketCapCrore!! * 1.05), listOf(bar("2026-06-30", 2_400.0)))
        assertTrue(r.priceToBook.points.isEmpty())
        assertNotNull(r.priceToBook.notKnown)
        assertNotNull(r.capToSales.notKnown)
    }

    @Test
    fun `missing face value, bonuses or prices are not known`() {
        val bars = listOf(bar("2026-06-30", 2_400.0))
        assertNotNull(ratios(tcs.copy(faceValue = null), bars).priceToBook.notKnown)
        assertNotNull(ratios(tcs, bars, null).priceToBook.notKnown)
        assertNotNull(ratios(tcs, emptyList()).priceToBook.notKnown)
    }

    // A 1:4 bonus: the equity capital after it is a quarter more.
    private val bonus = ShareEvents(emptyList(), emptyList(), bonuses = listOf(LocalDate.of(2026, 8, 3) to 1.25))
    private val issued = tcs.copy(marketCapCrore = tcs.marketCapCrore!! * 1.25)

    @Test
    fun `a bonus since the year end raises the shares and a small one is taken out of the prices`() {
        val raw = listOf(bar("2026-06-30", 2_500.0), bar("2026-07-31", 2_500.0), bar("2026-08-03", 2_000.0))
        val adjusted = listOf(bar("2026-06-30", 2_000.0), bar("2026-07-31", 2_000.0), bar("2026-08-03", 2_000.0))
        for (bars in listOf(raw, adjusted)) {
            val points = ratios(issued, bars, bonus).priceToBook.points
            // 2,000 x (362 x 1.25) / 107,240 = 8.4390, the same however the history arrived.
            assertEquals(3, points.size)
            points.forEach { assertEquals(8.4390, it.value!!, 0.0001) }
        }
    }

    private fun bonusOn(date: String, factor: Double) = ShareEvents(emptyList(), emptyList(), bonuses = listOf(LocalDate.parse(date) to factor))
    private fun issued(factor: Double) = tcs.copy(marketCapCrore = tcs.marketCapCrore!! * factor)
    private fun assertBook(expected: Double, count: Int, r: ValueRatios) {
        assertEquals(count, r.priceToBook.points.size)
        r.priceToBook.points.forEach { assertEquals(expected, it.value!!, 0.005) }
    }

    @Test
    fun `a bonus still to come changes nothing`() {
        val bars = listOf(bar("2026-10-30", 2_000.0), bar("2026-11-30", 2_000.0), bar("2026-12-24", 2_000.0))
        // 2,000 x 362 / 107,240 = 6.75.
        assertBook(6.75, 3, ratios(tcs, bars, bonusOn("2026-12-31", 2.0)))
    }

    @Test
    fun `history that ends before a past bonus is adjusted for it`() {
        // 1,000 x 724 / 107,240 = 6.75.
        assertBook(6.75, 2, ratios(issued(2.0), listOf(bar("2026-09-30", 2_000.0), bar("2026-10-30", 2_000.0)), bonusOn("2026-12-01", 2.0)))
    }

    /** Month ends in June and July, then the ex-date of 3 August opening at [open]. */
    private fun around(factor: Double, before: Double, open: Double) = ratios(
        issued(factor),
        listOf(bar("2026-06-30", before), bar("2026-07-31", before), bar("2026-08-03", 2_000.0, open)),
        bonusOn("2026-08-03", factor),
    )

    @Test
    fun `a clear gap at a small bonus is decided either way`() {
        // 2,000 x 362 x factor / 107,240: 7.43 at 1:10 and 8.44 at 1:4.
        for ((factor, value) in listOf(1.1 to 7.43, 1.25 to 8.44)) {
            // Already adjusted, then not: the ex-day itself moving a little.
            assertBook(value, 3, around(factor, 2_000.0, 1_990.0))
            assertBook(value, 3, around(factor, 2_000.0 * factor, 2_010.0))
        }
    }

    /** Two month ends and an ex-date opening [fall] below the adjusted price, as the long history hands them over. */
    private fun rescaled(factor: Double, fall: Double): ValueRatios {
        val before = Math.round(2_500.0 * factor * 100) / 100.0
        val raw = listOf(bar("2026-06-30", before), bar("2026-07-31", before), bar("2026-08-03", 2_500.0, 2_500.0 * (1 - fall)))
            // Volumes as traded are not round numbers.
            .mapIndexed { i, b -> b.copy(volume = 1_001.0 + 6 * i) }
        val events = listOf(PriceEvent("X", LocalDate.of(2026, 8, 3), PriceAction.BONUS, 1 / factor))
        val bars = CorporateActions.adjust(raw, listed = { _, _ -> events })
        return ratios(issued(factor), bars, bonusOn("2026-08-03", factor))
    }

    @Test
    fun `a small bonus the long history already divided out is not divided out again`() {
        // 2,500 x 362 x factor / 107,240. Each ex-day fall leaves a gap near the bonus's own size.
        assertBook(11.25, 3, rescaled(4.0 / 3, 0.20))
        assertBook(10.55, 3, rescaled(1.25, 0.15))
        assertBook(10.13, 3, rescaled(1.2, 0.18))
    }

    /** A 1:4 bonus left in by the long history, then a split of [split] that it divides out. */
    private fun bonusThenSplit(split: Double): ValueRatios {
        val after = 250.0
        // A paisa over, so that what the split leaves is not on a paisa.
        val before = after * split * 1.25 + 0.01
        val between = after * split
        val raw = listOf(
            bar("2026-06-30", before), bar("2026-07-31", before), bar("2026-08-03", between),
            bar("2026-08-31", between), bar("2026-09-01", after),
        ).mapIndexed { i, b -> b.copy(volume = 1_001.0 + 6 * i) }
        val bars = CorporateActions.adjust(raw, listed = { from, to ->
            listOf(PriceEvent("X", LocalDate.of(2026, 9, 1), PriceAction.SPLIT, 1 / split)).filter { it.exDate in from..to }
        })
        val bonusDay = LocalDate.of(2026, 8, 3) to 1.25
        val events = ShareEvents(emptyList(), listOf(bonusDay, LocalDate.of(2026, 9, 1) to split), bonuses = listOf(bonusDay))
        return ratios(issued, bars, events)
    }

    @Test
    fun `a small bonus left in is still seen behind a later split divided out`() {
        // 250 x 362 x 1.25 / 107,240 = 1.055 on all four month ends.
        assertBook(1.055, 4, bonusThenSplit(10.0))
        assertBook(1.055, 4, bonusThenSplit(5.0))
    }

    @Test
    fun `an older small bonus is still recognised behind a newer one divided out`() {
        // Both gaps were divided out, so the oldest volumes carry both factors.
        val raw = listOf(bar("2026-06-30", 4_444.45), bar("2026-07-01", 3_333.35, 2_666.7), bar("2026-07-31", 3_333.35), bar("2026-08-03", 2_500.0, 2_000.0))
            .mapIndexed { i, b -> b.copy(volume = 1_001.0 + 6 * i) }
        val dates = listOf(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 8, 3))
        val bars = CorporateActions.adjust(raw, listed = { from, to ->
            dates.filter { it in from..to }.map { PriceEvent("X", it, PriceAction.BONUS, 0.75) }
        })
        val events = ShareEvents(emptyList(), emptyList(), bonuses = dates.map { it to 4.0 / 3 })
        val points = ratios(issued(16.0 / 9), bars, events).priceToBook.points
        // June: 2,500 x 362 x 16/9 / 107,240 = 15.00.
        assertEquals(15.0, points.first().value!!, 0.005)
    }

    @Test
    fun `an undecided gap leaves out the months before it and says so`() {
        val cases = listOf(
            around(1.1, 2_000.0, 1_880.0), // adjusted, fell 6%
            around(1.1, 2_200.0, 2_100.0), // unadjusted, rose 5%
            around(1.25, 2_000.0, 1_780.0),
        )
        for (r in cases) {
            assertEquals(listOf(LocalDate.of(2026, 8, 3)), r.priceToBook.points.map { it.day })
            assertTrue(r.note!!.startsWith("Months before 3 Aug 2026 are left out: "))
        }
    }

    @Test
    fun `a bonus allotted after the year end it went ex in is still counted`() {
        val bars = listOf(bar("2026-06-30", 2_000.0))
        // Capital is as the year before, so the new shares are not in it: 2,000 x 452.5 / 107,240 = 8.44.
        assertBook(8.44, 1, ratios(issued(1.25), bars, bonusOn("2026-03-30", 1.25)))
        // Capital already up by a quarter: not counted again. Book = 452.5 + 106,878.
        val capital = tcs.statements.getValue("Equity Capital")
        val allotted = issued(1.25).copy(statements = tcs.statements + ("Equity Capital" to (capital + ("Mar 2026" to 452.5))))
        assertBook(8.43, 1, ratios(allotted, bars, bonusOn("2026-03-30", 1.25)))
    }

    @Test
    fun `months before a gap in prices around a bonus are left out`() {
        val r = ratios(issued, listOf(bar("2026-06-30", 2_500.0), bar("2026-08-31", 2_000.0)), bonus)
        assertEquals(listOf(LocalDate.of(2026, 8, 31)), r.priceToBook.points.map { it.day })
        assertNotNull(r.note)
    }

    @Test
    fun `months before a restated demerger are left out`() {
        val events = ShareEvents(emptyList(), emptyList(), demergers = listOf(LocalDate.of(2026, 7, 1)))
        val r = ratios(tcs, listOf(bar("2026-06-30", 2_400.0), bar("2026-07-01", 2_410.0, open = 2_400.0)), events)
        assertEquals(listOf(LocalDate.of(2026, 7, 1)), r.priceToBook.points.map { it.day })
        assertNotNull(r.note)
    }

    @Test
    fun `accounts older than the list of bonuses are not used`() {
        val points = ratios(tcs, listOf(bar("2021-12-31", 3_700.0), bar("2022-06-30", 3_300.0))).priceToBook.points
        assertEquals(listOf("Mar 2022"), points.map { it.accounts })
    }

    @Test
    fun `corporate actions tell bonuses and demergers from splits`() {
        fun row(subject: String, date: String) = mapOf<String, String?>("symbol" to "X", "subject" to subject, "exDate" to date)
        val events = Dividends.parse(
            listOf(row("Bonus 1:4", "05-Jan-2026"), row("Face Value Split From Rs 10/- To Rs 2/-", "06-Feb-2026"), row("Demerger", "09-Mar-2026")),
        )
        assertEquals(listOf(LocalDate.of(2026, 1, 5) to 1.25), events.bonuses)
        assertEquals(listOf(LocalDate.of(2026, 3, 9)), events.demergers)
        assertEquals(2, events.factors.size)
    }

    @Test
    fun `sales and margin by year and quarter`() {
        val years = ValueHistory.sales(tcs, quarterly = false)
        assertEquals("Mar 2015", years.first().period)
        assertEquals("Mar 2026", years.last().period)
        assertEquals(267_021.0, years.last().sales!!, 0.0)
        assertEquals(27.0, years.last().marginPercent!!, 0.0)
        val quarters = ValueHistory.sales(tcs, quarterly = true)
        assertEquals(13, quarters.size)
        assertEquals(73_188.0, quarters.last().sales!!, 0.0)
        // A lender's margin is net: profit over revenue.
        val bank = ValueHistory.sales(sbin, quarterly = false).last()
        assertEquals(86_666.0 / bank.sales!! * 100, bank.marginPercent!!, 0.0001)
    }

    @Test
    fun `a missing figure is not zero`() {
        val f = tcs.copy(statements = tcs.statements - "Sales" - "Reserves")
        assertNull(ValueHistory.sales(f, quarterly = false).last().sales)
        assertTrue(ratios(f, listOf(bar("2026-06-30", 2_400.0))).priceToBook.points.isEmpty())
    }

    @Test
    fun `delivery average`() {
        val days = listOf(40.0, 50.0, 66.0).mapIndexed { i, percent ->
            DeliveryDay(today.minusDays(3L - i), 100.0, percent, 10.0, 10.0)
        }
        assertEquals(52.0, ValueHistory.averageDelivery(days)!!, 0.0001)
        assertNull(ValueHistory.averageDelivery(emptyList()))
    }
    @Test
    fun `the source of the prices decides here as on the chart`() {
        // A rally on the ex-date of a 1:10 bonus: the gap alone reads the close before as adjusted.
        val ex = LocalDate.parse("2025-09-30")
        val events = ShareEvents(emptyList(), listOf(ex to 1.1), bonuses = listOf(ex to 1.1))
        val month = listOf(bar("2025-08-29", 2_400.0), bar("2025-09-30", 2_400.0, open = 2_500.0))
        fun first(source: BarSource) = ValueHistory.ratios(tcs, month, events, from, today, source).priceToBook.points.first().value!!
        assertEquals(first(BarSource.ZERODHA) / 1.1, first(BarSource.NSE), 1e-9)
        assertEquals(first(BarSource.ZERODHA), first(BarSource.UNKNOWN), 1e-9)
    }
}
