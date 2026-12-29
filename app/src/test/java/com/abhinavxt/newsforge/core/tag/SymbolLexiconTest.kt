package com.abhinavxt.newsforge.core.tag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SymbolLexiconTest {

    private val lexicon = SeedSymbols.LEXICON

    @Test
    fun matchesFullCompanyName() {
        assertEquals(listOf("RELIANCE"), lexicon.match("Reliance Industries Q2 net profit rises"))
    }

    @Test
    fun matchesShortFormAlias() {
        assertEquals(listOf("RELIANCE"), lexicon.match("RIL bags Rs 5,000 crore order"))
        assertEquals(listOf("LT"), lexicon.match("L&T wins metro contract"))
    }

    @Test
    fun toleratesCorporateSuffixes() {
        assertEquals(listOf("INFY"), lexicon.match("Infosys Ltd raises guidance"))
        assertEquals(listOf("INFY"), lexicon.match("Infosys Limited raises guidance"))
    }

    @Test
    fun longestMatchWinsBetweenSiblingCompanies() {
        assertEquals(listOf("BAJFINANCE"), lexicon.match("Bajaj Finance NIM compresses"))
        assertEquals(listOf("BAJAJFINSV"), lexicon.match("Bajaj Finserv board meets"))
        // "SBI Life" must not resolve to the bank just because "SBI" appears first.
        assertEquals(listOf("SBILIFE"), lexicon.match("SBI Life Insurance premium income up"))
        assertEquals(listOf("SBIN"), lexicon.match("State Bank of India cuts MCLR"))
    }

    @Test
    fun matchesSeveralCompaniesInOrderOfAppearance() {
        assertEquals(
            listOf("TMPV", "TMCV", "TATASTEEL"),
            lexicon.match("Tata Motors and Tata Steel lead the Nifty higher"),
        )
    }

    @Test
    fun deduplicatesRepeatedMentions() {
        assertEquals(
            listOf("INFY"),
            lexicon.match("Infosys guidance: Infosys said Infosys will grow"),
        )
    }

    @Test
    fun ignoresExchangeAndRegulatorAbbreviations() {
        // Tagging every market headline with the listed exchange entity would be useless.
        assertTrue(lexicon.match("SEBI tightens disclosure norms for BSE and NSE").isEmpty())
        assertTrue(lexicon.match("RBI holds repo rate").isEmpty())
    }

    @Test
    fun ignoresBareSectorWords() {
        assertTrue(lexicon.match("Steel stocks rally as metal prices firm up").isEmpty())
        assertTrue(lexicon.match("Tata group companies gain").isEmpty())
    }

    @Test
    fun handlesEmptyAndSymbolOnlyInput() {
        assertTrue(lexicon.match("").isEmpty())
        assertTrue(lexicon.match("!!! ??? ---").isEmpty())
    }

    @Test
    fun customLexiconRespectsFirstWriterForSharedAlias() {
        val custom = SymbolLexicon(
            listOf(
                SymbolEntry("BIGCO", "Big Company", listOf("Shared Alias")),
                SymbolEntry("SMALLCO", "Small Company", listOf("Shared Alias")),
            )
        )
        assertEquals(listOf("BIGCO"), custom.match("Shared Alias posts results"))
        assertFalse(custom.match("Small Company posts results").contains("BIGCO"))
    }

    @Test
    fun `hitech inside another company's name is not Hi-Tech Pipes`() {
        val lexicon = SymbolLexicon(listOf(SymbolEntry("HITECH", "Hi-Tech Pipes Limited", generated = true)))
        assertEquals(emptyList<String>(), lexicon.match("Mehta Hitech September Profit Rises 31%"))
        assertEquals(listOf("HITECH"), lexicon.match("Hi-Tech Pipes Limited wins order"))
    }

    @Test
    fun `renamed shares tag by old and new name`() {
        for (text in listOf("Zomato shares fall", "Eternal Q2 profit rises", "ETERNAL — Financial Results")) {
            assertEquals(text, listOf("ETERNAL"), lexicon.match(text))
        }
        for (text in listOf("LTIMindtree wins deal", "LTM — Financial Results")) {
            assertEquals(text, listOf("LTM"), lexicon.match(text))
        }
    }

    @Test
    fun `Tata Motors goes by what the headline is about`() {
        val passenger = listOf("TMPV")
        val commercial = listOf("TMCV")
        val both = listOf("TMPV", "TMCV")
        for (word in listOf("passenger vehicle", "PV", "car", "EV", "JLR")) {
            assertEquals(word, passenger, lexicon.match("Tata Motors $word sales rise"))
        }
        for (word in listOf("commercial vehicle", "CV", "truck", "bus")) {
            assertEquals(word, commercial, lexicon.match("Tata Motors $word sales rise"))
        }
        assertEquals(both, lexicon.match("Tata Motors shares surge"))
        assertEquals(both, lexicon.match("Tata Motors Ltd shares surge"))
        assertEquals(both, lexicon.match("Tata Motors car and truck sales rise"))
        assertEquals(both, lexicon.match("Tata Motors raises funds through commercial paper"))
        assertEquals(both, lexicon.match("Tata Motors expands its business"))
    }

    @Test
    fun `a company named outright settles which Tata Motors it is`() {
        assertEquals(listOf("TMCV"), lexicon.match("TMCV — Update: Tata Motors Limited has informed the Exchange"))
        assertEquals(
            listOf("TMPV"),
            lexicon.match("TMPV — Update: Tata Motors Passenger Vehicles Limited has informed the Exchange"),
        )
        assertEquals(listOf("TMPV"), lexicon.match("Tata Motors Passenger Vehicles shares surge"))
    }

    @Test
    fun `a shared name gives a span for each company at the same place`() {
        val spans = lexicon.spans("Tata Motors shares surge")
        assertEquals(listOf("TMPV", "TMCV"), spans.map { it.symbol })
        assertEquals(listOf(0 to 11, 0 to 11), spans.map { it.start to it.end })
    }

    @Test
    fun `the exchange's own list does not take the shared name back`() {
        val bulk = SymbolEntry("TMCV", "Tata Motors Limited", generated = true)
        val withList = SymbolLexicon(SeedSymbols.ENTRIES + bulk)
        assertEquals(listOf("TMPV", "TMCV"), withList.match("Tata Motors Limited shares surge"))
    }
}
