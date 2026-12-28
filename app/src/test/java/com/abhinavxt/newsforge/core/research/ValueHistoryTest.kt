package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.portfolio.Dividends
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.quote.Candle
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
}
