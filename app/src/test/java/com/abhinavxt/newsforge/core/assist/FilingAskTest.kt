package com.abhinavxt.newsforge.core.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilingAskTest {
    private val typed = "word ".repeat(100)
    private val mb = 1024L * 1024

    private fun pages(typedPages: Int, scannedPages: Int) = List(typedPages) { typed } + List(scannedPages) { "7\n" }

    @Test
    fun aPageUnderAHundredCharactersIsBlank() {
        assertTrue(FilingAsk.isBlank("a".repeat(99)))
        assertFalse(FilingAsk.isBlank("a".repeat(100)))
        // Space between is not words.
        assertTrue(FilingAsk.isBlank("a \n".repeat(90)))
    }

    @Test
    fun allTypedGoesAsTextAndIsCutWhenLong() {
        assertEquals(FilingAsk.Plan.Text(typed + typed, cut = false), FilingAsk.plan(pages(2, 0), 2, 10))
        assertTrue((FilingAsk.plan(pages(80, 0), 90, 10) as FilingAsk.Plan.Text).cut)
        val long = FilingAsk.plan(listOf("a".repeat(FilingAsk.MAX_CHARS + 1)), 1, 10) as FilingAsk.Plan.Text
        assertTrue(long.cut)
        assertEquals(FilingAsk.MAX_CHARS, long.text.length)
    }

    @Test
    fun allScannedGoesWholeWithinTheLimits() {
        assertEquals(FilingAsk.Plan.WholeFile(60, 15 * mb), FilingAsk.plan(pages(0, 60), 60, 15 * mb))
        assertEquals(FilingAsk.Plan.TooLarge, FilingAsk.plan(pages(0, 61), 61, mb))
        assertEquals(FilingAsk.Plan.TooLarge, FilingAsk.plan(pages(0, 1), 1, 15 * mb + 1))
        // A phone that cannot read the words of a PDF.
        assertEquals(FilingAsk.Plan.WholeFile(3, mb), FilingAsk.plan(emptyList(), 3, mb))
        assertEquals(FilingAsk.Plan.TooLarge, FilingAsk.plan(emptyList(), 61, mb))
    }

    @Test
    fun scannedTablesAmongTypedPagesSendTheFile() {
        // Two pages of many, or a fifth.
        assertEquals(FilingAsk.Plan.WholeFile(30, mb), FilingAsk.plan(pages(28, 2), 30, mb))
        assertEquals(FilingAsk.Plan.WholeFile(5, mb), FilingAsk.plan(pages(4, 1), 5, mb))
    }

    @Test
    fun mixedPastTheLimitsSendsTheTextAndCountsWhatWasNotRead() {
        for (plan in listOf(FilingAsk.plan(pages(60, 3), 63, mb), FilingAsk.plan(pages(7, 3), 10, 16 * mb))) {
            plan as FilingAsk.Plan.Text
            assertEquals(3, plan.unread)
            assertTrue(plan.text.startsWith(typed))
            assertTrue(FilingAsk.data(null, null, plan).contains("3 of the ${plan.read} pages had no readable text"))
        }
    }

    @Test
    fun oneBlankPageAloneIsNotAScan() {
        val plan = FilingAsk.plan(pages(9, 1), 10, mb) as FilingAsk.Plan.Text
        assertEquals(0, plan.unread)
        assertFalse(FilingAsk.data(null, null, plan).contains("readable text"))
    }

    @Test
    fun theDataSaysWhereTheDocumentIs() {
        val text = FilingAsk.data("Outcome", "INFY", FilingAsk.Plan.Text("Revenue 10", cut = false))
        assertTrue(text.contains("Title: Outcome") && text.contains("INFY") && text.contains("Revenue 10"))
        assertTrue(FilingAsk.data(null, null, FilingAsk.Plan.WholeFile(2, 10)).contains("attached"))
    }
}
