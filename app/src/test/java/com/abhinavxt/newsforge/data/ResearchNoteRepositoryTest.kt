package com.abhinavxt.newsforge.data

import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.NoteDraft
import com.abhinavxt.newsforge.core.research.ResearchNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchNoteRepositoryTest {

    private val disk = HashMap<String, Any?>()
    private val holdingsDisk = HashMap<String, Any?>()
    private var full = false

    /** As Android's: a commit that fails has still changed the copy in memory. */
    private fun prefs(values: MutableMap<String, Any?>): SharedPreferences {
        val inner = FakePreferences(values)
        return object : SharedPreferences by inner {
            override fun edit(): SharedPreferences.Editor {
                val editor = inner.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun putString(key: String, value: String?) = apply { editor.putString(key, value) }
                    override fun commit() = !full
                }
            }
        }
    }

    private fun holdings() = HoldingsRepository(prefs(holdingsDisk))
    private fun notes(h: HoldingsRepository = holdings()) = ResearchNoteRepository(prefs(disk), h)

    @Test
    fun aReasonRewordedInHoldingsCountsAsAnEditAndAnAutomaticChangeDoesNot() {
        var now = 100L
        val h = holdings()
        val repo = ResearchNoteRepository(prefs(disk), h) { now }
        repo.readerEdit("tcs") { h.upsert(Holding("TCS", thesis = "cash")) }
        assertEquals(100L, repo.writtenAt("TCS"))
        now = 200L
        repo.readerEdit("TCS") { h.upsert(Holding("TCS", quantity = 5.0, thesis = "cash")) }
        h.upsert(Holding("TCS", thesis = "changed by a sync"))
        repo.adopt()
        assertEquals(100L, repo.writtenAt("TCS"))
    }

    @Test
    fun aRestoreBringsTheTimeANoteWasWritten() {
        var now = 100L
        val h = holdings()
        val source = ResearchNoteRepository(prefs(disk), h) { now }
        assertTrue(source.save("INFY", "why", "", null, ""))
        source.readerEdit("TCS") { h.upsert(Holding("TCS", thesis = "cash")) }
        val file = source.export()
        val there = HashMap<String, Any?>()
        val restored = ResearchNoteRepository(prefs(there), HoldingsRepository(prefs(HashMap())))
        assertEquals(1, restored.restore(file))
        assertEquals(100L, restored.writtenAt("INFY"))
        assertEquals(100L, restored.writtenAt("TCS"))
    }

    @Test
    fun theDayANoteWasSavedIsKeptAndACheckDoesNotMoveIt() {
        var now = 100L
        val repo = ResearchNoteRepository(prefs(disk), holdings()) { now }
        assertTrue(repo.save("tcs", "why", "", null, "close < 5"))
        now = 200L
        assertTrue(repo.update("TCS", "close < 5") { it.copy(checked = 1) })
        assertEquals(100L, ResearchNoteRepository(prefs(disk), holdings()).writtenAt("tcs"))
        assertEquals(0L, repo.writtenAt("INFY"))
    }

    @Test
    fun aNoteOutlivesARestartAndAnUnreadableLineIsKept() {
        disk["notes"] = "not a note"
        assertTrue(notes().save("tcs", "why|\nit", "exit", 10.0, "close < 5"))
        val again = notes()
        assertEquals(ResearchNote("TCS", "why|\nit", "exit", target = 10.0, condition = "close < 5"), again.note("TCS"))
        assertTrue("not a note" in (disk["notes"] as String).lines())
    }

    @Test
    fun aFailedWriteIsToldAndChangesNothing() {
        val h = holdings()
        h.upsert(Holding("INFY", thesis = "old"))
        val notes = notes(h)
        notes.save("TCS", "kept", "", null, "")
        val before = disk["notes"] to holdingsDisk["holdings"]
        full = true
        assertFalse(notes.save("TCS", "new", "", null, ""))
        assertFalse(notes.save("INFY", "new", "", null, ""))
        assertNull(notes.delete("TCS"))
        assertFalse(notes.keepAndRemove("INFY"))
        assertEquals("kept", notes.note("TCS").why)
        assertEquals("old", notes.note("INFY").why)
        assertEquals(before, disk["notes"] to holdingsDisk["holdings"])
    }

    @Test
    fun aHoldingHasOneReasonBothWays() {
        val h = holdings()
        h.upsert(Holding("INFY", 5.0, thesis = "from holdings", exitIf = "x"))
        val notes = notes(h)
        assertEquals("from holdings", notes.note("INFY").why)
        assertEquals(listOf("INFY"), notes.all().map { it.symbol })
        notes.save("INFY", "from the note", "y", 9.0, "")
        assertEquals(Holding("INFY", 5.0, thesis = "from the note", exitIf = "y"), h.holdings.value.single())
        assertEquals("", notes.records.value.single().why)
    }

    @Test
    fun whatWasWrittenBeforeBuyingMovesIntoTheHoldingAndNeitherTextIsLost() {
        val h = holdings()
        val notes = notes(h)
        notes.save("TCS", "noted", "sell then", null, "")
        h.upsert(Holding("TCS", thesis = "typed with the holding"))
        notes.adopt()
        assertEquals("typed with the holding\nnoted", h.holdings.value.single().thesis)
        assertEquals("sell then", h.holdings.value.single().exitIf)
        assertTrue(notes.records.value.isEmpty())
    }

    @Test
    fun aHoldingsReasonIsKeptAsANoteAndUndoDoesNotDoubleIt() {
        val h = holdings()
        val held = Holding("TCS", thesis = "a", exitIf = "b")
        h.upsert(held)
        val notes = notes(h)
        assertTrue(notes.keepAndRemove("TCS"))
        assertTrue(h.holdings.value.isEmpty())
        assertEquals("a" to "b", notes.note("TCS").let { it.why to it.exitIf })
        h.upsert(held)
        notes.adopt()
        assertEquals(held, h.holdings.value.single())
    }

    @Test
    fun deleteAndUndo() {
        val h = holdings()
        h.upsert(Holding("TCS", thesis = "a"))
        val notes = notes(h)
        notes.save("TCS", "a", "", 3.0, "close < 2")
        val removed = notes.delete("TCS")!!
        assertEquals("", h.holdings.value.single().thesis)
        assertTrue(notes.note("TCS").isEmpty)
        assertTrue(notes.put(removed))
        assertEquals(removed, notes.note("TCS"))
    }

    @Test
    fun aChangedConditionStartsAgainAndAStaleAnswerIsDropped() {
        val notes = notes()
        notes.save("TCS", "w", "", null, "close < 5")
        notes.update("TCS", "close < 5") { it.copy(happened = 1, rung = true) }
        notes.save("TCS", "other words", "", null, "close < 5")
        assertEquals(1L, notes.note("TCS").happened)
        notes.save("TCS", "w", "", null, "close < 6")
        assertNull(notes.note("TCS").happened)
        assertFalse(notes.update("TCS", "close < 5") { it.copy(happened = 2) })
        assertNull(notes.note("TCS").happened)
    }

    @Test
    fun aDraftOutlivesARestartAndIsNoNote() {
        val draft = NoteDraft(why = "half a sente")
        notes().setDraft("TCS", draft)
        val again = notes()
        assertEquals(draft, again.draft("TCS"))
        assertEquals(setOf("TCS"), again.drafts())
        assertTrue(again.all().isEmpty())
        assertEquals("", again.export())
        again.setDraft("TCS", null)
        assertNull(notes().draft("TCS"))
    }

    @Test
    fun importAddsOnlyWhatThisPhoneLacks() {
        val source = notes()
        source.save("TCS", "from the file", "", null, "")
        source.save("SBIN", "also", "", null, "")
        val file = source.export()
        disk.clear()
        val h = holdings()
        h.upsert(Holding("INFY", thesis = "mine"))
        val phone = notes(h)
        phone.save("TCS", "newer, on this phone", "", null, "")
        assertEquals(1, phone.restore(file))
        assertEquals("newer, on this phone", phone.note("TCS").why)
        assertEquals("also", phone.note("SBIN").why)
        assertEquals(0, phone.restore(file))
        // A holding's own reason here wins over the file's.
        assertEquals(0, phone.restore(com.abhinavxt.newsforge.core.research.ResearchNotes.encode(ResearchNote("INFY", why = "theirs"))))
        assertEquals("mine", h.holdings.value.single().thesis)
        // And a backup from before there were notes has nothing to add.
        assertEquals(0, phone.restore(""))
    }

    @Test
    fun importTakesTheFilesWordsWhereThisPhoneHasNone() {
        val source = notes()
        source.save("TCS", "why from the file", "exit from the file", null, "")
        source.save("SBIN", "file why", "file exit", null, "")
        val file = source.export()
        disk.clear()
        val phone = notes()
        phone.save("TCS", "", "", 10.0, "")
        phone.save("SBIN", "", "phone exit", null, "close < 5")
        assertEquals(2, phone.restore(file))
        assertEquals(ResearchNote("TCS", "why from the file", "exit from the file", target = 10.0), phone.note("TCS"))
        assertEquals(ResearchNote("SBIN", "file why", "phone exit", condition = "close < 5"), phone.note("SBIN"))
    }

    @Test
    fun importFillsAHoldingsEmptyReason() {
        val h = holdings()
        h.upsert(Holding("TCS", 5.0))
        h.upsert(Holding("INFY", exitIf = "mine"))
        assertEquals(2, h.restore("TCS|9||file why|\nINFY|||why|theirs"))
        assertEquals(Holding("TCS", 5.0, thesis = "file why"), h.holdings.value.first { it.symbol == "TCS" })
        assertEquals(Holding("INFY", thesis = "why", exitIf = "mine"), h.holdings.value.first { it.symbol == "INFY" })
    }

    @Test
    fun unreadableLinesTravelWithTheBackup() {
        disk["notes"] = "not a note"
        val file = notes().also { it.save("TCS", "a", "", null, "") }.export()
        assertTrue("not a note" in file.lines())
        disk.clear()
        notes().restore(file)
        notes().restore(file)
        assertEquals(1, (disk["notes"] as String).lines().count { it == "not a note" })
    }

    /** Both wait for the lock here; one that read the list before waiting loses what was written meanwhile. */
    private fun whileLocked(h: HoldingsRepository, other: () -> Unit) {
        val thread = Thread(other)
        synchronized(h) {
            thread.start()
            while (thread.state != Thread.State.BLOCKED) Thread.yield()
            h.upsert(Holding("NEW", thesis = "written meanwhile"))
        }
        thread.join()
        assertTrue("NEW" in h.symbols())
    }

    @Test(timeout = 10_000)
    fun removingLosesNothingWrittenMeanwhile() {
        val h = holdings()
        h.upsert(Holding("TCS"))
        whileLocked(h) { h.remove("TCS") }
    }

    @Test(timeout = 10_000)
    fun restoringLosesNothingWrittenMeanwhile() {
        val h = holdings()
        whileLocked(h) { h.restore("TCS||||") }
    }

    @Test
    fun savingKeepsWhatWasTypedMeanwhile() {
        val notes = notes()
        val saved = NoteDraft(why = "one")
        notes.setDraft("TCS", saved)
        notes.save("TCS", "one", "", null, "")
        notes.setDraft("TCS", NoteDraft(why = "one two"))
        notes.dropSaved("TCS", saved)
        assertEquals(NoteDraft(why = "one two", baseWhy = "one"), notes.draft("TCS"))
        notes.setDraft("TCS", saved)
        notes.dropSaved("TCS", saved)
        assertNull(notes.draft("TCS"))
    }

    @Test
    fun undoingADeleteNeverOverwritesNewerWords() {
        val notes = notes()
        notes.save("TCS", "old", "old exit", 5.0, "close < 2")
        val dropped = NoteDraft(why = "old, being reworded", exitIf = "old exit", baseWhy = "old", baseExit = "old exit")
        notes.setDraft("TCS", dropped)
        val removed = notes.delete("TCS")!!
        assertNull(notes.draft("TCS"))
        // Nothing written since: all of it back, the unsaved text too.
        assertTrue(notes.undoDelete(removed, dropped))
        assertEquals(removed, notes.note("TCS"))
        assertEquals("old, being reworded", notes.draft("TCS")!!.why)

        notes.delete("TCS")
        notes.save("TCS", "new", "", null, "")
        assertTrue(notes.undoDelete(removed, null))
        assertEquals("new\nold", notes.note("TCS").why)
        assertEquals("old exit", notes.note("TCS").exitIf)
        assertNull(notes.draft("TCS"))

        notes.delete("TCS")
        notes.setDraft("TCS", NoteDraft(why = "typed since"))
        assertTrue(notes.undoDelete(removed, null))
        assertEquals("old", notes.note("TCS").why)
        assertEquals("typed since\nold", notes.draft("TCS")!!.why)
    }

    @Test
    fun undoingADiscardKeepsWhatWasTypedSince() {
        val notes = notes()
        notes.undoDiscard("TCS", NoteDraft(why = "gone"))
        assertEquals("gone", notes.draft("TCS")!!.why)
        notes.setDraft("TCS", NoteDraft(why = "since"))
        notes.undoDiscard("TCS", NoteDraft(why = "gone", target = "5"))
        assertEquals(NoteDraft(why = "since\ngone", target = "5"), notes.draft("TCS"))
    }

    @Test
    fun addingAHoldingAgainErasesNoReason() {
        val h = holdings()
        h.upsert(Holding("TCS", 5.0, 100.0, "why", "exit"))
        h.add(Holding("tcs", 7.0))
        assertEquals(Holding("TCS", 7.0, 100.0, "why", "exit"), h.holdings.value.single())
        h.add(Holding("TCS", thesis = "and also"))
        assertEquals("why\nand also", h.holdings.value.single().thesis)
    }

    @Test
    fun bringingBackARemovedHoldingKeepsWhatWasEnteredSince() {
        val h = holdings()
        h.upsert(Holding("TCS", 9.0, thesis = "newer"))
        h.bringBack(Holding("TCS", 5.0, 100.0, "older"))
        assertEquals(Holding("TCS", 9.0, 100.0, "newer\nolder"), h.holdings.value.single())
    }

    @Test
    fun importNamesTheWordsItDidNotTake() {
        val h = holdings()
        h.upsert(Holding("INFY", thesis = "mine"))
        val notes = notes(h)
        notes.save("TCS", "mine too", "", null, "")
        notes.save("SBIN", "same words", "", null, "")
        val file = listOf(ResearchNote("TCS", why = "theirs"), ResearchNote("SBIN", why = "same words"), ResearchNote("WIPRO", why = "new"))
        assertEquals(listOf("TCS"), notes.wordsNotTaken(file.joinToString("\n", transform = com.abhinavxt.newsforge.core.research.ResearchNotes::encode)))
        assertEquals(listOf("INFY"), h.wordsNotTaken("INFY|||theirs|\nTCS|||x|"))
    }

    @Test
    fun aDeletedNoteCanBeBroughtBackForAWeekAndIsInNoBackup() {
        var now = 0L
        fun again() = ResearchNoteRepository(prefs(disk), holdings()) { now }
        again().save("TCS", "words", "exit", 5.0, "close < 2")
        val typed = NoteDraft(why = "words and more", baseWhy = "words", baseExit = "exit")
        again().setDraft("TCS", typed)
        val removed = again().delete("TCS")!!
        now = 6L * 86_400_000
        assertEquals(removed to typed, again().deleted("TCS"))
        assertEquals("", again().export())
        assertTrue(again().drafts().isEmpty())
        assertTrue(again().undoDelete(removed, typed))
        assertEquals(removed, again().note("TCS"))
        assertNull(again().deleted("TCS"))

        again().delete("TCS")
        now += 8L * 86_400_000
        assertNull(again().deleted("TCS"))

        again().save("TCS", "w", "", null, "")
        again().delete("TCS")
        again().save("TCS", "newer", "", null, "")
        assertNull(again().deleted("TCS"))
    }

    @Test
    fun aReasonAddedAgainIsNotRepeated() {
        val h = holdings()
        h.upsert(Holding("TCS", thesis = "why\nand more"))
        h.add(Holding("TCS", thesis = "why"))
        h.add(Holding("TCS", thesis = "why\nand more"))
        assertEquals("why\nand more", h.holdings.value.single().thesis)
    }
}
