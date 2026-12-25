package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskCommandsTest {

    private fun run(line: String) = DeskCommands.parse(line) as DeskLine.Run

    @Test
    fun `every word and alias names one command`() {
        val words = DeskCommand.entries.flatMap { it.aliases + it.word }
        assertEquals(words, words.distinct())
        assertEquals(words, words.map { it.lowercase() })
        for (command in DeskCommand.entries) {
            for (word in command.aliases + command.word) assertEquals(word, command, run("$word BEL").command)
        }
    }

    @Test
    fun `every example and usage parses to its own command`() {
        for (command in DeskCommand.entries) {
            assertEquals(command.example, command, run(command.example).command)
            assertEquals(command.usage, command, run(command.usage).command)
        }
        assertEquals(55, DeskCommand.entries.size)
    }

    @Test
    fun `a slash is dropped, case is kept after the command word`() {
        val line = run("  /Mute   word  Tarot Cards ")
        assertEquals(DeskCommand.MUTE, line.command)
        assertEquals(listOf("word", "Tarot", "Cards"), line.args)
        assertEquals("word  Tarot Cards", line.rest)
        assertEquals(DeskCommand.HELP, run("/HELP").command)
        assertEquals(DeskLine.Empty, DeskCommands.parse("   "))
        assertEquals(DeskLine.Empty, DeskCommands.parse(" / "))
    }

    @Test
    fun `an unknown word suggests the nearest, when it is near enough`() {
        assertEquals(DeskLine.Unknown("Pric", DeskCommand.PRICE), DeskCommands.parse("Pric BEL"))
        assertEquals(DeskCommand.ALERTS, (DeskCommands.parse("alrets") as DeskLine.Unknown).nearest)
        assertNull((DeskCommands.parse("xy") as DeskLine.Unknown).nearest)
        assertNull((DeskCommands.parse("zzzzzz") as DeskLine.Unknown).nearest)
    }

    @Test
    fun `orders are refused`() {
        for (word in listOf("buy", "SELL", "order", "approve", "reject", "amend")) {
            val line = DeskCommands.parse("$word BEL 10") as DeskLine.Refused
            assertTrue(line.message.startsWith("NewsForge cannot place"))
        }
        assertEquals(DeskLine.Refused("Mutual funds are on the Portfolio tab."), DeskCommands.parse("mf"))
        for (word in listOf("batch", "wf", "heatmap", "mc")) {
            assertEquals(DeskLine.Refused("Not built yet."), DeskCommands.parse(word))
        }
    }

    @Test
    fun `options split words from named figures`() {
        val options = DeskCommands.options(listOf("BEL", "Entry=1,234.5", "sl=₹404", "risk=ten", "qty=NaN"))
        assertEquals(listOf("BEL"), options.words)
        assertEquals(1234.5, options.number("entry")!!, 0.0)
        assertEquals(404.0, options.number("sl")!!, 0.0)
        assertNull(options.number("target"))
        assertThrows(DeskProblem::class.java) { options.number("risk") }
        assertThrows(DeskProblem::class.java) { options.number("qty") }
    }

    @Test
    fun `help lists only what can be answered`() {
        val available = setOf(DeskCommand.HELP, DeskCommand.PRICE)
        assertEquals("One stock: price\nThe app: help\nType `help price` for one command.", DeskCommands.help(available, null))
        assertEquals(
            "price SYM\nPrice, day range, VWAP side and volume.\nExample: price BEL\nAlso: quote, p",
            DeskCommands.help(available, "p"),
        )
        assertEquals("price SYM: Price, day range, VWAP side and volume.", DeskCommands.help(available, "one stock"))
        assertEquals("`val` is not ready yet.", DeskCommands.help(available, "val"))
        assertEquals("Unknown command \"pricee\". Did you mean `price`? Type `help` for the list.", DeskCommands.help(available, "pricee"))
    }

    @Test
    fun `a word that is command and topic shows both`() {
        val available = setOf(DeskCommand.HELP, DeskCommand.ALERT, DeskCommand.ALERTS)
        val help = DeskCommands.help(available, "alerts")
        assertTrue(help.startsWith("alerts [SYM]\n"))
        assertTrue(help.contains("\n\nalert SYM CONDITION"))
    }

    @Test
    fun `commas count only where they group thousands`() {
        assertEquals(123456.5, deskNumber("₹1,23,456.5")!!, 0.0)
        assertEquals(1234.0, deskNumber("1,234")!!, 0.0)
        assertNull(deskNumber("410,5"))
        assertNull(deskNumber("1,2,345"))
    }
}
