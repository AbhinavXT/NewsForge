package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskSuggestionsTest {

    private val suggester = DeskSuggester(
        available = DeskCommand.entries.toSet(),
        followed = listOf("TCS", "BEL", "BHEL", "M&M"),
        others = listOf("BAJAJ-AUTO", "BEL", "BEML", "M&MFIN", "BPCL", "BSE", "BOSCH", "BIOCON", "BATA", "BDL", "INFY"),
    )

    private fun words(line: String) = suggester.suggest(line).words

    @Test
    fun `nothing for an empty or blank line`() {
        for (line in listOf("", "   ", "/")) assertEquals(DeskHints(), suggester.suggest(line))
    }

    @Test
    fun `commands by word first, then by alias`() {
        assertEquals(listOf("alert", "alerts"), words("al"))
        assertEquals(listOf("alert", "alerts"), words("AL"))
        // "quote" is another word for price.
        assertEquals(listOf("query", "price"), words("qu"))
        assertEquals(listOf("alert", "alerts"), words("/al"))
    }

    @Test
    fun `only commands that can be answered`() {
        val few = DeskSuggester(setOf(DeskCommand.ALERT, DeskCommand.HELP))
        assertEquals(listOf("alert"), few.suggest("al").words)
        assertEquals(DeskHints(), few.suggest("price "))
    }

    @Test
    fun `unknown words offer nothing`() {
        assertEquals(DeskHints(), suggester.suggest("zzz"))
        assertEquals(DeskHints(), suggester.suggest("zzz B"))
    }

    @Test
    fun `the command is known once its word or alias is typed in full`() {
        assertEquals(DeskCommand.ALERT, suggester.suggest("alert").command)
        assertEquals(DeskCommand.PRICE, suggester.suggest("QUOTE BE").command)
        assertNull(suggester.suggest("aler").command)
    }

    @Test
    fun `followed stocks come first, at most eight in all`() {
        assertEquals(listOf("BEL", "BHEL", "BAJAJ-AUTO", "BEML", "BPCL", "BSE", "BOSCH", "BIOCON"), words("alert b"))
        assertEquals(listOf("BEL", "BEML"), words("price BE"))
    }

    @Test
    fun `a trailing space offers the followed stocks only`() {
        assertEquals(listOf("BEL", "BHEL", "M&M", "TCS"), words("alert "))
        assertEquals(emptyList<String>(), words("price BEL "))
    }

    @Test
    fun `tickers with an ampersand or a hyphen`() {
        assertEquals(listOf("M&M", "M&MFIN"), words("price m&"))
        assertEquals(listOf("BAJAJ-AUTO"), words("price bajaj-"))
    }

    @Test
    fun `fixed choices from the usage`() {
        assertEquals(listOf("bull", "bear"), words("board "))
        assertEquals(listOf("bear"), words("board be"))
        assertEquals(listOf("NIFTY", "BANKNIFTY", "FINNIFTY"), words("options "))
        assertEquals(listOf("1m", "15m", "1h"), words("ind BEL 1"))
        assertEquals("latest", words("results ").first())
        assertEquals(listOf("stats"), words("journal st"))
        assertEquals("all", words("unalert ").first())
    }

    @Test
    fun `places after a verb`() {
        assertEquals(listOf("buy", "sell"), words("log "))
        assertEquals(listOf("BEL", "BEML"), words("log buy BE"))
        assertEquals(listOf("BEL", "BEML"), words("paper buy BE"))
        assertEquals(listOf("BEL", "BEML"), words("paper close BE"))
        assertEquals(emptyList<String>(), words("paper orders B"))
        assertEquals(listOf("source"), words("mute sou"))
        assertEquals(listOf("BEL", "BEML"), words("mute BE"))
        assertEquals(emptyList<String>(), words("mute word B"))
        assertEquals(emptyList<String>(), words("mute source B"))
    }

    @Test
    fun `stocks of a batch begin after the strategy`() {
        assertEquals(emptyList<String>(), words("batch super"))
        assertEquals(emptyList<String>(), words("batch ema c"))
        assertEquals(listOf("followed", "held", "BEL", "BHEL", "M&M", "TCS"), words("batch supertrend "))
        assertEquals(listOf("BEL", "BEML"), words("batch ema cross BE"))
        assertEquals(emptyList<String>(), words("batch supertrend held B"))
    }

    @Test
    fun `settings take no place and are not completed`() {
        assertEquals(listOf("BEL", "BEML"), words("size BE"))
        assertEquals(emptyList<String>(), words("size BEL entry=4"))
        assertEquals(listOf("BEL", "BEML"), words("paper buy qty=5 BE"))
    }

    @Test
    fun `free text takes no stocks`() {
        for (line in listOf("query b", "search b", "investor b", "scan b", "ipo b", "compare b", "alert BEL > b", "wf BEL b")) {
            assertEquals(line, emptyList<String>(), words(line))
        }
    }

    @Test
    fun `help offers commands`() {
        assertEquals(listOf("alert", "alerts"), words("help al"))
    }

    @Test
    fun `every usage is understood`() {
        for (command in DeskCommand.entries) {
            val tokens = command.usage.split(' ').drop(1).filter { it != "|" }
            for (token in tokens.flatMap(DeskSuggester::alternatives)) {
                val known = token in DeskSuggester.PLACEHOLDERS || token in DeskSuggester.INDICES ||
                    token.none { it.isUpperCase() }
                assertTrue("${command.word}: $token", known)
            }
            // Whatever names a stock in its usage offers one somewhere in the first two places.
            if ("SYM" in command.usage) {
                val before = listOf(emptyList(), listOf("buy"), listOf("supertrend"))
                assertTrue(command.word, before.any { DeskSuggester.slot(command, it)?.stock == true })
            }
        }
    }

    @Test
    fun `accepting replaces the word being typed`() {
        assertEquals("alert ", acceptSuggestion("al", "alert"))
        assertEquals("/alert ", acceptSuggestion("/al", "alert"))
        assertEquals("alert BEL ", acceptSuggestion("alert b", "BEL"))
        assertEquals("alert BEL ", acceptSuggestion("alert ", "BEL"))
        assertEquals("price M&M ", acceptSuggestion("price m&", "M&M"))
    }
}
