package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.data.net.ExtraJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Against rows taken from NSE's whole-market corporate actions answer. */
class PriceEventsTest {

    private val rows = ExtraJson.nseList(javaClass.getResourceAsStream("/nse/corporate_actions.json")!!.readBytes())

    @Test fun `every kind and wording in the real rows is read`() {
        val found = Dividends.priceEvents(rows).groupBy({ it.action }, { it.symbol })
        assertEquals(listOf("RAMRAT", "SIYSIL"), found[PriceAction.BONUS])
        assertEquals(listOf("NUVAMA", "KOTAKBANK", "KAPSTON"), found[PriceAction.SPLIT])
        assertEquals(listOf("VERTOZ"), found[PriceAction.CONSOLIDATION])
        assertEquals(listOf("DCMSRIND"), found[PriceAction.DEMERGER])
        assertEquals(
            listOf("HILTON", "ESSENTIA", "SHAH", "RELTD", "GANGAFORGE", "QUINT", "SUVIDHAA", "PRAXIS", "AVANTEL", "SEPC"),
            found[PriceAction.RIGHTS],
        )
    }

    @Test fun `dividends, interest, payouts and meetings are not price events`() {
        val quiet = rows.filter { r -> listOf("Dividend", "Interest", "Distribution", "Buy Back", "Redemption", "General Meeting").any { it in r["subject"]!! } }
        assertTrue(quiet.size >= 10)
        assertEquals(emptyList<PriceEvent>(), Dividends.priceEvents(quiet))
    }

    @Test fun `one row can name several actions, and a row without a date is skipped`() {
        fun row(subject: String, date: String) = mapOf("symbol" to " abc ", "subject" to subject, "exDate" to date)
        val day = LocalDate.of(2026, 3, 5)
        assertEquals(
            listOf(PriceEvent("ABC", day, PriceAction.BONUS), PriceEvent("ABC", day, PriceAction.SPLIT)),
            Dividends.priceEvents(listOf(row("Bonus 1:1/Face Value Sub-Division From Rs 10 To Rs 5", "05-Mar-2026"), row("Bonus 1:1", "-"))),
        )
    }
}
