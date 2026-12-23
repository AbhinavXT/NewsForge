package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.desk.DossierCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The shapes TickerForge's `nfapi.py` answers with. */
class TickerForgeJsonTest {

    @Test
    fun readsADossier() {
        val d = TickerForgeJson.dossier(
            """
            {"api":1,"symbol":"COCHINSHIP","name":"COCHIN SHIPYARD","ts":1798010860,"session":false,
             "cards":[{"id":"valuation","title":"Valuation","tone":"bad","headline":"Overvalued",
                       "rows":[["Graham Number","₹360"],["bad"]],"note":"A model."},
                      {"id":"filings","title":"Exchange filings","tone":"neutral","rows":[]},
                      {"title":"no id"}],
             "alerts":[{"id":7,"label":"COCHINSHIP > 1500","kind":"price_gt"}],
             "trades":[{"id":3,"side":"long","entry":1400.5,"stop":null,"qty":10}],
             "errors":{"signals":"timed out"}}
            """.trimIndent()
        )
        assertEquals("COCHINSHIP", d.symbol)
        assertFalse(d.session)
        assertEquals(1_798_010_860_000L, d.atMillis)
        assertEquals(listOf("valuation", "filings"), d.cards.map { it.id })
        assertEquals(DossierCard.Tone.BAD, d.cards[0].tone)
        assertEquals(listOf("Graham Number" to "₹360"), d.cards[0].rows)
        assertNull(d.cards[1].headline)
        assertEquals(7L, d.alerts.single().id)
        assertNull(d.trades.single().stop)
        assertEquals(10, d.trades.single().quantity)
        assertEquals("timed out", d.errors["signals"])
    }

    @Test
    fun readsTheBriefAndALogResult() {
        val b = TickerForgeJson.brief(
            """{"ts":1,"sections":[{"id":"positions","lines":["Positions","BEL +1.2R"]}],"failed":[{"id":"news","error":"x"}]}"""
        )
        assertEquals("Positions", b.sections.single().heading)
        assertEquals(listOf("BEL +1.2R"), b.sections.single().body)
        assertEquals(listOf("news"), b.failed)

        val r = TickerForgeJson.logResult(
            """{"id":12,"symbol":"BEL","warnings":[{"key":"rr","label":"Reward:risk under 1.5","detail":"1.2"}]}"""
        )
        assertEquals(12L, r.tradeId)
        assertEquals(listOf("Reward:risk under 1.5"), r.warnings)
    }

    @Test
    fun readsFastApiErrorDetail() {
        assertEquals("Unknown symbol X", TickerForgeJson.detail("""{"detail":"Unknown symbol X"}"""))
        assertNull(TickerForgeJson.detail("not json"))
    }
}
