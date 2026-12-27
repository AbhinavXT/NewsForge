package com.abhinavxt.newsforge.core.quote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexNamesTest {

    @Test
    fun `well-known indices come first, the rest by name`() {
        val names = listOf(
            "NIFTY HOUSING", "NIFTY BANK", "NIFTY SMALLCAP 250", "NIFTY 500", "NIFTY ALPHA 50", "NIFTY IT",
            "NIFTY MIDCAP 150", "NIFTY 200", "NIFTY 100", "NIFTY NEXT 50", "NIFTY 50", "NIFTY 50",
        )
        assertEquals(
            listOf(
                "Nifty 50", "Nifty Next 50", "Nifty 100", "Nifty 200", "Nifty 500", "Nifty Midcap 150",
                "Nifty Smallcap 250", "Nifty Bank", "Nifty IT", "Nifty Alpha 50", "Nifty Housing",
            ),
            IndexNames.ordered(names),
        )
    }

    @Test
    fun `short words and joined words keep their spelling`() {
        assertEquals(
            listOf("Nifty PSU Bank", "Nifty India FPI 150", "Nifty LargeMidcap 250", "Nifty100 Enhanced ESG"),
            IndexNames.ordered(listOf("NIFTY100 ENHANCED ESG", "NIFTY LARGEMIDCAP 250", "NIFTY INDIA FPI 150", "NIFTY PSU BANK")),
        )
    }

    @Test
    fun `no list is not known, an empty one is in none`() {
        assertEquals("Nifty indices: not known", IndexNames.line(null))
        assertEquals("In no Nifty index", IndexNames.line(emptyList()))
        assertFalse(IndexNames.hasMore(null))
        assertFalse(IndexNames.hasMore(emptyList()))
    }

    @Test
    fun `three names are shown and the rest counted`() {
        val five = listOf("NIFTY 500", "NIFTY 200", "NIFTY 100", "NIFTY 50", "NIFTY BANK")
        assertEquals("In Nifty 50, Nifty 100, Nifty 200 and 2 more", IndexNames.line(five))
        assertEquals("In Nifty 50, Nifty 100, Nifty 200, Nifty 500 and Nifty Bank", IndexNames.line(five, all = true))
        assertTrue(IndexNames.hasMore(five))
        assertEquals("In Nifty 500", IndexNames.line(listOf("NIFTY 500")))
        assertEquals("In Nifty 200 and Nifty 500", IndexNames.line(listOf("NIFTY 500", "NIFTY 200")))
    }
}
