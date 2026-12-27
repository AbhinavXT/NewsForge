package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.YearMonth

class ForecastTest {

    private val years = listOf("Mar 2021", "Mar 2022", "Mar 2023", "Mar 2024", "Mar 2025", "Mar 2026", "TTM")

    private fun line(vararg v: Double?) = years.zip(v.toList()).mapNotNull { (y, x) -> x?.let { y to it } }.toMap()

    /** Last 12 months: sales 5,000, net profit 1,000, EPS 50. Price 800, P/E 16. */
    private fun company(
        statements: Map<String, Map<String, Double>> = mapOf(
            "Sales" to line(2000.0, 2500.0, 3000.0, 3500.0, 4000.0, 4000.0, 5000.0),
            "Net Profit" to line(300.0, 250.0, 600.0, 700.0, 1000.0, 800.0, 1000.0),
            "EPS in Rs" to line(15.0, 12.5, 30.0, 35.0, 50.0, 40.0, 50.0),
        ),
        price: Double? = 800.0,
        pe: Double? = 16.0,
    ) = ScreenerParser.parse("X", page("tcs"), 1)!!.copy(symbol = "X", price = price, pe = pe, statements = statements, quarters = emptyList())

    private fun page(name: String) = javaClass.getResource("/research/screener-$name.html")!!.readText()

    private val pe = PeRange(16.0, 10.0, 20.0, 30.0, 6, listOf(YearMonth.of(2021, 3) to 20.0))

    private fun draft(growth: String? = null, margin: String? = null, p: String? = null, years: Int? = null) =
        ForecastDraft("X", growth, margin, p, years)

    /**
     * By hand: growth 10%, margin 20%, P/E 20, 5 years.
     * Sales then = 5,000 x 1.1^5 = 5,000 x 1.61051 = 8,052.55. Profit = 20% = 1,610.51.
     * EPS = 50 x 1,610.51 / 1,000 = 80.5255. Price = 80.5255 x 20 = 1,610.51, so ₹1,611.
     * Return = (1,610.51 / 800)^(1/5) - 1 = 2.0131375^0.2 - 1 = 15.0% a year.
     * P/E 16 gives ₹1,288; P/E 24 gives ₹1,933.
     */
    @Test fun `the sum, to the rupee`() {
        val r = Forecasts.of(company(), pe, draft("10", "20", "20")).result!!
        assertEquals(80.5255, r.eps, 1e-9)
        assertEquals(1610.51, r.price, 1e-6)
        assertEquals(0.150, r.yearly, 0.0005)
        assertEquals(1288.408, r.lowPrice, 1e-6)
        assertEquals(1932.612, r.highPrice, 1e-6)
    }

    @Test fun `defaults come from the past, by date, and say so`() {
        val f = Forecasts.of(company(), pe, draft())
        // Sales 2,000 in Mar 2021 to 4,000 in Mar 2026: 2^(1/5) - 1 = 14.9%. TTM is not a year.
        assertEquals("14.9", f.growth.text)
        assertEquals("last 5 years, to Mar 2026", f.growth.past)
        // Margins of the five full years to Mar 2026: 10, 20, 20, 25, 20; the middle is 20.
        assertEquals("20.0", f.margin!!.text)
        assertEquals("middle of 5 years, to Mar 2026", f.margin!!.past)
        assertEquals("20.0", f.pe.text)
        assertFalse(f.growth.yours || f.margin!!.yours || f.pe.yours)
        assertEquals("last 12 months", f.period)
        assertEquals(5, f.years)
    }

    @Test fun `changed fields are yours, the others stay from the past`() {
        val f = Forecasts.of(company(), pe, draft(growth = "0"))
        assertTrue(f.growth.yours)
        assertFalse(f.margin!!.yours)
        // Growth 0: 5,000 x 20% = the 1,000 earned now, so EPS stays 50 and the price is 50 x 20.
        assertEquals(50.0, f.result!!.eps, 1e-9)
        assertEquals(1000.0, f.result!!.price, 1e-9)
        assertEquals(1.25, Math.pow(1 + f.result!!.yearly, 5.0), 1e-9)
    }

    @Test fun `a lender takes profit growth and no margin`() {
        val bank = company(
            mapOf(
                "Revenue" to line(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0),
                "Financing Profit" to line(-1.0, -1.0, -1.0, -1.0, -1.0, -1.0, -1.0),
                "Net Profit" to line(500.0, 600.0, 700.0, 800.0, 900.0, 1000.0, 1100.0),
                "EPS in Rs" to line(25.0, 30.0, 35.0, 40.0, 45.0, 50.0, 55.0),
            ),
        )
        val f = Forecasts.of(bank, pe, draft())
        assertTrue(f.lender)
        assertNull(f.margin)
        assertEquals("14.9", f.growth.text)
        // 55 x 1.149^5 = 110.14..., x 20.
        assertEquals(55 * Math.pow(1.149, 5.0), f.result!!.eps, 1e-9)
    }

    @Test fun `the saved pages of SBIN and TCS`() {
        val sbin = Forecasts.of(ScreenerParser.parse("SBIN", page("sbin"), 1)!!, null, draft())
        assertTrue(sbin.lender)
        assertNull(sbin.margin)
        assertEquals("", sbin.pe.text)
        assertNull(sbin.result)
        val tcs = Forecasts.of(ScreenerParser.parse("TCS", page("tcs"), 1)!!, null, draft(p = "20"))
        // 164,177 to 267,021 over five years; margins 20.1, 18.8, 19.1, 19.1, 18.5.
        assertEquals("10.2", tcs.growth.text)
        assertEquals("19.1", tcs.margin!!.text)
        // 142.64 x 283,248 x 1.102^5 x 19.1% / 51,858 = 241.9, x 20.
        assertEquals(4838.0, tcs.result!!.price, 5.0)
        assertNull(tcs.warning)
    }

    @Test fun `a loss gives no sum`() {
        val lossNow = company(mapOf("Sales" to line(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 10.0), "Net Profit" to line(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, -5.0), "EPS in Rs" to line(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, -2.0)))
        val f = Forecasts.of(lossNow, pe, draft("10", "20", "20"))
        assertNull(f.result)
        assertEquals("Not possible from a loss (last 12 months).", f.blocked)
    }

    @Test fun `a lender with a loss gives no sum`() {
        val bank = company(
            mapOf(
                "Financing Profit" to line(-1.0, -1.0, -1.0, -1.0, -1.0, -1.0, -1.0),
                "Net Profit" to line(500.0, 600.0, 700.0, 800.0, 900.0, 1000.0, -100.0),
                "EPS in Rs" to line(25.0, 30.0, 35.0, 40.0, 45.0, 50.0, -5.0),
            ),
        )
        val f = Forecasts.of(bank, pe, draft("10", p = "20"))
        assertTrue(f.lender)
        assertNull(f.result)
        assertEquals("Not possible from a loss (last 12 months).", f.blocked)
    }

    @Test fun `a current loss is not replaced by the last full year when sales are missing`() {
        val s = mapOf(
            "Sales" to line(2000.0, 2500.0, 3000.0, 3500.0, 4000.0, 4000.0),
            "Net Profit" to line(300.0, 250.0, 600.0, 700.0, 1000.0, 800.0, -5.0),
            "EPS in Rs" to line(15.0, 12.5, 30.0, 35.0, 50.0, 40.0, -2.0),
        )
        val f = Forecasts.of(company(s), pe, draft("10", "20", "20"))
        assertNull(f.result)
        assertEquals("Not possible from a loss (last 12 months).", f.blocked)
    }

    @Test fun `without a last-12-months column a loss in the newest year is said, sales or none`() {
        val s = mapOf("Net Profit" to line(1.0, 1.0, 1.0, 1.0, 1.0, -5.0), "EPS in Rs" to line(1.0, 1.0, 1.0, 1.0, 1.0, -2.0))
        assertEquals("Not possible from a loss (year to Mar 2026).", Forecasts.of(company(s), pe, draft()).blocked)
    }

    @Test fun `growth typed for the other kind of company is not reused`() {
        val typed = ForecastDraft("X").withGrowth("30", lender = true)
        val f = Forecasts.of(company(), pe, typed)
        assertEquals("14.9", f.growth.text)
        assertFalse(f.growth.yours)
        // Kept as stored, for the day the page reads as a lender again.
        assertEquals(true, ForecastDraft.decode(typed.encode())!!.lenderGrowth)
        assertEquals("30", Forecasts.of(company(), pe, ForecastDraft("X").withGrowth("30", lender = false)).growth.text)
        assertNull(typed.withGrowth(null, lender = false).lenderGrowth)
    }

    @Test fun `a line stored before the kind was kept still reads`() {
        val old = ForecastDraft.decode("""{"s":"X","g":"30","at":1}""")!!
        assertNull(old.lenderGrowth)
        assertEquals("30", Forecasts.of(company(), pe, old).growth.text)
    }

    @Test fun `no price or no earnings a share gives no sum`() {
        assertEquals("The price is not known, so there is no sum.", Forecasts.of(company(price = null), pe, draft()).blocked)
        val noEps = company(mapOf("Sales" to line(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 10.0), "Net Profit" to line(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 5.0)))
        assertEquals("Earnings a share are not known, so there is no sum.", Forecasts.of(noEps, pe, draft()).blocked)
    }

    @Test fun `without a last-12-months column all three figures come from the newest full year`() {
        val s = mapOf(
            "Sales" to line(2000.0, 2500.0, 3000.0, 3500.0, 4000.0, 4000.0, 9999.0),
            "Net Profit" to line(300.0, 250.0, 600.0, 700.0, 1000.0, 800.0),
            "EPS in Rs" to line(15.0, 12.5, 30.0, 35.0, 50.0, 40.0),
        )
        val f = Forecasts.of(company(s), pe, draft("0", "20", "20"))
        assertEquals("year to Mar 2026", f.period)
        assertEquals(40.0 * 4000 * 0.2 / 800, f.result!!.eps, 1e-9)
    }

    @Test fun `a newest year of fifteen months is not used as a year`() {
        val s = listOf("Sales" to 2000.0, "Net Profit" to 300.0, "EPS in Rs" to 15.0)
            .associate { (name, x) -> name to mapOf("Dec 2023" to x, "Mar 2025 15m" to x) }
        assertEquals("Earnings a share are not known, so there is no sum.", Forecasts.of(company(s), pe, draft()).blocked)
    }

    @Test fun `what cannot be known leaves the field empty`() {
        val s = mapOf("Sales" to mapOf("TTM" to 100.0), "Net Profit" to mapOf("TTM" to 10.0), "EPS in Rs" to mapOf("TTM" to 1.0))
        val f = Forecasts.of(company(s), null, draft())
        assertEquals(listOf("", "", ""), listOf(f.growth.text, f.margin!!.text, f.pe.text))
        assertNull(f.growth.past)
        assertNull(f.result)
        assertNull(f.blocked)
    }

    @Test fun `comma or point, and anything else is refused and kept`() {
        assertEquals(1.5, Forecasts.number(" 1,5 ")!!, 0.0)
        assertEquals(-3.0, Forecasts.number("−3%")!!, 0.0)
        assertEquals(.5, Forecasts.number(".5")!!, 0.0)
        assertEquals(12.0, Forecasts.number("12.")!!, 0.0)
        for (bad in listOf("", "-", "abc", "1e3", "NaN", "1,000", "1.2.3", "12x")) assertNull(bad, Forecasts.number(bad))
        val f = Forecasts.of(company(), pe, draft(growth = "ten"))
        assertEquals("ten", f.growth.text)
        assertTrue(f.growth.bad)
        assertNull(f.result)
        val empty = Forecasts.of(company(), pe, draft(growth = ""))
        assertTrue(empty.growth.yours)
        assertFalse(empty.growth.bad)
        assertNull(empty.result)
    }

    @Test fun limits() {
        fun ok(g: String = "10", m: String = "20", p: String = "20") = Forecasts.of(company(), pe, draft(g, m, p)).result != null
        assertTrue(ok(g = "-50") && ok(g = "100") && ok(m = "0") && ok(m = "100") && ok(p = "1") && ok(p = "200"))
        assertFalse(ok(g = "-50.1") || ok(g = "100.1") || ok(m = "-1") || ok(m = "101") || ok(p = "0.9") || ok(p = "201"))
    }

    @Test fun `a past value beyond the limits is shown, not capped`() {
        val s = mapOf(
            "Sales" to line(10.0, 20.0, 40.0, 80.0, 160.0, 1000.0, 1000.0),
            "Net Profit" to line(1.0, 2.0, 4.0, 8.0, 16.0, 100.0, 100.0),
            "EPS in Rs" to line(1.0, 2.0, 4.0, 8.0, 16.0, 100.0, 100.0),
        )
        val f = Forecasts.of(company(s), pe, draft())
        assertEquals("151.2", f.growth.text)
        assertTrue(f.growth.bad)
        assertNull(f.result)
    }

    @Test fun `ten years, and a number of years nobody offers is not used`() {
        assertEquals(10, Forecasts.of(company(), pe, draft(years = 10)).years)
        assertEquals(5, Forecasts.of(company(), pe, draft(years = 7)).years)
    }

    @Test fun `a price and earnings that disagree with the page's PE are warned about`() {
        assertNull(Forecasts.of(company(), pe, draft()).warning)
        // A 1 for 1 bonus in the price and not yet in the earnings.
        assertEquals(
            "The price and the earnings a share on this page do not fit its P/E of 16.0. " +
                "A bonus, split or minority interest may be the cause. Check before relying on this.",
            Forecasts.of(company(price = 400.0), pe, draft()).warning,
        )
    }
}
