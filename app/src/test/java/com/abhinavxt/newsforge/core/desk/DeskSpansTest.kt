package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Test

class DeskSpansTest {

    private fun found(text: String, vararg symbols: String) =
        DeskSpans.find(text, symbols.toList()).map { text.substring(it.start, it.end) to it.start }

    @Test
    fun `only whole names are found`() {
        assertEquals(emptyList<Pair<String, Int>>(), found("BELRISE M&MFIN AL-BEL bel", "BEL", "M&M"))
        assertEquals(listOf("BEL" to 0, "M&M" to 9, "BEL" to 14), found("BEL, and M&M (BEL", "BEL", "M&M"))
    }

    @Test
    fun `the longer name wins where two overlap`() {
        assertEquals(listOf("BAJAJ-AUTO" to 0, "BAJAJ" to 11), found("BAJAJ-AUTO BAJAJ", "BAJAJ", "BAJAJ-AUTO", "AUTO"))
    }

    @Test
    fun `tags round trip`() {
        for (answer in listOf(DeskAnswer("x"), DeskAnswer("x", listOf("BEL", "M&M"), "BEL"), DeskAnswer("x", chart = "M&M"))) {
            assertEquals(answer.symbols to answer.chart, DeskSpans.decode(DeskSpans.encode(answer.symbols, answer.chart)))
        }
    }
}
