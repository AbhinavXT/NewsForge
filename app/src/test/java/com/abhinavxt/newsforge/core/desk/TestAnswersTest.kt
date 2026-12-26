package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.plan.StrategyTrades
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.strategy.Batch
import com.abhinavxt.newsforge.core.strategy.Exits
import com.abhinavxt.newsforge.core.strategy.Heatmap
import com.abhinavxt.newsforge.core.strategy.MonteCarlo
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.WalkForward
import com.abhinavxt.newsforge.core.strategy.Watched
import com.abhinavxt.newsforge.ui.strategy.LabRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class TestAnswersTest {

    private val bars = List(496) {
        val c = 100 + 12 * sin(it / 9.0) + it * 0.05
        Candle(1_700_000_000_000L + it * 86_400_000L, c, c + 1, c - 1, c, 1000.0)
    }

    private fun args(line: String) = line.split(' ')
    private fun ask(line: String, command: DeskCommand = DeskCommand.WF) = TestAnswers.ask(args(line), command)

    @Test
    fun `strategies, stocks and settings are told apart`() {
        assertEquals(Strategy.SMA_CROSS, ask("sma cross").strategy)
        assertEquals(Strategy.SMA_CROSS, ask("sma_cross").strategy)
        assertEquals(Strategy.PULLBACK, ask("pullback").strategy)
        assertEquals(Strategy.ST_ADX, ask("supertrend + adx").strategy)
        assertEquals(Strategy.SUPERTREND, ask("supertrend").strategy)
        assertEquals(listOf(10.0, 30.0), ask("sma cross fast=10 slow=30").params)
        assertEquals(20.0, ask("rsi dip buy_below=20").params[1], 0.0)
        for (bad in listOf("macd", "nothing", "sma cross speed=1", "sma cross fast=1.5", "sma cross fast=90", "sma cross fast=5,10")) {
            assertThrows(bad, DeskProblem::class.java) { ask(bad) }
        }
        val batch = TestAnswers.batchAsk(args("supertrend BEL HAL"))
        assertEquals(Strategy.SUPERTREND, batch.rule.strategy)
        assertEquals(listOf("BEL", "HAL"), batch.stocks)
        assertEquals(listOf("held"), TestAnswers.batchAsk(args("ema cross Held fast=9")).stocks)
        assertThrows(DeskProblem::class.java) { TestAnswers.batchAsk(args("supertrend held BEL")) }
        assertThrows(DeskProblem::class.java) { TestAnswers.batchAsk(emptyList()) }
    }

    @Test
    fun `heatmap settings can be several values, and need two settings`() {
        val h = ask("sma cross fast=10:30:10 slow=60", DeskCommand.HEATMAP)
        assertEquals(listOf(listOf(10.0, 20.0, 30.0), null), h.axes)
        assertEquals(listOf(20.0, 60.0), h.params)
        assertThrows(DeskProblem::class.java) { ask("momentum", DeskCommand.HEATMAP) }
    }

    @Test
    fun `batch leads with the middle stock and says what was skipped`() {
        val rule = ask("sma cross fast=5 slow=20")
        val series = (1..7).associate { "S$it" to bars.drop(it) } + ("GONE" to emptyList())
        val result = Batch.run(series, Exits(), { rule.strategy.positions(it, rule.params) })
        val text = TestAnswers.batch(rule.title, "followed", result, leftOut = 0).text
        val lines = text.lines()
        assertEquals("SMA cross (5, 20) on 7 followed stocks", lines[0])
        assertTrue(lines[1], lines[1].startsWith("Middle stock ") && "Made money on" in lines[1])
        assertTrue(text, "and 2 more" in lines)
        assertTrue(text, "Skipped 1, no price history: GONE." in lines)
        assertTrue(text, lines.last().startsWith("Up to two years each, 16 Nov 23 to 24 Mar 25."))
        assertTrue("less history" !in text)
        val cut = Batch.run(series, Exits(), { rule.strategy.positions(it, rule.params) }, short = setOf("S1", "S2", "GONE"))
        val told = TestAnswers.batch(rule.title, "followed", cut, leftOut = 0).text
        assertTrue(told, "2 stocks were tested on less history, as part of it could not be read." in told)
        val partial = TestAnswers.batch(rule.title, "followed", result, leftOut = 0, unread = 4).text
        assertTrue(partial, partial.startsWith("Time limit reached: 8 of 12 read."))
    }

    @Test
    fun `too little to go on gives a reason`() {
        val rule = ask("sma cross")
        assertTrue("needs 310" in TestAnswers.walk("BEL", rule, bars.take(200), null).text)
        assertTrue("made no trade" in TestAnswers.walk("BEL", rule, bars.take(400), null).text)
        assertTrue("needs ${MonteCarlo.MIN_TRADES}" in TestAnswers.shuffled("BEL", rule, bars, 1, null).text)
        assertTrue("could be read" in TestAnswers.shortHistory("BEL", 0)!!.text)
        val none = Batch.run(mapOf("A" to emptyList()), Exits(), { BooleanArray(it.size) })
        assertTrue("could be tested" in TestAnswers.batch(rule.title, "held", none, 0).text)
    }

    /** The tester runs these three itself, from its boxes as they start; the Desk must get the same from the same bars. */
    @Test
    fun `the Desk and the tester agree`() {
        val rule = ask("sma cross fast=5 slow=20")
        val exits = StrategyTrades.tester(StrategyTrades.TESTER_FIELDS)
        assertEquals(exits, StrategyTrades.TESTER)
        val watched = Watched(rule.strategy, rule.params)
        val test = LabRule(watched).run(bars, exits)!!
        assertEquals(
            TestAnswers.shuffled("BEL", rule, bars, test.closed.size, MonteCarlo.run(test.closed.map { it.accountPercent })),
            TestAnswers.shuffledOn("BEL", rule, bars),
        )
        assertEquals(TestAnswers.walk("BEL", rule, bars, WalkForward.run(bars, watched.strategy, watched.params, exits)), TestAnswers.walkOn("BEL", rule, bars))
        assertEquals(TestAnswers.heatmap("BEL", rule, bars, Heatmap.run(bars, watched.strategy, watched.params, exits)!!), TestAnswers.heatmapOn("BEL", rule, bars))
    }

    @Test
    fun `a followed list with an unfollowed holding in it is private`() {
        val followed = setOf("BEL")
        assertTrue(TestAnswers.namesHoldings(listOf("BEL", "HAL"), held = setOf("HAL"), followed = followed))
        assertFalse(TestAnswers.namesHoldings(listOf("BEL", "HAL"), held = setOf("BEL"), followed = followed))
        assertFalse(TestAnswers.namesHoldings(listOf("BEL"), held = emptySet(), followed = followed))
    }

    @Test
    fun `help names every strategy and setting as it can be typed`() {
        for (command in TestAnswers.COMMANDS) {
            val help = DeskCommands.help(TestAnswers.COMMANDS, command.word)
            val listed = help.substringAfter("Strategies (settings): ").removeSuffix(".").split("; ")
            for (entry in listed) {
                val name = entry.substringBefore(" (")
                val settings = entry.substringAfter(" (").removeSuffix(")").split(", ")
                val typed = "$name " + settings.joinToString(" ") { "$it=" }
                val strategy = ask(name, command).strategy
                assertEquals(typed, settings.size, strategy.params.size)
                ask("$name " + settings.zip(strategy.defaults).joinToString(" ") { (k, v) -> "$k=${v.toString().removeSuffix(".0")}" }, command)
            }
            assertEquals(Strategy.entries.count { command != DeskCommand.HEATMAP || it.params.size >= 2 }, listed.size)
        }
    }

    @Test
    fun `one of a thing is said in the singular`() {
        val rule = ask("sma cross fast=5 slow=20")
        val result = Batch.run(mapOf("A" to bars), Exits(), { rule.strategy.positions(it, rule.params) })
        val text = TestAnswers.batch(rule.title, "held", result, leftOut = 1).text
        assertTrue(text, "on 1 held stock\n" in text && "Only 1 stock with trades" in text && "1 more was left out" in text)
        assertTrue("only 1 day of" in TestAnswers.shortHistory("BEL", 1)!!.text)
    }

    @Test
    fun `a setting nothing can reach is said plainly`() {
        val rule = ask("supertrend factor=1000000", DeskCommand.HEATMAP)
        val batch = Batch.run(mapOf("A" to bars), Exits(), { rule.strategy.positions(it, rule.params) })
        for (text in listOf(TestAnswers.shuffledOn("BEL", rule, bars).text, TestAnswers.batch(rule.title, "typed", batch, 0).text)) {
            assertTrue(text, "completed a trade with this setting" in text || "completed no trade with this setting" in text)
        }
        val grid = TestAnswers.heatmapOn("BEL", rule, bars).text
        assertTrue(grid, "completed no trade with these settings" in grid)
    }

    @Test
    fun `answers from a run`() {
        val rule = ask("sma cross fast=5 slow=20")
        val walk = TestAnswers.walk("BEL", rule, bars, WalkForward.run(bars, rule.strategy, rule.params, Exits())).text
        assertTrue(walk, walk.startsWith("BEL, SMA cross, 15 Nov 23 to 24 Mar 25: 4 windows"))
        assertTrue(walk, "trained" in walk && "unseen" in walk)

        val heat = Heatmap.run(bars, rule.strategy, rule.params, Exits())!!
        val text = TestAnswers.heatmap("BEL", rule, bars, heat).text
        val lines = text.lines()
        assertTrue(lines[1], lines[1].startsWith("Yours (5, 20): "))
        // The Desk tells the grid from the words by these two blank lines.
        assertEquals(3, text.split("\n\n").size)
        val grid = text.split("\n\n")[1].lines()
        // The Desk cuts each line here: the row's setting on one side, its figures on the other.
        val labels = TestAnswers.labelWidth(grid)
        assertEquals(heat.ys.map { it.toInt().toString() }, grid.drop(1).map { it.take(labels).trim() })
        assertTrue(grid.first().take(labels).isBlank())
        assertEquals(heat.ys.size + 1, grid.size)
        // Narrow enough for a phone in the monospaced face the Desk uses for it.
        assertTrue(grid.joinToString("\n"), grid.all { it.length <= 40 })
        assertEquals(1, grid.sumOf { row -> row.count { it == '*' } })

        val pairs = Heatmap.run(bars, rule.strategy, rule.params, Exits(), listOf(5.0, 40.0), listOf(20.0, 30.0))!!
        val marked = TestAnswers.heatmap("BEL", rule, bars, pairs).text.split("\n\n")
        assertTrue(marked[1], marked[1].lines()[1].trimEnd().endsWith("x"))
        assertTrue(marked[2], "x not a valid pair" in marked[2])

        val mc = TestAnswers.shuffled("BEL", rule, bars, 12, MonteCarlo.run(List(8) { 5.0 } + List(4) { -6.0 })).text
        assertTrue(mc, "Bad case, 1 in 20: a fall of " in mc && "Chance of ending with a loss" in mc)
    }
}
