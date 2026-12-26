package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.scan.ScanDraft.Edit
import com.abhinavxt.newsforge.core.scan.ScanDraft.Group
import com.abhinavxt.newsforge.core.scan.ScanDraft.Locked
import com.abhinavxt.newsforge.core.scan.ScanDraft.Place
import com.abhinavxt.newsforge.core.scan.ScanDraft.Row
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanDraftTest {

    private fun query(text: String) = (Formula.parse(text) as Formula.Parsed.Ok).query
    private fun condition(text: String) = query(text).conditions.single()
    private fun value(text: String) = condition("$text > 0").left
    private fun Edit.done() = (this as? Edit.Done)?.draft ?: error((this as Edit.Refused).reason)
    private fun Edit.refusal() = (this as Edit.Refused).reason
    private fun draft(text: String) = ScanDraft.of(text)
    private fun ScanDraft.id(i: Int) = rows!![i].id
    private fun ScanDraft.test(i: Int) = rows!![i] as ScanDraft.Test

    private fun flat(rows: List<Row>): List<Row> = rows.flatMap { if (it is Group) listOf<Row>(it) + it.rows else listOf(it) }

    /** Rows rewritten by an edit that changes nothing must be the formula again. */
    private fun rewritten(d: ScanDraft): String = d.setTop(12345).done().setTop(d.top).done().text

    private fun roundTrips(text: String) {
        val d = draft(text)
        assertNotNull(text, d.rows)
        assertEquals(text, d.text)
        assertEquals(text, Formula.format(query(text)), rewritten(d))
        val back = ScanDraft.restore(d.encode())
        assertEquals(text, back.text)
        assertEquals(text, d.rows, back.rows)
        assertEquals(text, rewritten(d), rewritten(back))
    }

    @Test
    fun everyKnownFormulaRoundTrips() {
        val documented = listOf(
            "rsi(14) < 30 and close > sma(200)",
            "close crosses above high(20) and volratio(20) > 2",
            "ret(5) > 8 and from52h > -5",
            "close > 1.02 * ema(21)",
            "(rsi(2) < 10 or close < bblower(20)) and not pe > 40 sort by rs top 10",
            "weekly(rsi(14)) > 55",
            "within(5, rsi(14) crosses above 30) and close > 1.1 * ago(close, 20)",
            "40 < rsi(14) < 60 and streak(close > open) >= 3",
            "(dayhigh - daylow) / close * 100 > 3 and volume > 2 * avg(volume, 50)",
        )
        val ready = (ScanRule.SCREENS + ScanRule.MOVES).map { Formula.format(it.formula!!) }
        val printing = javaClass.getResource("/scan/formula_printing.tsv")!!.readText().lines()
            .filter { it.isNotEmpty() }.flatMap { it.split('\t') }
        val words = Formula.COMPANY_HELP.flatMap { it.second }.map { it.example }
        (documented + ready + printing + words + Formula.EXAMPLES.map { it.second } + IndicatorAlerts.PRESETS.map { it.second })
            .forEach(::roundTrips)
    }

    @Test
    fun randomNestedQueriesRoundTrip() {
        val random = java.util.Random(11)
        val leaves = listOf(
            "close > 1", "40 < rsi(14)", "20 < rsi(14) < 30", "close crosses above 1.02 * ema(21)", "pe < -2.5",
            "close > 1.0E-4 * volume", "-1 * close < -1.0E-4", "streak(close > open or gap > 1) >= 3",
            "close - (open - 1) > 100 / 4", "avg(roce, 7) > 20",
        )
        fun tree(depth: Int): String {
            if (depth == 0 || random.nextInt(3) == 0) return leaves[random.nextInt(leaves.size)]
            return when (random.nextInt(6)) {
                0 -> "not (${tree(depth - 1)})"
                1 -> "within(3, close > ${random.nextInt(9)} or (${tree(0).takeUnless { "pe " in it || "roce" in it } ?: "close > 2"}))"
                2, 3 -> "(${tree(depth - 1)}) and (${tree(depth - 1)})"
                else -> "(${tree(depth - 1)}) or (${tree(depth - 1)})"
            }
        }
        repeat(3000) {
            val sort = if (random.nextBoolean()) "" else " sort by rs asc top ${1 + random.nextInt(9)}"
            roundTrips(tree(4) + sort)
        }
    }

    @Test
    fun rowsFollowTheFormula() {
        val d = draft("40 < rsi < 60 and (close > sma(50) or not pe > 40 or (gap > 1 and change > 2)) and within(3, gap > 2)")
        assertFalse(d.any)
        val rows = d.rows!!
        assertEquals(4, rows.size)
        val group = rows[2] as Group
        assertTrue(group.any)
        assertEquals("not pe > 40", (group.rows[1] as Locked).text)
        assertEquals("gap > 1 and change > 2", (group.rows[2] as Locked).text)
        assertEquals("within(3, gap > 2)", (rows[3] as Locked).text)
        assertEquals(flat(rows).size, flat(rows).map { it.id }.toSet().size)
        assertTrue(draft("close > 1 and volume > 1 or gap > 1").let { it.any && (it.rows!![0] as Group).any.not() })
    }

    @Test
    fun aNumberWrittenFirstIsShownSecondAndKeepsItsOrder() {
        var d = draft("40 < rsi(14)")
        val row = d.test(0)
        assertEquals(value("rsi"), row.left.operand)
        assertEquals(Formula.Op.GT, row.op)
        assertEquals(40.0, row.right.number!!, 0.0)
        d = d.setNumber(row.id, 45.0).done()
        assertEquals("45 < rsi(14)", d.text)
        d = d.setOp(row.id, Formula.Op.LE).done()
        assertEquals("45 >= rsi(14)", d.text)
        d = d.setValue(row.id, Place.LEFT, value("mfi")).done()
        assertEquals("45 >= mfi(14)", d.text)
        assertEquals("45 crosses below mfi(14)", d.setOp(row.id, Formula.Op.CROSS_ABOVE).done().text)
    }

    @Test
    fun openingAndSwitchingChangeNothingAndTheFirstEditWritesTheStandardForm() {
        val typed = "PRICE  < ₹1,699 &&\nrsi < 30"
        val d = draft(typed)
        assertEquals(typed, d.text)
        assertSame(d, d.withText(typed))
        assertEquals(typed, d.setOp(d.id(0), Formula.Op.LT).done().text)
        assertEquals(typed, ScanDraft.restore(d.encode()).text)
        assertEquals("close <= 1699 and rsi(14) < 30", d.setOp(d.id(0), Formula.Op.LE).done().text)
    }

    @Test
    fun textThatDoesNotParseStaysWithItsError() {
        val d = draft("close >\n\nand")
        assertNull(d.rows)
        assertNull(d.query)
        assertEquals((Formula.parse("close >\n\nand") as Formula.Parsed.Error).message, d.error)
        assertEquals("close >\n\nand", ScanDraft.restore(d.encode()).text)
        val c = condition("close > 1")
        listOf(d.add(c), d.addGroup(true, c), d.replace(1, c), d.setAny(true), d.setSort(null), d.setTop(1), d.setOp(1, Formula.Op.GT))
            .forEach { assertEquals("This formula can only be edited as text", it.refusal()) }
        assertNotNull(d.withText("close > 1").rows)
    }

    @Test
    fun anEditLeavesEveryOtherRowAsItWas() {
        val d = draft("40 < rsi(14) and (close > 1.0E-4 * volume or pe < -2.5) and not gap > 1.5 and close - open > 0 sort by rs top 5")
        val texts = { x: ScanDraft -> flat(x.rows!!).filterNot { it is Group }.associate { it.id to x.sentence(it) { o -> Formula.format(o) } } }
        for (row in flat(d.rows!!).filterIsInstance<ScanDraft.Test>()) {
            val edited = d.setOp(row.id, if (row.op == Formula.Op.GE) Formula.Op.LE else Formula.Op.GE).done()
            assertEquals(texts(d) - row.id, texts(edited) - row.id)
            assertEquals(texts(d).keys, texts(edited).keys)
            val expected = d.text.replace(Formula.format(row.written), Formula.format((flat(edited.rows!!).first { it.id == row.id } as ScanDraft.Test).written))
            assertEquals(expected, edited.text)
        }
    }

    @Test
    fun rowsAreAddedReplacedAndRemoved() {
        var d = draft("")
        assertEquals(emptyList<Row>(), d.rows)
        d = d.add(condition("close > 1")).done()
        d = d.addGroup(true, condition("rsi < 30")).done()
        val group = d.id(1)
        d = d.add(condition("gap > 2"), group).done()
        assertEquals("close > 1 and (rsi(14) < 30 or gap > 2)", d.text)
        d = d.add(condition("volume > 5")).done()
        val first = d.id(0)
        d = d.replace(first, condition("close > 2")).done()
        assertEquals(first, d.id(0))
        assertEquals("close > 2 and (rsi(14) < 30 or gap > 2) and volume > 5", d.text)
        val members = (d.rows!![1] as Group).rows
        d = d.replace(members[1].id, condition("gap > 3")).done()
        assertEquals("close > 2 and (rsi(14) < 30 or gap > 3) and volume > 5", d.text)
        d = d.remove(members[0].id).done()
        assertEquals("close > 2 and gap > 3 and volume > 5", d.text)
        assertEquals("a group of one is still a group after saving", d.rows, ScanDraft.restore(d.encode()).rows)
        d = d.remove(members[1].id).done()
        assertEquals("close > 2 and volume > 5", d.text)
        assertEquals(2, d.rows!!.size)
        d.rows!!.forEach { d = d.remove(it.id).done() }
        assertEquals("", d.text)
        assertNull(d.query)
    }

    @Test
    fun allAndAnySwitchAndBracketsStayWhereTheyMix() {
        var d = draft("close > 1 and (gap > 1 or change > 1)")
        val group = d.id(1)
        assertEquals("close > 1 and gap > 1 and change > 1", d.setAny(false, group).done().text)
        d = d.setAny(true).done()
        assertEquals("close > 1 or gap > 1 or change > 1", d.text)
        // The group is still there to be switched back.
        d = d.setAny(false).done()
        assertEquals("close > 1 and (gap > 1 or change > 1)", d.text)
        d = d.setAny(true).done().setAny(false, group).done()
        assertEquals("close > 1 or gap > 1 and change > 1", d.text)
        assertEquals(d.rows, ScanDraft.restore(d.encode()).rows)
    }

    @Test
    fun valuesFactorsAndSortAreChanged() {
        var d = draft("close > 1.02 * ema(21)")
        val id = d.id(0)
        d = d.setValue(id, Place.RIGHT, value("sma(50)")).done()
        assertEquals("close > 1.02 * sma(50)", d.text)
        d = d.setFactor(id, Place.RIGHT, 0.98).done().setFactor(id, Place.LEFT, -2.0).done()
        assertEquals("-2 * close > 0.98 * sma(50)", d.text)
        d = d.setFactor(id, Place.LEFT, 1.0).done().setNumber(id, -1.0E-4).done()
        assertEquals("close > -1.0E-4", d.text)
        d = d.setSort(value("pe"), ascending = true).done().setTop(10).done()
        assertEquals("close > -1.0E-4 sort by pe asc top 10", d.text)
        assertEquals("close > -1.0E-4", d.setSort(null).done().setTop(null).done().text)
        assertEquals("close > 12.5", d.setNumber(id, 12.5).done().setSort(null).done().setTop(null).done().text)
    }

    @Test
    fun impossibleEditsAreRefusedWithTheParsersReason() {
        val d = draft("pe > 10 and close - open > 2 * avg(volume, 5) and streak(gap > 0) > 2 and close > 5")
        val (pe, maths, streak, close) = d.rows!!.map { it.id }
        assertFalse(d.test(0).canCross)
        assertTrue(d.test(3).canCross)
        assertEquals("only a price value can cross", d.setOp(pe, Formula.Op.CROSS_ABOVE).refusal())
        assertTrue(d.setValue(close, Place.RIGHT, value("delivery")).done().setOp(close, Formula.Op.CROSS_ABOVE).refusal().contains("today only"))
        assertEquals("one side needs a value such as price or rsi(14)", d.add(Formula.Condition(Formula.Operand.Const(1.0), Formula.Op.GT, Formula.Operand.Const(2.0))).refusal())
        assertTrue(d.setValue(close, Place.LEFT, Formula.Operand.Of(Formula.Series.SMA, 999)).refusal().contains("period"))
        val asText = "This value can only be changed as text"
        assertEquals(asText, d.setValue(maths, Place.LEFT, value("close")).refusal())
        assertEquals(asText, d.setNumber(maths, 1.0).refusal())
        assertEquals(asText, d.setFactor(streak, Place.LEFT, 2.0).refusal())
        assertEquals(asText, d.setFactor(close, Place.RIGHT, 2.0).refusal())
        assertFalse(d.test(1).left.editable)
        assertEquals("streak(gap > 0) > 3", d.setNumber(streak, 3.0).done().test(2).let { Formula.format(it.written) })
        assertEquals("That is not a number", d.setNumber(close, Double.NaN).refusal())
        assertEquals("That is not a number", d.setFactor(close, Place.LEFT, Double.POSITIVE_INFINITY).refusal())
        assertEquals("Sort by a value, not a number", d.setSort(Formula.Operand.Const(2.0)).refusal())
        assertEquals("“top” needs at least 1", d.setTop(0).refusal())
        val gone = "That row is no longer there"
        listOf(d.remove(99), d.replace(99, condition("gap > 1")), d.setOp(99, Formula.Op.GT), d.add(condition("gap > 1"), 99), d.setAny(true, pe))
            .forEach { assertEquals(gone, it.refusal()) }
    }

    @Test
    fun eachRowReadsAsOneSentence() {
        val names = { o: Formula.Operand -> Formula.format(o).uppercase() }
        val d = draft("40 < rsi and close >= 1.02 * ema(21) and (gap > 1 or not pe > 4) and close - open > 0")
        assertEquals(
            listOf(
                "RSI(14) above 40",
                "CLOSE at least 1.02 times EMA(21)",
                "Any of: GAP above 1%; Advanced condition, edit as text: not pe > 4",
                "close - open above 0",
            ),
            d.rows!!.map { d.sentence(it, names) },
        )
    }
}
