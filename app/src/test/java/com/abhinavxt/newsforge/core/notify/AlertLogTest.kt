package com.abhinavxt.newsforge.core.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlertLogTest {

    private val day = 24 * 60 * 60 * 1000L

    private fun at(time: Long, type: AlertType = AlertType.PRICE) = AlertLog.entry(time, type, listOf("ITC"), "ITC crossed 500")

    @Test
    fun anEntryReadsBackAsWritten() {
        val entry = AlertLog.entry(5L, AlertType.WORDS, listOf("ITC", "TCS"), "\"Order\" in a filing")
        assertEquals(entry, AlertLog.decode(AlertLog.encode(entry)))
    }

    @Test
    fun aLongTitleAndManySymbolsAreCut() {
        val entry = AlertLog.entry(1L, AlertType.STORY, (1..30).map { "S$it" }, "a".repeat(500) + "\nmore")
        assertEquals(AlertLog.MAX_TITLE, entry.title.length)
        assertEquals(AlertLog.MAX_SYMBOLS, entry.symbols.size)
        assertEquals("first", AlertLog.entry(1L, AlertType.STORY, emptyList(), "first\nsecond").title)
    }

    @Test
    fun damagedAndUnknownLinesAreNull() {
        assertNull(AlertLog.decode(""))
        assertNull(AlertLog.decode("{\"at\":5,\"k\":\"PRI"))
        assertNull(AlertLog.decode("{\"at\":5,\"k\":\"NOT_A_KIND\",\"s\":[],\"t\":\"x\"}"))
    }

    @Test
    fun pruneDropsTheOldAndKeepsTheNewestWithinTheLimit() {
        val now = 100 * day
        val kept = AlertLog.prune(listOf(at(now - 36 * day), at(now - 35 * day), at(now)), now)
        assertEquals(listOf(now - 35 * day, now), kept.map { it.at })

        val many = (1..AlertLog.MAX_ENTRIES + 3).map { at(now + it) }
        assertEquals(many.drop(3), AlertLog.prune(many, now))
    }

    @Test
    fun aWeekCountsByKindAndKeepsTheLatestFive() {
        val entries = (1L..7L).map { at(it) } + at(8L, AlertType.STORY) + at(20L)
        val week = AlertLog.week(entries, 1L, 8L)
        assertEquals(mapOf(AlertType.PRICE to 7, AlertType.STORY to 1), week.counts)
        assertEquals(listOf(8L, 7L, 6L, 5L, 4L), week.latest.map { it.at })
    }
}
