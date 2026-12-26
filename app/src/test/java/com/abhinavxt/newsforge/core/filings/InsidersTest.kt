package com.abhinavxt.newsforge.core.filings

import com.abhinavxt.newsforge.data.net.ExtraJson
import org.junit.Assert.assertEquals
import org.junit.Test

class InsidersTest {
    /** Two rows of NSE's real takeover-code list for MARUTI; the first is flagged "Y", though the filing itself says no. */
    @Test
    fun aMutualFundIsNeverTaggedPromoter() {
        val rows = ExtraJson.nseList(javaClass.getResourceAsStream("/nse/sast-maruti.json")!!.readBytes())
        assertEquals("Y", rows.first()["promoterType"])
        val deals = Insiders.sast(rows)
        assertEquals(listOf("ICICI Prudential Mutual Fund" to false, "Life Insurance Corporation of India" to false), deals.map { it.acquirer to it.promoter })
        fun flagged(name: String) = Insiders.sast(listOf(rows.first() + ("acquirerName" to name))).single().promoter
        assertEquals(false, flagged("SBI MF"))
        // Anyone else keeps NSE's flag.
        listOf("Suzuki Motor Corporation", "Comfort Holdings", "ABC Mutual Fund Trustee Ltd").forEach { assertEquals(it, true, flagged(it)) }
    }
}
