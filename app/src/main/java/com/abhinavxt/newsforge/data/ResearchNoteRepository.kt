package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.research.NoteDraft
import com.abhinavxt.newsforge.core.research.ResearchNote
import com.abhinavxt.newsforge.core.research.ResearchNotes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * The reader's notes, one a stock. For a typed-in holding the two texts live in the holding, so that there
 * are never two reasons. Their words cannot be had again: every save is committed and answers whether it
 * was, and a line that does not read is kept.
 */
class ResearchNoteRepository(
    private val prefs: SharedPreferences,
    private val holdings: HoldingsRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    constructor(context: Context, holdings: HoldingsRepository) :
        this(context.applicationContext.getSharedPreferences("research_notes", Context.MODE_PRIVATE), holdings)

    private var unread: List<String>
    private val state: MutableStateFlow<List<ResearchNote>>

    init {
        val (notes, odd) = ResearchNotes.decodeAll(prefs.getString(KEY, null).orEmpty().lines().filter { it.isNotBlank() })
        unread = odd
        state = MutableStateFlow(notes)
        renameKeys()
    }

    /** As stored: a held stock's texts are in its holding, so read a note through [note]. */
    val records: StateFlow<List<ResearchNote>> = state.asStateFlow()

    private fun held(symbol: String): Holding? = holdings.holdings.value.firstOrNull { it.symbol == symbol }

    private fun record(symbol: String): ResearchNote = state.value.firstOrNull { it.symbol == symbol } ?: ResearchNote(symbol)

    fun note(symbol: String): ResearchNote {
        val key = key(symbol)
        val own = record(key)
        val h = held(key) ?: return own
        return own.copy(why = ResearchNotes.join(h.thesis, own.why), exitIf = ResearchNotes.join(h.exitIf, own.exitIf))
    }

    /** Every stock with something written, a holding's reason included. */
    fun all(): List<ResearchNote> = (state.value.map { it.symbol } + holdings.holdings.value.filter { it.reasonText != null }.map { it.symbol })
        .distinct().sorted().map(::note).filterNot { it.isEmpty }

    /** False when it could not be written. What was known of the condition goes when the condition changes. */
    @Synchronized
    fun save(symbol: String, why: String, exitIf: String, target: Double?, condition: String): Boolean {
        val old = record(key(symbol))
        val kept = if (old.condition == condition) old else old.copy(condition = condition).unchecked()
        val next = kept.copy(why = why, exitIf = exitIf, target = target, alertId = kept.alertId.takeIf { old.target == target })
        if (!put(next)) return false
        stamp(next.symbol)
        // A new note ends the offer to bring back the one before it.
        if (!next.isEmpty) prefs.edit().remove(DELETED + key(symbol)).apply()
        return true
    }

    /** When [symbol]'s note was last saved on this phone; 0 when not known. */
    fun writtenAt(symbol: String): Long = prefs.getLong(WRITTEN + key(symbol), 0)

    private fun stamp(symbol: String, at: Long = clock()) = prefs.edit().putLong(WRITTEN + key(symbol), at).apply()

    /** Runs the reader's [edit] of a holding, and stamps the note when it changed its words. */
    fun <T> readerEdit(symbol: String, edit: () -> T): T {
        fun words() = note(symbol).let { it.why to it.exitIf }
        val before = words()
        return edit().also { if (words() != before) stamp(symbol) }
    }

    /** Writes a whole note, the texts to the holding where there is one. */
    @Synchronized
    fun put(n: ResearchNote): Boolean {
        val h = held(n.symbol)
        if (h != null && (h.thesis != n.why || h.exitIf != n.exitIf) && !holdings.upsertNow(h.copy(thesis = n.why, exitIf = n.exitIf))) return false
        return store(if (h == null) n else n.copy(why = "", exitIf = ""))
    }

    /** Applies [change] to the stored record, only while it still watches [condition]. */
    @Synchronized
    fun update(symbol: String, condition: String, change: (ResearchNote) -> ResearchNote): Boolean {
        val old = state.value.firstOrNull { it.symbol == symbol && it.condition == condition } ?: return false
        return store(change(old))
    }

    @Synchronized
    fun setAlert(symbol: String, id: Long?): Boolean = store(record(key(symbol)).copy(alertId = id))

    /**
     * Takes the note away, a holding's reason with it; null when that could not be written. It is kept
     * aside, with its unsaved text, for [deleted]; no backup holds it.
     */
    @Synchronized
    fun delete(symbol: String): ResearchNote? {
        val n = note(symbol)
        // Aside first, so that there is no moment with neither.
        val aside = ResearchNotes.encodeDeleted(n, draft(symbol), clock())
        if (!prefs.edit().putString(DELETED + n.symbol, aside).commit()) return null
        if (!put(ResearchNote(n.symbol))) return null
        setDraft(symbol, null)
        return n
    }

    /** The note deleted from [symbol] in the last week and not yet replaced, with the unsaved text it had. */
    fun deleted(symbol: String): Pair<ResearchNote, NoteDraft?>? = prefs.getString(DELETED + key(symbol), null)
        ?.let(ResearchNotes::decodeDeleted)
        ?.takeIf { clock() - it.third < KEPT_MS }
        ?.let { it.first to it.second }

    /**
     * Brings back a deleted note and the unsaved text [dropped] with it. What was written since stays, with
     * the old words added after it.
     */
    @Synchronized
    fun undoDelete(removed: ResearchNote, dropped: NoteDraft?): Boolean {
        val now = note(removed.symbol)
        val next = (if (now.condition.isEmpty()) removed else now).copy(
            why = ResearchNotes.join(now.why, removed.why),
            exitIf = ResearchNotes.join(now.exitIf, removed.exitIf),
            target = now.target ?: removed.target,
            alertId = if (now.target == null) removed.alertId else now.alertId,
        )
        if (!put(next)) return false
        prefs.edit().remove(DELETED + next.symbol).apply()
        val saved = NoteDraft.of(next)
        val typed = draft(removed.symbol)
        // Both begun since or before the restore would, on Save, write over what has just come back.
        val newer = typed?.with(saved) ?: saved.takeIf { !now.isEmpty }
        val draft = if (dropped == null) newer.takeIf { typed != null } else newer?.with(dropped) ?: dropped
        if (draft != null) setDraft(removed.symbol, draft.copy(baseWhy = next.why, baseExit = next.exitIf).takeUnless { it.sameAs(saved) })
        return true
    }

    /** After a save of [done]: drops the draft that was saved. One typed since stays as unsaved. */
    @Synchronized
    fun dropSaved(symbol: String, done: NoteDraft) {
        val typed = draft(symbol) ?: return
        val now = note(symbol)
        setDraft(symbol, if (typed.sameAs(done)) null else typed.copy(baseWhy = now.why, baseExit = now.exitIf))
    }

    /** Puts back a discarded draft, adding to anything typed since. */
    @Synchronized
    fun undoDiscard(symbol: String, old: NoteDraft) = setDraft(symbol, draft(symbol)?.with(old) ?: old)

    /** Whether the disk takes a write: what is rung and cannot be marked so would ring again and again. */
    @Synchronized
    fun canWrite(): Boolean = prefs.edit().putInt(PROBE, prefs.getInt(PROBE, 0) + 1).commit()

    /** Removes the holding and keeps its reason as a note; the holding stays when the note cannot be written. */
    @Synchronized
    fun keepAndRemove(symbol: String): Boolean {
        val n = note(symbol)
        if (!store(n)) return false
        holdings.remove(n.symbol)
        return true
    }

    /** Text written before a stock was held moves into its holding. */
    @Synchronized
    fun adopt() {
        state.value.filter { it.hasText && held(it.symbol) != null }.forEach { put(note(it.symbol)) }
    }

    /** Moves what is kept by symbol in a key of its own to a renamed share's new one, losing neither. */
    private fun renameKeys() {
        val edit = prefs.edit()
        var moved = false
        for ((old, new) in SymbolRenames.OLD_TO_NEW) {
            prefs.getString(DRAFT + old, null)?.let { text ->
                val theirs = ResearchNotes.decodeDraft(text) ?: return@let
                val ours = prefs.getString(DRAFT + new, null)
                val kept = if (ours == null) theirs else ResearchNotes.decodeDraft(ours)?.with(theirs) ?: return@let
                edit.putString(DRAFT + new, ResearchNotes.encodeDraft(kept)).remove(DRAFT + old)
                moved = true
            }
            // A deleted note of the new name's is the one offered back; the old name's stays where it is.
            prefs.getString(DELETED + old, null)?.let { text ->
                if (prefs.getString(DELETED + new, null) != null) return@let
                edit.putString(DELETED + new, text).remove(DELETED + old)
                moved = true
            }
            val written = prefs.getLong(WRITTEN + old, 0)
            if (written > 0) {
                edit.putLong(WRITTEN + new, maxOf(written, prefs.getLong(WRITTEN + new, 0))).remove(WRITTEN + old)
                moved = true
            }
        }
        if (moved) edit.apply()
    }

    fun draft(symbol: String): NoteDraft? = prefs.getString(DRAFT + key(symbol), null)?.let(ResearchNotes::decodeDraft)

    fun setDraft(symbol: String, draft: NoteDraft?) {
        val edit = prefs.edit()
        if (draft == null) edit.remove(DRAFT + key(symbol)) else edit.putString(DRAFT + key(symbol), ResearchNotes.encodeDraft(draft))
        edit.apply()
    }

    fun drafts(): Set<String> = prefs.all.keys.filter { it.startsWith(DRAFT) }.mapTo(HashSet()) { it.removePrefix(DRAFT) }

    fun export(): String {
        // A holding's reason has no record of its own; an empty one carries the time it was written.
        val records = state.value + holdings.holdings.value
            .filter { h -> writtenAt(h.symbol) > 0 && state.value.none { it.symbol == h.symbol } }
            .map { ResearchNote(it.symbol) }
        return (records.map { ResearchNotes.encode(it, writtenAt(it.symbol)) } + unread).joinToString("\n")
    }

    /** Stocks whose words in [raw] a restore leaves out, because this phone has other words. */
    fun wordsNotTaken(raw: String): List<String> = raw.lines().mapNotNull(ResearchNotes::decode).filter {
        val here = note(it.symbol)
        ResearchNotes.differs(here.why, it.why) || ResearchNotes.differs(here.exitIf, it.exitIf)
    }.map { it.symbol }

    /** As the other books, what is on this phone wins; the file's words are taken where it has none. */
    @Synchronized
    fun restore(raw: String): Int {
        val all = raw.lines().filter { it.isNotBlank() }
        // A file that noted a share under both its names is made one note first.
        val (notes, unreadable) = ResearchNotes.decodeAll(all)
        val odd = unreadable.filter { it !in unread }.distinct()
        if (odd.isNotEmpty()) {
            val before = unread
            unread = unread + odd
            if (!write(state.value)) unread = before
        }
        for (line in all) {
            val n = ResearchNotes.decode(line)
            val at = ResearchNotes.writtenAt(line)
            if (n != null && at > 0 && writtenAt(n.symbol) == 0L) stamp(n.symbol, at)
        }
        return notes.count { n ->
            val here = note(n.symbol)
            // Only a stock with nothing noted here takes the file's target and condition.
            val base = if (state.value.any { it.symbol == n.symbol }) here else n
            val next = base.copy(why = here.why.ifBlank { n.why }, exitIf = here.exitIf.ifBlank { n.exitIf })
            !next.isEmpty && next != here && put(next)
        }
    }

    private fun store(n: ResearchNote): Boolean {
        val next = state.value.filterNot { it.symbol == n.symbol } + listOfNotNull(n.takeUnless { it.isEmpty })
        if (next == state.value) return true
        if (!write(next)) return false
        state.value = next
        return true
    }

    private fun write(next: List<ResearchNote>): Boolean {
        val before = prefs.getString(KEY, null)
        if (!prefs.edit().putString(KEY, (next.map { ResearchNotes.encode(it) } + unread).joinToString("\n")).commit()) {
            // The memory copy changes even when the disk does not.
            prefs.edit().putString(KEY, before).apply()
            return false
        }
        return true
    }

    private fun key(symbol: String) = symbol.trim().uppercase(Locale.US)

    private companion object {
        const val KEY = "notes"
        const val DRAFT = "draft_"
        const val WRITTEN = "written_"
        const val PROBE = "probe"
        const val DELETED = "deleted_"
        const val KEPT_MS = 7L * 24 * 60 * 60 * 1000
    }
}
