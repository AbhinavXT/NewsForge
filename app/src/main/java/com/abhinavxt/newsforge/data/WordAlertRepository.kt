package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.notify.Filing
import com.abhinavxt.newsforge.core.notify.Listed
import com.abhinavxt.newsforge.core.notify.WordAlert
import com.abhinavxt.newsforge.core.notify.WordAlerts
import com.abhinavxt.newsforge.core.notify.WordMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * The reader's words for filings and the filings that held them. A word is committed when it is made, and a
 * line that does not read is kept. Filings are matched outside the lock, so that making or removing a word
 * never waits for a sync's matching.
 *
 * @param mine the followed and held stocks, asked only when a word is to be looked for.
 */
class WordAlertRepository(
    private val prefs: SharedPreferences,
    private val file: File,
    private val mine: suspend () -> Set<String>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val matching: (FeedKind, Filing, List<WordAlert>, Set<String>, Long, Boolean) -> WordMatch? = WordAlerts::match,
) {

    constructor(context: Context, mine: suspend () -> Set<String>) : this(
        context.applicationContext.getSharedPreferences("word_alerts", Context.MODE_PRIVATE),
        File(context.applicationContext.filesDir, "word_matches"),
        mine,
    )

    private var unread: List<String>
    private val words: MutableStateFlow<List<WordAlert>>
    private val found: MutableStateFlow<List<WordMatch>>

    init {
        val read = prefs.getString(KEY, null).orEmpty().lines().filter { it.isNotBlank() }.map { it to decode(it) }
        unread = read.filter { it.second == null }.map { it.first }
        words = MutableStateFlow(read.mapNotNull { it.second })
        found = MutableStateFlow(
            runCatching { file.readLines() }.getOrDefault(emptyList()).mapNotNull(::decodeMatch),
        )
    }

    /** Ids pushed off the list, so that a filing NSE still shows is not taken for a new one and rung. */
    private val droppedFile = File(file.path + ".dropped")
    private val dropped = LinkedHashSet(runCatching { droppedFile.readLines() }.getOrDefault(emptyList()))

    val alerts: StateFlow<List<WordAlert>> = words.asStateFlow()

    /** Newest first, the last [WordAlerts.KEPT_MATCHES]. */
    val matches: StateFlow<List<WordMatch>> = found.asStateFlow()

    /** One ringing at a time, so that two syncs cannot both post a filing before either marks it. */
    val ringTurn = Mutex()

    /** Null when the word was saved, otherwise why it was not. Writes to disk: call off the main thread. */
    @Synchronized
    fun add(raw: String, everyStock: Boolean): String? {
        val phrase = WordAlerts.clean(raw) ?: return "Type at least ${WordAlerts.MIN_LETTERS} letters."
        if (words.value.any { WordAlerts.same(it.phrase, phrase) }) return "You already have this one. Remove it to change its stocks."
        if (words.value.size >= WordAlerts.MAX_WORDS) return "You have ${WordAlerts.MAX_WORDS} already. Remove one first."
        return if (write(words.value + WordAlert(phrase, everyStock, clock()))) null else "Could not be saved. Try again."
    }

    /** Writes to disk: call off the main thread. */
    @Synchronized
    fun remove(phrase: String): Boolean = write(words.value.filterNot { it.phrase == phrase })

    /** Looks for the words in one of NSE's lists, as it arrived. Asks nothing and does nothing when there is no word. */
    suspend fun read(kind: FeedKind, rows: List<Map<String, String?>>) {
        val asked = words.value
        if (asked.isEmpty() || rows.isEmpty()) return
        val own = if (asked.all { it.everyStock }) emptySet() else mine()
        withContext(Dispatchers.IO) { look(kind, rows, asked, own) }
    }

    /**
     * What is kept of one list between syncs.
     *
     * @param key of the words and stocks [checked] was looked at with.
     * @param latest and [seen]: see [Listed].
     * @param checked rows of the last answer already looked at, each with its text's hash.
     */
    private class ListState(val key: Int, val latest: Long?, val seen: Set<String>, val checked: Set<String>)

    private fun look(kind: FeedKind, rows: List<Map<String, String?>>, asked: List<WordAlert>, own: Set<String>) {
        val now = clock()
        val (before, known) = synchronized(this) { state(kind) to found.value.mapTo(HashSet(dropped)) { it.id } }
        val key = (asked.map { "${it.phrase}\t${it.everyStock}\t${it.madeAt}" } + own.sorted()).joinToString("\n").hashCode()
        val checked = before?.takeIf { it.key == key }?.checked.orEmpty()
        val listed = before?.let { Listed(it.seen, it.latest) }
        val filings = rows.mapNotNull { WordAlerts.filing(kind, it) }.distinctBy { it.id }
        val looked = LinkedHashSet<String>()
        val new = ArrayList<WordMatch>()
        for (filing in filings) {
            if (filing.id in known) continue
            val entry = "${filing.id}:${filing.text.hashCode()}"
            looked.add(entry)
            if (entry in checked) continue
            matching(kind, filing, asked, own, now, WordAlerts.isNew(filing, listed, now))?.let(new::add)
        }
        keep(kind, asked, filings, key, looked, new)
    }

    /** Adds what was found to what has changed meanwhile: a word removed, or another sync's matches. */
    @Synchronized
    private fun keep(kind: FeedKind, asked: List<WordAlert>, filings: List<Filing>, key: Int, looked: Set<String>, new: List<WordMatch>) {
        fun WordAlert.stillThere() = words.value.any { it.phrase == phrase && it.madeAt == madeAt }
        val still = asked.filter { it.stillThere() }.mapTo(HashSet()) { it.phrase }
        val known = found.value.mapTo(HashSet(dropped)) { it.id }
        val added = new.filter { it.phrase in still && it.id !in known }
        if (added.isNotEmpty()) {
            val all = (added + found.value).sortedByDescending { it.at }
            val next = all.take(WordAlerts.KEPT_MATCHES)
            if (all.size > next.size) {
                all.drop(next.size).forEach { dropped.add(it.id) }
                while (dropped.size > REMEMBERED) dropped.remove(dropped.first())
                replace(droppedFile, dropped.joinToString("\n"))
            }
            if (next != found.value) {
                found.value = next
                replace(file, next.joinToString("\n", transform = ::encodeMatch))
            }
        }
        val timeless = filings.filter { it.filedAt == null }
        val seen = LinkedHashSet(state(kind)?.seen.orEmpty())
        for (filing in timeless) {
            seen.remove(filing.id)
            seen.add(filing.id)
        }
        while (seen.size > REMEMBERED) seen.remove(seen.first())
        val latest = timeless.mapNotNull { it.listedFor }.maxOrNull()
        replace(stateFile(kind), listOf(key.toString(), latest?.toString().orEmpty(), seen.joinToString(" "), looked.joinToString(" ")).joinToString("\n"))
        val next = words.value.map { if (it.phrase in still) it.copy(read = it.read + kind) else it }
        if (next != words.value) write(next)
    }

    private fun stateFile(kind: FeedKind) = File(file.path + ".list-" + kind.name)

    private fun state(kind: FeedKind): ListState? = runCatching {
        val (key, latest, seen, checked) = stateFile(kind).readText().split('\n')
        fun ids(line: String) = line.split(' ').filterTo(LinkedHashSet()) { it.isNotEmpty() }
        ListState(key.toInt(), latest.toLongOrNull(), ids(seen), ids(checked))
    }.getOrNull()

    fun export(): String = (words.value.map { encode(it.copy(read = emptySet())) } + unread).joinToString("\n")

    /**
     * Adds the words this phone does not have, up to the limit, and returns how many. A restored word counts
     * as made now, so that it does not ring for what was filed before it arrived.
     */
    @Synchronized
    fun restore(raw: String): Int {
        val lines = raw.lines().filter { it.isNotBlank() }.map { it to decode(it) }
        val odd = lines.filter { it.second == null && it.first !in unread }.map { it.first }.distinct()
        var next = words.value
        for (word in lines.mapNotNull { it.second }) {
            if (next.size < WordAlerts.MAX_WORDS && next.none { WordAlerts.same(it.phrase, word.phrase) }) {
                next = next + word.copy(madeAt = clock(), read = emptySet())
            }
        }
        val added = next.size - words.value.size
        if (added == 0 && odd.isEmpty()) return 0
        val before = unread
        unread = unread + odd
        if (!write(next)) {
            unread = before
            return 0
        }
        return added
    }

    private fun write(next: List<WordAlert>): Boolean {
        val before = prefs.getString(KEY, null)
        if (!prefs.edit().putString(KEY, (next.map(::encode) + unread).joinToString("\n")).commit()) {
            // The memory copy changes even when the disk does not.
            prefs.edit().putString(KEY, before).apply()
            return false
        }
        words.value = next
        return true
    }

    /** Written beside and renamed, so that a stop half-way leaves the old list. */
    private fun replace(target: File, text: String) {
        runCatching {
            val next = File(target.path + ".new")
            next.writeText(text)
            check(next.renameTo(target))
        }
    }

    private fun encode(word: WordAlert): String = JSONObject()
        .put("phrase", word.phrase)
        .put("all", word.everyStock)
        .put("made", word.madeAt)
        .put("read", word.read.joinToString(",") { it.name })
        .toString()

    private fun decode(line: String): WordAlert? = runCatching {
        val json = JSONObject(line)
        WordAlert(
            phrase = WordAlerts.clean(json.getString("phrase"))!!,
            everyStock = json.getBoolean("all"),
            madeAt = json.getLong("made"),
            read = json.optString("read").split(',').mapNotNull { name -> FeedKind.entries.firstOrNull { it.name == name } }.toSet(),
        )
    }.getOrNull()

    private fun encodeMatch(m: WordMatch): String = JSONObject()
        .put("id", m.id).put("phrase", m.phrase).put("symbol", m.symbol).put("subject", m.subject)
        .put("sentence", m.sentence).put("link", m.link).put("at", m.at).put("found", m.foundAt).put("ring", m.ring)
        .toString()

    private fun decodeMatch(line: String): WordMatch? = runCatching {
        val j = JSONObject(line)
        WordMatch(
            j.getString("id"), j.getString("phrase"), SymbolRenames.current(j.getString("symbol")), j.getString("subject"),
            j.getString("sentence"), j.getString("link"), j.getLong("at"), j.getLong("found"), j.getBoolean("ring"),
        )
    }.getOrNull()

    private companion object {
        const val KEY = "words"

        /** More than NSE's three lists hold at once. */
        const val REMEMBERED = 10_000
    }
}
