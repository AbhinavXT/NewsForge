package com.abhinavxt.newsforge.core.funds

import com.abhinavxt.newsforge.core.export.Xlsx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FundHoldingsTest {

    private val sheet = listOf(
        listOf<Any?>("Monthly portfolio statement"),
        listOf<Any?>(null, "Name of the Instrument", "ISIN", "Industry", "Quantity", "% to NAV"),
        listOf<Any?>(null, "Equity & Equity related"),
        listOf<Any?>(null, "HDFC Bank Limited", "INE040A01034", "Banks", 1000, 0.081),
        listOf<Any?>(null, "Infosys & Co <Ltd>", "INE009A01021", "IT", 500, 0.05),
        listOf<Any?>(null, "Sub Total", null, null, null, 0.131),
        listOf<Any?>(null, "TREPS", null, null, null, 0.02),
    )

    @Test
    fun `an Excel file written here reads back, and only companies are kept`() {
        val back = Xlsx.read(Xlsx.write("Scheme A", sheet))!!.getValue("Scheme A")
        assertEquals("Infosys & Co <Ltd>", back[4][1])
        val stakes = FundHoldings.parse(back)
        assertEquals(listOf("INE040A01034", "INE009A01021"), stakes.map { it.isin })
        assertEquals(8.1, stakes.first().percent, 1e-9)
        assertNull(Xlsx.read("not a zip".toByteArray()))
    }

    @Test
    fun `overlap adds the smaller weight of each shared company`() {
        val a = FundPortfolio("A", listOf(FundStake("HDFC Bank Ltd", "INE040A01034", 8.0), FundStake("ITC Ltd.", null, 3.0), FundStake("TCS", null, 2.0)), 0)
        val b = FundPortfolio("B", listOf(FundStake("HDFC BANK LIMITED", "INE040A01034", 5.0), FundStake("ITC Limited", null, 4.0)), 0)
        assertEquals(8.0, FundHoldings.overlap(a, b).percent, 1e-9)
    }

    @Test
    fun `looking through funds adds them to what is held directly`() {
        val fund = FundPortfolio("A", listOf(FundStake("Infosys Ltd", null, 10.0)), 0)
        val top = FundHoldings.lookThrough(mapOf("Infosys Limited" to 5000.0), listOf(fund to 20_000.0)).single()
        assertEquals(5000.0, top.direct, 0.0)
        assertEquals(2000.0, top.viaFunds, 1e-9)
    }

    @Test
    fun `finds the funds that hold a company however they spell it`() {
        val a = FundPortfolio("A", listOf(FundStake("INFOSYS LTD.", null, 4.0), FundStake("ITC", null, 2.0)), 0)
        val b = FundPortfolio("B", listOf(FundStake("Infosys Limited", "INE009A01021", 6.0)), 0)
        assertEquals(listOf("B" to 6.0, "A" to 4.0), FundHoldings.holding(listOf(a, b), "Infosys Ltd"))
        assertEquals(emptyList<Pair<String, Double>>(), FundHoldings.holding(listOf(a, b), "Wipro Ltd"))
    }
}
