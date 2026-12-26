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
        val long = List(400) { "close > $it" }.joinToString(" and ")
        val edit = ScanEdit.new().let { it.copy(draft = it.draft.withText(long)) }
        assertEquals(long, edit.draft.text)
        assertTrue("limit is ${ScanEdit.MAX_FORMULA}" in edit.problem!!)
        assertNull(edit.rule)
    }

    @Test
    fun aFormulaAcceptedWhenTypedCanBeSavedAgainSpacedOut() {
        // 396 characters as typed, which the builder stored longer.
        val typed = List(36) { "rsi>${10 + it}" }.joinToString(" and ")
        assertTrue(typed.length <= 400)
        val stored = ScanEdit.of(saved(typed))
        assertTrue(stored.draft.text.length > 400)
        assertNull(stored.problem)
        assertNotNull(stored.rule)
    }

    @Test
    fun tappingNeverMakesAFormulaThatCannotBeSaved() {
        var edit = ScanEdit.new()
        val condition = ConditionEdit(left = SideEdit.of(value("sma(200)")), useNumber = false, right = SideEdit.of(value("ema(200)")))
        var refused: String? = null
        for (i in 1..1000) {
            when (val result = condition.apply(edit.draft, condition.check().condition!!)) {
                is ScanDraft.Edit.Done -> edit = edit.copy(draft = result.draft)
                is ScanDraft.Edit.Refused -> { refused = result.reason; break }
            }
        }
        assertNotNull(refused)
        assertNull(edit.problem)
        assertNotNull(edit.rule)
    }

    private fun SideEdit.variant(step: ValueStep, function: LineFunction) = choice!!.value.variants.first { it.step == step && it.function == function }
    private fun SideEdit.tap(step: ValueStep, function: LineFunction) = pick(variant(step, function))

    @Test
    fun aTypedLengthStaysThroughEveryOtherTap() {
        val typed = SideEdit.of(value("sma(20)")).copy(period = "200", times = "1.5")
        assertEquals(value("1.5 * weekly(sma(200))"), typed.tap(ValueStep.WEEK, LineFunction.VALUE).build().operand)
        assertEquals("200", typed.tap(ValueStep.DAY, LineFunction.AGO).period)
        assertEquals("200", typed.tap(ValueStep.DAY, LineFunction.AVERAGE).period)
        assertEquals("200", typed.with(value("ema(20)")).period)
        // Kept through a value without a length, and back.
        assertEquals("200", typed.with(value("close")).with(value("sma(20)")).period)
        // A length the search asked for is its own pick.
        assertEquals("50", SideEdit.of(value("sma(20)")).with(value("ema(50)")).period)
        assertEquals("200", SideEdit.of(value("sma(200)")).with(value("ema(20)")).period)
        // Half typed, it stays with its error.
        val blank = typed.copy(period = "").tap(ValueStep.WEEK, LineFunction.VALUE)
        assertEquals("", blank.period)
        assertEquals("Enter a whole number for the length", blank.build().problem)
    }

    @Test
    fun aTypedCountStaysAndAnUntouchedOneFollowsTheFigure() {
        val ago = SideEdit.of(value("ago(close, 1)"))
        assertEquals("20", ago.tap(ValueStep.DAY, LineFunction.AVERAGE).count)
        assertEquals("20", ago.tap(ValueStep.DAY, LineFunction.VALUE).tap(ValueStep.DAY, LineFunction.AVERAGE).count)
        val typed = ago.copy(count = "7")
        assertEquals("7", typed.tap(ValueStep.WEEK, LineFunction.AGO).count)
        assertEquals("7", typed.tap(ValueStep.DAY, LineFunction.VALUE).tap(ValueStep.DAY, LineFunction.AGO).count)
        assertEquals("7", typed.tap(ValueStep.DAY, LineFunction.AVERAGE).count)
        for (bad in listOf("0", "")) {
            val kept = ago.copy(count = bad).tap(ValueStep.WEEK, LineFunction.AGO)
            assertEquals(bad, kept.count)
            assertEquals("Enter a whole number of 1 or more", kept.build().problem)
        }
    }

    @Test
    fun timesIsNeverDroppedSilently() {
        val typed = SideEdit.of(value("volavg(20)")).copy(times = "1.5")
        for (side in listOf(typed.tap(ValueStep.DAY, LineFunction.AVERAGE), typed.copy(times = "x").tap(ValueStep.DAY, LineFunction.AVERAGE))) {
            assertNull(side.build().operand)
            assertTrue(side.build().problem!!, "“times”" in side.build().problem!!)
            assertTrue(side.showsTimes)
        }
        val fixed = typed.tap(ValueStep.DAY, LineFunction.AVERAGE).copy(times = "1")
        assertNotNull(fixed.build().operand)
        assertFalse(fixed.showsTimes)
    }

    @Test
    fun timesShowsForEveryValueThatTakesOne() {
        for (text in listOf("close", "pe", "quarterly(sales)", "1.5 * volavg(20)")) assertTrue(text, SideEdit.of(value(text)).showsTimes)
        assertFalse(SideEdit.of(value("avg(close, 20)")).showsTimes)
    }

    @Test
    fun anExampleCanBeTakenBack() {
        val before = ScanEdit.of(saved("rsi(14) < 25"))
        val after = before.withExample("Dips", "close > sma(200)")
        assertEquals("Mine", after.name)
        assertEquals(before.draft.text, after.undoExample(before, after).draft.text)
        val renamed = after.copy(name = "Kept").undoExample(before, after)
        assertEquals("Kept" to "rsi(14) < 25", renamed.name to renamed.draft.text)
        val typedOn = after.copy(draft = after.draft.withText("close > 1"))
        assertEquals("close > 1", typedOn.undoExample(before, after).draft.text)
        val new = ScanEdit.new().let { it.copy(draft = it.draft.withText("pe < 1")) }
        val named = new.withExample("Dips", "close > 1")
        assertEquals("" to "pe < 1", named.undoExample(new, named).let { it.name to it.draft.text })
    }

    private val use = AlertUse(morning = true, close = true, live = true, paper = true, alerts = true, index = "Nifty 50")

    @Test
    fun theNoteSaysWhenAndForWhichStocksAScanAlerts() {
        val note = scanAlertNote(saved("rsi(14) < 30"), use)
        for (part in listOf("08:30 and 17:00 summaries", "followed stocks and Nifty 50", "followed stocks only", "every 10 minutes", "about every 15", "paper traded", "Change this")) {
            assertTrue("$part in $note", part in note)
        }
        assertFalse(note, NO_LIVE_ALERTS in note)
        val followed = scanAlertNote(saved("rsi(14) < 30", ScanSide.BEAR), use.copy(index = null, close = false, alerts = false), where = false)
        assertTrue(followed, "08:30 summary covers followed stocks." in followed)
        assertTrue(followed, "Alerts are off" in followed)
        assertFalse(followed, "paper" in followed || "Change this" in followed || "Nifty" in followed)
        val none = scanAlertNote(saved("rsi(14) < 30"), AlertUse(false, false, false, false, true, null))
        assertTrue(none, none.startsWith("No summary, live alert or paper trade uses this scan"))
        // With the reader's own entry alert on, the note must not say that nothing rings, nor say "off" twice.
        val entry = scanAlertNote(saved("rsi(14) < 30"), AlertUse(false, false, false, false, false, null, entry = true))
        assertTrue(entry, entry.startsWith("No summary or paper trade uses this scan") && "Alerts are off" !in entry)
    }

    @Test
    fun withItsOwnAlertOnOnlyThatAlertsLineStandsAtTheSwitch() {
        val scans = listOf(saved("rsi(14) < 30"), saved("resultsin <= 7"), saved("roe > 20").copy(custom = false))
        for (rule in scans) {
            assertNotNull(rule.name, noteAtSwitch(rule, use))
            assertNull(rule.name, noteAtSwitch(rule, use.copy(entry = true)))
        }
    }

    @Test
    fun withAllNseStocksTheSummariesCoverThemAndLiveAlertsDoNot() {
        val note = scanAlertNote(saved("rsi(14) < 30"), use.copy(index = null, wholeMarket = true))
        assertTrue(note, "08:30 and 17:00 summaries cover all NSE stocks." in note)
        assertTrue(note, "Live scan alerts, for followed stocks only," in note)
        assertTrue(note, "paper traded where the stock's own price history is on this phone" in note)
    }

    @Test
    fun aScanOnAccountsIsNeverPromisedLiveAlerts() {
        val note = scanAlertNote(saved("roe > 20"), use)
        assertTrue(note, NO_LIVE_ALERTS in note)
        assertFalse(note, "every 10" in note)
    }

    @Test
    fun aSearchedResultSetsWhatItsNameSays() {
        val sma = SideEdit.of(value("sma(20)")).copy(period = "200", times = "2")
        val rsi = sma.with(value("rsi(14)"), named = true)
        assertEquals("14" to "2", rsi.period to rsi.times)
        val roce = SideEdit.of(value("avg(roe, 3)")).copy(count = "50").with(value("avg(roce, 5)"), named = true)
        assertEquals("5", roce.count)
        // A result whose name has no number says nothing about it.
        assertEquals("200", sma.with(value("close"), named = true).period)
        // The browse list shows no number, so what was typed stays.
        assertEquals("200", sma.with(value("rsi(14)")).period)
    }

    @Test
    fun aFormulaTooLongOnceWrittenOutIsRefusedBeforeItIsSaved() {
        val typed = List(300) { "rsi>$it" }.joinToString(" and ")
        assertTrue(typed.length <= ScanEdit.MAX_FORMULA)
        val edit = ScanEdit.new().let { it.copy(draft = it.draft.withText(typed)) }
        assertTrue(edit.problem, edit.problem.orEmpty().startsWith("Written out in full"))
        assertNull(edit.rule)
    }

    @Test
    fun betaHasNoUnit() {
        val draft = ScanDraft.of("beta(240) > 1")
        assertEquals("Beta (240 days) above 1", draft.sentence(draft.rows!!.single(), ScanValues::name))
    }

    @Test
    fun aGroupIsNamedInPlainWords() {
        assertEquals("Condition", ConditionEdit().title)
        assertEquals("First condition in the group", ConditionEdit(newGroup = true).title)
        assertEquals("Condition in the group", ConditionEdit(group = 3).title)
        assertEquals("Any of these must be true", groupTitle(true))
        assertEquals("All of these must be true", groupTitle(false))
    }

    @Test
    fun rowsSayTheUnit() {
        fun said(formula: String): String = ScanDraft.of(formula).let { it.sentence(it.rows!!.single(), ScanValues::name) }
        assertEquals("Day's change above 1%", said("change > 1"))
        assertEquals("Market value above ₹5000 crore", said("mcap > 5000"))
        assertEquals("Price below ₹100", said("100 > close"))
        assertEquals("P/E ratio below 20 times", said("pe < 20"))
        assertEquals("Debtor days at most 1 day", said("debtordays <= 1"))
        assertEquals("RSI (14 days) above 40", said("rsi(14) > 40"))
        assertEquals("Price above Moving average (20 days)", said("close > sma(20)"))
    }

    @Test
    fun namesSayWhatTheValueIs() {
        fun name(text: String) = ScanValues.name(value(text))
        assertEquals("Week's change", name("weekly(change)"))
        assertEquals("Month's range", name("monthly(rangepct)"))
        assertEquals("Day's range", name("rangepct"))
        assertEquals("Promoter holding", name("promoter"))
        assertEquals("Quarterly promoter holding", name("quarterly(promoter)"))
        assertEquals("FII holding", name("quarterly(fii)"))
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
