package com.abhinavxt.newsforge.core.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilingAskTest {
    private val page = "word ".repeat(100)

    @Test
    fun underTwoHundredCharactersAPageIsAScan() {
        assertTrue(FilingAsk.isScan("", 3))
        assertTrue(FilingAsk.isScan("a".repeat(599), 3))
        assertFalse(FilingAsk.isScan("a".repeat(600), 3))
        // Space between is not words.
        assertTrue(FilingAsk.isScan("a \n".repeat(100), 1))
    }

    @Test
    fun wordsGoAsTextAndAreCutWhenLong() {
        assertEquals(FilingAsk.Plan.Text(page, cut = false), FilingAsk.plan(page, 1, 1, 10))
        assertTrue((FilingAsk.plan(page, 1, 90, 10) as FilingAsk.Plan.Text).cut)
        val long = FilingAsk.plan("a".repeat(FilingAsk.MAX_CHARS + 1), 80, 80, 10) as FilingAsk.Plan.Text
        assertTrue(long.cut)
        assertEquals(FilingAsk.MAX_CHARS, long.text.length)
    }

    @Test
    fun aScanGoesWholeWithinTheLimits() {
        val mb = 1024L * 1024
        assertEquals(FilingAsk.Plan.WholeFile(60, 15 * mb), FilingAsk.plan("", 60, 60, 15 * mb))
        assertEquals(FilingAsk.Plan.TooLarge, FilingAsk.plan("", 61, 61, mb))
        assertEquals(FilingAsk.Plan.TooLarge, FilingAsk.plan("", 1, 1, 15 * mb + 1))
    }

    @Test
    fun theDataSaysWhereTheDocumentIs() {
        val text = FilingAsk.data("Outcome", "INFY", FilingAsk.Plan.Text("Revenue 10", cut = false))
        assertTrue(text.contains("Title: Outcome") && text.contains("INFY") && text.contains("Revenue 10"))
        assertTrue(FilingAsk.data(null, null, FilingAsk.Plan.WholeFile(2, 10)).contains("attached"))
    }
}
