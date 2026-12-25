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
        // Anyone else keeps NSE's flag.
        assertEquals(true, Insiders.sast(listOf(rows.first() + ("acquirerName" to "Suzuki Motor Corporation"))).single().promoter)
    }
}
