package com.abhinavxt.newsforge.data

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
class ResearchNoteRepository(private val prefs: SharedPreferences, private val holdings: HoldingsRepository) {

    constructor(context: Context, holdings: HoldingsRepository) :
        this(context.applicationContext.getSharedPreferences("research_notes", Context.MODE_PRIVATE), holdings)

    private val unread: List<String>
    private val state: MutableStateFlow<List<ResearchNote>>

    init {
        val read = prefs.getString(KEY, null).orEmpty().lines().filter { it.isNotBlank() }.map { it to ResearchNotes.decode(it) }
        unread = read.filter { it.second == null }.map { it.first }
        state = MutableStateFlow(read.mapNotNull { it.second }.distinctBy { it.symbol })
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
        return put(kept.copy(why = why, exitIf = exitIf, target = target, alertId = kept.alertId.takeIf { old.target == target }))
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

    /** Takes the note away, a holding's reason with it; null when that could not be written. */
    @Synchronized
    fun delete(symbol: String): ResearchNote? {
        val n = note(symbol)
        return n.takeIf { put(ResearchNote(n.symbol)) }
    }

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

    fun draft(symbol: String): NoteDraft? = prefs.getString(DRAFT + key(symbol), null)?.let(ResearchNotes::decodeDraft)

    fun setDraft(symbol: String, draft: NoteDraft?) {
        val edit = prefs.edit()
        if (draft == null) edit.remove(DRAFT + key(symbol)) else edit.putString(DRAFT + key(symbol), ResearchNotes.encodeDraft(draft))
        edit.apply()
    }

    fun drafts(): Set<String> = prefs.all.keys.filter { it.startsWith(DRAFT) }.mapTo(HashSet()) { it.removePrefix(DRAFT) }

    fun export(): String = state.value.joinToString("\n", transform = ResearchNotes::encode)

    /** Adds notes for stocks without one here; as the other books, what is on this phone wins. */
    @Synchronized
    fun restore(raw: String): Int = raw.lines().mapNotNull(ResearchNotes::decode).distinctBy { it.symbol }.count { n ->
        if (state.value.any { it.symbol == n.symbol }) return@count false
        val h = held(n.symbol)
        val next = if (h?.reasonText == null) n else n.copy(why = h.thesis, exitIf = h.exitIf)
        !next.isEmpty && next != note(n.symbol) && put(next)
    }

    private fun store(n: ResearchNote): Boolean {
        val next = state.value.filterNot { it.symbol == n.symbol } + listOfNotNull(n.takeUnless { it.isEmpty })
        if (next == state.value) return true
        val before = prefs.getString(KEY, null)
        if (!prefs.edit().putString(KEY, (next.map(ResearchNotes::encode) + unread).joinToString("\n")).commit()) {
            // The memory copy changes even when the disk does not.
            prefs.edit().putString(KEY, before).apply()
            return false
        }
        state.value = next
        return true
    }

    private fun key(symbol: String) = symbol.trim().uppercase(Locale.US)

    private companion object {
        const val KEY = "notes"
        const val DRAFT = "draft_"
    }
}
