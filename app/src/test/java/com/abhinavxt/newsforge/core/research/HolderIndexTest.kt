package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.system.measureTimeMillis

class HolderIndexTest {
    private val sep = LocalDate.of(2026, 9, 30)
    private val jun = LocalDate.of(2026, 6, 30)

    private fun company(symbol: String, vararg holders: Pair<String, Double>, quarter: LocalDate = sep) =
        symbol to listOf(QuarterHolders(symbol, quarter, holders.map { Holder(it.first, it.second, 1000, false) }))

    private val index = HolderIndex.of(
        mapOf(
            company("AAA", "Mr. Ramesh Kumar Shah" to 2.0, "Zenith Traders Pvt Ltd" to 1.5),
            company("BBB", "SHAH RAMESH KUMAR" to 3.0, "Zenith Traders Private Limited" to 1.1),
            company("CCC", "Ramesh K Shah" to 4.0, quarter = jun),
        ),
    )

    @Test
    fun caseOrderAndTitlesDoNotTellNamesApart() {
        val found = index.search("kumar ramesh").single()
        assertEquals("Mr. Ramesh Kumar Shah", found.name)
        assertEquals(listOf("BBB", "AAA"), found.stakes.map { it.symbol })
        assertEquals(listOf("AAA", "BBB"), index.search("M/s Zenith Limited").single().stakes.map { it.symbol })
    }

    @Test
    fun twoSpellingsStayApart() {
        assertEquals(listOf("Mr. Ramesh Kumar Shah", "Ramesh K Shah"), index.search("shah ram").map { it.name })
        val followed = Investor("Ramesh Shah", listOf("Ramesh Shah"), exact = true)
        assertTrue(!followed.owns("Ramesh K Shah"))
        assertTrue(followed.owns("Shri. SHAH RAMESH"))
    }

    private fun same(a: String, b: String) = Shareholders.nameWords(a) == Shareholders.nameWords(b)

    @Test
    fun initialsAndPartsOfAFirmsNameAreNotHonorifics() {
        assertTrue(!same("MS Dhoni Subramanian", "Dhoni Subramanian"))
        assertTrue(!same("Shri Ram Investments Ltd", "Ram Investments Ltd"))
        assertTrue(!same("Dr Reddy's Laboratories", "Reddy's Laboratories"))
        assertTrue(!same("LIC", "Life Insurance Corporation of India"))
        assertTrue(!same("Ramesh Shah HUF", "Ramesh Shah"))
        for (title in listOf("Mr.", "Mr", "Ms.", "Mrs", "Dr.", "Dr", "Smt", "Shri.")) assertTrue(title, same("$title Rakesh Jhunjhunwala", "Rakesh Jhunjhunwala"))
        assertTrue(same("Zenith Ltd", "Zenith Limited"))
        assertTrue(same("Zenith Pvt Ltd", "Zenith Private Limited"))
    }

    @Test
    fun oneLetterIsTooShortButATitleAloneIsSearched() {
        assertTrue(index.tooShort("a"))
        assertTrue(!index.tooShort("ze"))
        assertTrue(!index.tooShort("dr"))
    }

    @Test
    fun aBuildNoLongerWantedStops() {
        var seen = 0
        val stopped = runCatching { HolderIndex.of(mapOf(company("AAA"), company("BBB"))) { if (++seen == 2) error("stop") } }
        assertTrue(stopped.isFailure)
        assertEquals(2, seen)
    }

    @Test
    fun theQuarterIsNamedAndTheOthersCounted() {
        assertEquals(3, index.companies)
        assertEquals(sep, index.quarter)
        assertEquals(1, index.otherQuarter)
        assertEquals(emptyList<FoundHolder>(), index.search("a"))
        assertEquals(emptyList<FoundHolder>(), index.search("Ltd"))
    }

    @Test
    fun aHolderNoLongerNamedIsNotSaidToHaveSold() {
        val book = mapOf(
            "LEFT" to listOf(
                QuarterHolders("LEFT", sep, emptyList()),
                QuarterHolders("LEFT", jun, listOf(Holder("Vijay Kedia", 1.1, 100, false))),
            ),
        )
        val positions = Shareholders.positions(Investor("Vijay Kedia", listOf("Vijay Kedia"), exact = true), book)
        assertEquals("No longer among holders of 1%", positions.single().change.word)
        assertEquals(listOf("0 companies", "1 no longer among holders of 1%"), Shareholders.summary(positions))
    }

    @Test
    fun searchingAllCompaniesIsQuick() {
        val book = (0 until 2000).associate { c -> company("C$c", *Array(20) { h -> "Holder ${c * 20 + h} Family Trust" to 1.5 }) }
        val all = HolderIndex.of(book)
        var found = 0
        // Far above what it takes, so that a busy machine does not fail it.
        assertTrue(measureTimeMillis { found = all.search("family trust").size } < 500)
        assertEquals(40_000, found)
    }
}
