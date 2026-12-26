package com.abhinavxt.newsforge.core.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanEditTest {

    private fun value(text: String) = ScanDraft.operand(text)!!
    private fun saved(formula: String, bias: ScanSide = ScanSide.BULL, name: String = "Mine") = ScanRule(
        "custom:1", name, emptyList(), custom = true, formula = (Formula.parse(formula) as Formula.Parsed.Ok).query, bias = bias,
    )
    private fun coffeeCan() = ScanRule.SCREENS.first { it.name == "Coffee Can" }
    private fun ScanEdit.apply(c: ConditionEdit): ScanEdit =
        copy(draft = (c.apply(draft, c.check().condition!!) as ScanDraft.Edit.Done).draft)

    @Test
    fun everyValueTheListOffersOpensOnItsOwnPick() {
        for (value in ScanValues.all) {
            for (variant in value.variants) {
                for (count in variant.counts.ifEmpty { listOf(null) }) {
                    for (period in listOfNotNull(value.periods.firstOrNull(), value.defaultPeriod, value.periods.lastOrNull()).ifEmpty { listOf(null) }) {
                        val operand = value.operand(variant, count, period)
                        val choice = ScanValues.choice(operand)
                        assertNotNull("$operand", choice)
                        assertEquals(value.word, choice!!.value.word)
                        assertEquals(operand, choice.operand)
                    }
                }
            }
        }
    }

    @Test
    fun aParsedValueOpensOnItsPickAndOthersKeepTheirText() {
        fun picked(text: String) = ScanValues.choice(value(text))!!
        assertEquals(7, picked("avg(roce, 7)").count)
        assertEquals(LineFunction.AVERAGE, picked("avg(roce, 7)").variant.function)
        assertEquals(ValueStep.DAY, picked("ago(weekly(close), 3)").variant.countStep)
        assertEquals("sma", picked("1.02 * sma(50)").value.word)
        for (text in listOf("close - open", "streak(close > open)", "avwap(20260115)", "agree")) {
            assertNull(text, ScanValues.choice(value(text)))
        }
        assertNull(ScanValues.choice(Formula.Operand.Const(5.0)))
        val fixed = SideEdit.of(value("close - open"))
        assertNull(fixed.choice)
        assertEquals(value("close - open"), fixed.build().operand)
    }

    @Test
    fun numberFieldsSayWhatIsWrong() {
        val rsi = SideEdit.of(value("rsi(14)"))
        assertEquals("Enter a whole number for the length", rsi.copy(period = "").build().problem)
        assertEquals(value("rsi(9)"), rsi.copy(period = "9").build().operand)
        assertNotNull(rsi.copy(period = "9999").build().problem)
        val ago = SideEdit.of(value("ago(close, 1)"))
        assertEquals("Enter a whole number of 1 or more", ago.copy(count = "0").build().problem)
        assertEquals("Enter a number in “times”", ago.copy(times = "x").build().problem)
        assertEquals("Pick a value", SideEdit().build().problem)
    }

    @Test
    fun aCopyOfCoffeeCanTakesTwentyForFifteenByTappingAlone() {
        var edit = ScanEdit.copy(coffeeCan())
        assertFalse(edit.changed)
        assertNull(edit.id)
        val roe = edit.draft.rows!!.filterIsInstance<ScanDraft.Test>().first { "roe" == (ConditionEdit.of(it).left.value) }
        edit = edit.apply(ConditionEdit.of(roe).copy(number = "20"))
        assertTrue(edit.changed)
        assertTrue("roe > 20" in edit.draft.text)
        assertEquals("My Coffee Can", edit.rule!!.name)
        assertEquals(coffeeCan().formula!!.sort, edit.rule!!.formula!!.sort)
    }

    @Test
    fun aNewScanIsBuiltByTappingAndItsGroupIsTheOpposite() {
        var edit = ScanEdit.new()
        assertNull(edit.rule)
        val rsi = ConditionEdit(left = SideEdit.of(value("rsi(14)")), op = Formula.Op.LT, number = "30")
        edit = edit.apply(rsi)
        edit = edit.apply(
            ConditionEdit(left = SideEdit.of(value("close")), useNumber = false, right = SideEdit.of(value("sma(200)"))),
        )
        assertEquals("rsi(14) < 30 and close > sma(200)", edit.draft.text)
        edit = edit.apply(ConditionEdit(newGroup = true, left = SideEdit.of(value("pe")), op = Formula.Op.LT, number = "20"))
        val group = edit.draft.rows!!.last() as ScanDraft.Group
        assertTrue(group.any)
        assertEquals("My scan", edit.rule!!.name)
        assertEquals(ScanSide.BULL, edit.rule!!.side)
    }

    @Test
    fun anIncompleteOrRefusedConditionSaysWhichSide() {
        val empty = ConditionEdit().check()
        assertNull(empty.condition)
        assertEquals("Pick a value", empty.left)
        assertEquals("Enter a number", empty.right)
        assertEquals("That is not a number", ConditionEdit(number = "4,5").check().right)
        assertFalse(ConditionEdit(left = SideEdit.of(value("pe")), number = "1").canCross)
        assertTrue(ConditionEdit(left = SideEdit.of(value("rsi(14)")), number = "30").canCross)
    }

    @Test
    fun aRowTypedNumberFirstStaysSoWhileItsRightSideIsANumber() {
        val edit = ScanEdit.of(saved("40 < rsi(14)"))
        val row = edit.draft.rows!!.single() as ScanDraft.Test
        assertEquals("45 < rsi(14)", edit.apply(ConditionEdit.of(row).copy(number = "45")).draft.text)
        val against = ConditionEdit.of(row).copy(useNumber = false, right = SideEdit.of(value("mfi(14)")))
        assertEquals("rsi(14) > mfi(14)", edit.apply(against).draft.text)
    }

    @Test
    fun onlyAChangeToTheConditionsStartsTheRecordAgain() {
        val opened = ScanEdit.of(saved("rsi(14)<30"))
        assertFalse(opened.changed)
        assertFalse(opened.restartsRecord)
        val renamed = opened.copy(name = "Other")
        assertTrue(renamed.changed)
        assertFalse(renamed.restartsRecord)
        assertTrue(opened.copy(draft = opened.draft.withText("rsi(14) < 25")).restartsRecord)
        assertTrue(opened.copy(bias = ScanSide.BEAR).restartsRecord)
    }

    @Test
    fun aLongFormulaIsRefusedAndNeverCut() {
        val long = List(40) { "close > $it" }.joinToString(" and ")
        val edit = ScanEdit.new().let { it.copy(draft = it.draft.withText(long)) }
        assertEquals(long, edit.draft.text)
        assertTrue("limit is 400" in edit.problem!!)
        assertNull(edit.rule)
    }

    @Test
    fun anUnreadableScanKeepsItsTextAndSaysWhy() {
        val rule = ScanRule("custom:2", "Old", emptyList(), custom = true, unreadable = "wat > 1")
        val edit = ScanEdit.of(rule)
        assertEquals("wat > 1", edit.draft.text)
        assertNull(edit.draft.rows)
        assertNotNull(edit.problem)
        assertNull(edit.rule)
    }

    @Test
    fun savedStateBringsBackTheEditAndTheConditionBeingTyped() {
        var edit = ScanEdit.copy(coffeeCan()).copy(name = "Half|done\nname", steps = listOf(Scan.NR4))
        edit = edit.copy(draft = edit.draft.withText(edit.draft.text + " and "))
        val back = ScanEdit.restore(edit.save())
        assertEquals(edit.name, back.name)
        assertEquals(edit.draft.text, back.draft.text)
        assertEquals(edit.steps, back.steps)
        assertEquals(edit.changed, back.changed)
        val half = ConditionEdit(row = 3, left = SideEdit.of(value("rsi(14)")).copy(period = ""), number = "-", newGroup = true)
        assertEquals(half, ConditionEdit.restore(half.save()))
    }
}
