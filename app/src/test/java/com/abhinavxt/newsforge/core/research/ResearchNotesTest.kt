package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceAlertRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ResearchNotesTest {

    private val day = LocalDate.of(2026, 12, 24).toEpochDay()
    private val note = ResearchNote("TCS", condition = "close < 500")

    @Test
    fun whatWasTypedComesBack() {
        val full = ResearchNote(
            "TCS", why = "a|b\nsecond \"line\" \\ {x}  two", exitIf = "घाटा हुआ तो", target = 4200.5, alertId = 7, condition = "close < 500",
            checked = 1, happened = 2, atSave = true, rung = true, cannot = "x", tried = 3, detail = "d",
        )
        assertEquals(full, ResearchNotes.decode(ResearchNotes.encode(full)))
        assertEquals(ResearchNote("A"), ResearchNotes.decode(ResearchNotes.encode(ResearchNote("A"))))
        assertNull(ResearchNotes.decode("{broken"))
        val draft = NoteDraft("a\n|b", "c", "1,200", "PRICE", "500", "base", "")
        assertEquals(draft, ResearchNotes.decodeDraft(ResearchNotes.encodeDraft(draft)))
    }

    @Test
    fun aHoldingsTextsKeepBarsAndLines() {
        val h = Holding("TCS", 1.0, 2.0, "a|b\nc  d", "one\r\ntwo")
        val back = Holdings.decode(Holdings.encode(listOf(h))).single()
        assertEquals("a|b\nc  d", back.thesis)
        assertEquals("one\ntwo", back.exitIf)
        assertEquals(1, Holdings.encode(listOf(h)).lines().size)
    }

    @Test
    fun holdingsWrittenBeforeTheUpdateAreLeftExactly() {
        val before = "TCS|10|3200.5|Cash / moat, ❘ \\n \"as is\"|If margin < 20%\nSBIN|||घर का बैंक|\nINFY||"
        val read = Holdings.decode(before)
        assertEquals("Cash / moat, ❘ \\n \"as is\"", read[0].thesis)
        assertEquals("घर का बैंक", read[1].thesis)
        assertEquals("TCS|10|3200.5|Cash / moat, ❘ \\n \"as is\"|If margin < 20%\nSBIN|||घर का बैंक|\nINFY||||", Holdings.encode(read))
    }

    @Test
    fun itHappensOnceAndUnknownResetsNothing() {
        val no = ResearchNotes.answered(note, false, day, atSave = false)
        assertEquals("Not so far, checked 24 Dec 2026", ResearchNotes.state(no))
        val gap = ResearchNotes.unknown(no, day + 1, "debt not known")
        assertNull(gap.happened)
        assertEquals("Cannot be checked: debt not known. Tried for 25 Dec 2026. Last checked 24 Dec 2026: not so far.", ResearchNotes.state(gap))
        val yes = ResearchNotes.answered(gap, true, day + 2, atSave = false)
        assertEquals(day + 2, yes.happened)
        assertEquals(false, yes.rung)
        assertTrue(ResearchNotes.state(yes).startsWith("Happened on 26 Dec 2026."))
        val told = yes.copy(rung = true)
        assertEquals(told, ResearchNotes.answered(told, false, day + 3, atSave = false))
        assertEquals(told, ResearchNotes.answered(told, true, day + 3, atSave = false))
        assertEquals(told, ResearchNotes.unknown(told, day + 3, "x"))
        assertEquals("Not checked yet", ResearchNotes.state(told.unchecked()))
    }

    @Test
    fun alreadyTrueWhenSavedIsSaidAndNeverRings() {
        val n = ResearchNotes.answered(note, true, day, atSave = true)
        assertTrue(n.rung)
        assertTrue(ResearchNotes.state(n).startsWith("Already true when you saved it, on the close of 24 Dec 2026."))
    }

    @Test
    fun formulasThatNeedAListAreRefused() {
        for (formula in listOf("close > 1 top 3", "close > 1 sort by rsi(14)", "rs > 80", "pe < sectorpe", "pe < industrype", "agree > 10", "close >", "lead > 0", "beta > 1", "delivery > 50")) {
            assertNotNull(formula, ResearchNotes.refusal(formula))
        }
        assertNull(ResearchNotes.refusal("close < sma(200) and debtequity > 1"))
    }

    @Test
    fun everyPresetParsesAndIsReadBack() {
        for (preset in NotePreset.entries) {
            val formula = preset.formula(12.5)
            assertNull(formula, ResearchNotes.refusal(formula))
            assertEquals(preset to "12.5", NotePreset.of(formula))
        }
        assertEquals("Price closes below ₹500.00", ResearchNotes.words("close < 500"))
        assertEquals("Quarterly sales growth below -5%", ResearchNotes.words(NotePreset.SALES.formula(-5.0)))
        assertEquals("close < sma(200)", ResearchNotes.words("close < sma(200)"))
    }

    @Test
    fun theDraftSaysWhatItWouldWatch() {
        assertEquals("", NoteDraft().condition())
        assertNull(NoteDraft(kind = "PRICE").condition())
        assertEquals("close < 1200", NoteDraft(kind = "PRICE", value = "1,200").condition())
        assertEquals(NoteDraft(kind = "PRICE", value = "500"), NoteDraft.of(note).copy(baseWhy = ""))
    }

    @Test
    fun onlyTheNotesOwnAlertIsItsAlert() {
        val n = ResearchNote("TCS", target = 100.0, alertId = 4)
        assertTrue(ResearchNotes.isItsAlert(n, PriceAlertRule(4, "TCS", PriceAlertKind.ABOVE, 100.0)))
        // The same id on another phone, for another alert.
        assertEquals(false, ResearchNotes.isItsAlert(n, PriceAlertRule(4, "INFY", PriceAlertKind.ABOVE, 100.0)))
        assertEquals(false, ResearchNotes.isItsAlert(n, PriceAlertRule(4, "TCS", PriceAlertKind.ABOVE, 90.0)))
        assertEquals(PriceAlertKind.BELOW, ResearchNotes.alertKind(90.0, 100.0))
        assertEquals(PriceAlertKind.ABOVE, ResearchNotes.alertKind(110.0, 100.0))
    }

    @Test
    fun aPasteKeepsWhatFitsAndWhatWasThere() {
        val max = ResearchNotes.MAX_TEXT
        assertEquals("short", ResearchNotes.typed("", "short"))
        assertEquals("a".repeat(max), ResearchNotes.typed("", "a".repeat(max + 5)))
        // Pasted at the start of a nearly full text: its end is not pushed off.
        val old = "x".repeat(max - 3) + "END"
        assertEquals(old, ResearchNotes.typed(old, "x".repeat(10) + old))
        assertEquals("ab123" + "y".repeat(max - 8) + "END", ResearchNotes.typed("ab" + "y".repeat(max - 8) + "END", "ab123456" + "y".repeat(max - 8) + "END"))
        // A joined text stays whole, and can be edited.
        val joined = "a".repeat(max) + "\n" + "b".repeat(max)
        assertEquals(joined.dropLast(1), ResearchNotes.typed(joined, joined.dropLast(1)))
        assertEquals("c" + joined.drop(1), ResearchNotes.typed(joined, "c" + joined.drop(1)))
        assertEquals(joined, ResearchNotes.typed(joined, joined + "more"))
        // No half of a character.
        assertEquals("a".repeat(max - 1), ResearchNotes.typed("a".repeat(max - 1), "a".repeat(max - 1) + "\uD83D\uDE00"))
    }

    @Test
    fun theImportMessageNamesFiveAndIsTrueOfOneTextAsOfTwo() {
        assertEquals("", ResearchNotes.notTaken(emptyList()))
        val one = ResearchNotes.notTaken(listOf("TCS"))
        assertEquals("Some of your words for TCS differ from the file's: where they differ, this phone's were kept and the file's were not taken", one)
        assertTrue(ResearchNotes.notTaken(listOf("A", "B", "C", "D", "E", "F", "G")).startsWith("Some of your words for A, B, C, D, E and 2 more differ"))
    }
}
