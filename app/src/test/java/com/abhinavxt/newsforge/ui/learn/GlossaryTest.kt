package com.abhinavxt.newsforge.ui.learn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossaryTest {
    @Test
    fun theTermAskedForComesFirst() {
        val wanted = mapOf(
            "rsi" to "Relative Strength Index", "macd" to "MACD", "pe" to "Price-to-Earnings", "P/B" to "Price-to-Book",
            "ebit" to "EBIT", "ebitda" to "EBITDA", "roe" to "Return on Equity", "ipo" to "IPO", "vwap" to "Volume-weighted average price",
            "stt" to "STT", "gmp" to "Grey market premium", "pledge" to "Pledged shares", "OI" to "Open interest", " nim " to "Net interest margin",
        )
        for ((query, name) in wanted) assertEquals(query, name, Glossary.find(query).firstOrNull()?.name)
    }

    @Test
    fun aBlankSearchIsEverythingAndNonsenseIsNothing() {
        assertEquals(Glossary.ALL, Glossary.find("  "))
        assertTrue(Glossary.find("zzzz").isEmpty())
    }

    @Test
    fun everyTermHasItsOwnNameAndAMeaning() {
        // The list is keyed by name, so two the same would crash the page.
        assertEquals(emptyList<String>(), Glossary.ALL.groupBy { it.name }.filterValues { it.size > 1 }.keys.toList())
        assertTrue(Glossary.ALL.all { it.meaning.isNotBlank() && it.short.isNotBlank() && it.group.isNotBlank() })
    }
}
