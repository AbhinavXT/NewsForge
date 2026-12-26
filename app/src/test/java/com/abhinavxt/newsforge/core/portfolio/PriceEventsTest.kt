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

    @Test fun `each real row keeps its own ex-date`() {
        val found = Dividends.priceEvents(rows).map { "${it.symbol} ${it.exDate}" }
        assertEquals(
            listOf(
                "RAMRAT 2025-12-26", "SIYSIL 2026-08-21", "NUVAMA 2025-12-26", "KOTAKBANK 2026-01-14", "KAPSTON 2026-12-10",
                "VERTOZ 2025-06-25", "DCMSRIND 2025-12-26", "HILTON 2025-12-26", "ESSENTIA 2026-05-20", "SHAH 2026-05-27",
                "RELTD 2026-06-08", "GANGAFORGE 2026-07-02", "QUINT 2026-08-25", "SUVIDHAA 2026-11-04", "PRAXIS 2026-11-18",
                "AVANTEL 2025-05-07", "SEPC 2025-05-23",
            ).sorted(),
            found.sorted(),
        )
    }

    @Test fun `the ratio gives the price factor, where shares are given`() {
        val found = Dividends.priceEvents(rows).associate { it.symbol to it.factor }
        // SIYSIL's bonus was in preference shares.
        assertEquals(listOf(0.5, 0.2, 0.2, 0.2, 10.0, null, null, null), listOf("RAMRAT", "NUVAMA", "KOTAKBANK", "KAPSTON", "VERTOZ", "SIYSIL", "DCMSRIND", "HILTON").map { found.getValue(it) })
        assertEquals(0.8, Dividends.priceEvents(listOf(mapOf("symbol" to "A", "subject" to "Bonus 1:4", "exDate" to "05-Mar-2026"))).single().factor!!, 1e-12)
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
            listOf(PriceEvent("ABC", day, PriceAction.BONUS, 0.5), PriceEvent("ABC", day, PriceAction.SPLIT, 0.5)),
            Dividends.priceEvents(listOf(row("Bonus 1:1/Face Value Sub-Division From Rs 10 To Rs 5", "05-Mar-2026"), row("Bonus 1:1", "-"))),
        )
    }
}
