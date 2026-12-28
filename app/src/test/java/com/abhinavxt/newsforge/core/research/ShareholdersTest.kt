package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.data.net.ExtraJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Against cut-down copies of Titan's real filing for September 2026 and NSE's list of its filings. */
class ShareholdersTest {
    private fun file(name: String) = javaClass.getResourceAsStream("/nse/$name")!!.readBytes()
    private val sep = LocalDate.of(2026, 9, 30)
    private val jun = LocalDate.of(2026, 6, 30)
    private val rekha = Shareholders.KNOWN.first()

    private fun quarter(q: LocalDate, vararg holders: Pair<String, Double>, symbol: String = "ABC") =
        QuarterHolders(symbol, q, holders.map { Holder(it.first, it.second, (it.second * 1000).toLong(), false) })

    @Test
    fun readsWhoOwnsTitan() {
        val holders = Shareholders.parse(file("shareholding-titan.xml"))
        val top = holders.first()
        assertEquals("Tamilnadu Industrial Development Corporation Ltd", top.name)
        assertEquals(27.88, top.percent, 0.001)
        assertTrue(top.promoter)
        // Two accounts, 4.24% and 1.07%, are one person.
        val her = holders.single { rekha.owns(it.name) }
        assertEquals("Rekha Jhunjhunwala", her.name)
        assertEquals(5.31, her.percent, 0.001)
        assertEquals(47_184_470, her.shares)
        assertFalse(her.promoter)
        assertTrue(holders.none { it.percent < Shareholders.KEPT_PERCENT })
        val shouting = file("shareholding-titan.xml").decodeToString().replace("Tamilnadu Industrial Development Corporation Ltd", "S&amp;P  SBI HOLDINGS LTD.")
        assertEquals("S&P SBI Holdings Ltd", Shareholders.parse(shouting.toByteArray()).first().name)
    }

    @Test
    fun percentagesWrittenOutOfAHundredReadTheSame() {
        val scaled = file("shareholding-titan.xml").decodeToString()
            .replace(Regex("(ShareholdingAsAPercentageOfTotalNumberOfShares [^>]*>)([0-9.]+)<")) { "${it.groupValues[1]}${it.groupValues[2].toDouble() * 100}<" }
        assertEquals(27.88, Shareholders.parse(scaled.toByteArray()).first().percent, 0.001)
    }

    @Test
    fun listsEachQuarterOnceAndSkipsOtherDates() {
        val real = Shareholders.filings(ExtraJson.nseList(file("shareholding-list.json")))
        assertEquals(listOf(sep, jun, LocalDate.of(2026, 3, 31)), real.map { it.quarter })
        fun row(date: String, sent: String, url: String) = mapOf("symbol" to "ABC", "date" to date, "broadcastDate" to sent, "xbrl" to url)
        val rows = listOf(
            row("30-SEP-2026", "10-OCT-2026 10:00:00", "https://x/old.xml"),
            row("30-SEP-2026", "20-OCT-2026 10:00:00", "https://x/revised.xml"),
            row("11-DEC-2026", "12-DEC-2026 10:00:00", "https://x/listing.xml"),
            row("30-JUN-2026", "10-JUL-2026 10:00:00", "-"),
        )
        assertEquals(listOf("https://x/revised.xml"), Shareholders.filings(rows).map { it.url })
    }

    @Test
    fun saysWhatChangedInTheQuarter() {
        val now = quarter(sep, "Rekha Jhunjhunwala" to 5.3, "New Fund" to 1.2, "Same Fund" to 2.0)
        val before = quarter(jun, "REKHA  JHUNJHUNWALA" to 5.0, "Same Fund" to 2.0, "Gone Fund" to 1.5)
        assertEquals(listOf("Bought 0.30 points", "New above 1%", null, "No longer among holders of 1%"), Shareholders.changes(now, before).map { it.word })
        // With no earlier quarter read, nothing may be called new.
        assertTrue(Shareholders.changes(now, null).all { it.word == null && it.direction == 0 })
    }

    /** Tata Motors, September 2026: 1.33% became 1.32% with not one share sold. */
    @Test
    fun aStakeDilutedByNewSharesWasNotSold() {
        fun one(q: LocalDate, percent: Double, shares: Long) = QuarterHolders("TMPV", q, listOf(Holder("Rekha Jhunjhunwala", percent, shares, false)))
        assertEquals(0, Shareholders.changes(one(sep, 1.32, 48_798_260), one(jun, 1.33, 48_798_260)).single().direction)
        assertEquals(0, Shareholders.positions(rekha, mapOf("TMPV" to listOf(one(sep, 1.32, 48_798_260), one(jun, 1.33, 48_798_260)))).single().change.direction)
        assertEquals(-1, Shareholders.changes(one(sep, 1.30, 48_000_000), one(jun, 1.33, 48_798_260)).single().direction)
    }

    @Test
    fun anInvestorsPositionsAddTheirNamesAndCompareAdjacentQuartersOnly() {
        val damani = Shareholders.KNOWN.single { it.name == "Radhakishan Damani" }
        val book = mapOf(
            "ABC" to listOf(quarter(sep, "Radhakishan S Damani" to 2.0, "Bright Star Investments Pvt Ltd" to 1.0), quarter(jun, "Radhakishan S Damani" to 2.0)),
            "OLD" to listOf(quarter(sep, "Radhakishan Damani" to 1.5, symbol = "OLD"), quarter(LocalDate.of(2025, 9, 30), "Radhakishan Damani" to 9.0, symbol = "OLD")),
            "LEFT" to listOf(quarter(sep, symbol = "LEFT"), quarter(jun, "Radhakishan Damani" to 1.1, symbol = "LEFT")),
            "NOT" to listOf(quarter(sep, "Radha Damani Trust" to 3.0, symbol = "NOT")),
        )
        val held = Shareholders.positions(damani, book)
        assertEquals(listOf("ABC", "OLD", "LEFT"), held.map { it.symbol })
        assertEquals("Bought 1.00 points", held[0].change.word)
        assertNull(held[1].change.word)
        assertEquals("No longer among holders of 1%", held[2].change.word)
    }

    @Test
    fun namesCompaniesWhoseQuarterBeforeIsUnread() {
        val book = mapOf(
            "BOTH" to listOf(quarter(sep), quarter(jun)),
            "ONE" to listOf(quarter(sep)),
            "GAP" to listOf(quarter(sep), quarter(LocalDate.of(2025, 9, 30))),
        )
        assertEquals(listOf("ONE", "GAP"), Shareholders.lackingPrevious(book))
    }

    @Test
    fun knowsWhichQuarterMustBeFiled() {
        assertEquals(sep, Shareholders.due(LocalDate.of(2026, 12, 25)))
        assertEquals(jun, Shareholders.due(LocalDate.of(2026, 10, 20)))
        assertEquals(sep, Shareholders.due(LocalDate.of(2026, 10, 22)))
        assertEquals(jun, Shareholders.before(sep))
        assertEquals(LocalDate.of(2025, 12, 31), Shareholders.before(LocalDate.of(2026, 3, 31)))
    }

    @Test
    fun savedLinesReadBackAndACutOneIsDropped() {
        val q = quarter(sep, "A \"quoted\" name" to 1.25)
        val line = Shareholders.encode(q)
        assertEquals(q, Shareholders.decode(line))
        assertNull(Shareholders.decode(line.dropLast(9)))
        assertNull(Shareholders.decode(""))
    }
}
