package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.ResearchChange
import com.abhinavxt.newsforge.core.research.ResearchChanges
import com.abhinavxt.newsforge.core.research.StockMemory
import com.abhinavxt.newsforge.core.research.StockReading
import com.abhinavxt.newsforge.core.research.StrengthChange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate

data class ChangeBook(
    /** When the app began to watch for changes; 0 before anything was stored. */
    val startedAtMillis: Long = 0,
    /** The day the stored pages were last checked. */
    val checkedDay: String = "",
    val memory: Map<String, StockMemory> = emptyMap(),
    /** Newest first. */
    val changes: List<ResearchChange> = emptyList(),
)

/**
 * The memory of what was last seen of each stock, and the changes found, in one file in
 * [folder]: not in the cache, which Android may clear. One writer at a time, since the
 * daily check and an open stock page can both write.
 */
class ResearchChangeRepository(private val folder: File, private val clock: () -> Long = System::currentTimeMillis) {

    private val file = File(folder, "changes.jsonl")
    private val lock = Mutex()
    private val state = MutableStateFlow(ChangeBook())
    private var loaded = false
    /** Edits made while the file could not be read, and whether the last write failed. */
    private val waiting = ArrayList<(ChangeBook) -> ChangeBook>()
    private var unsaved = false

    val book: StateFlow<ChangeBook> = state.asStateFlow()

    /** Reads the file, and notes when watching began if this is the first time. */
    suspend fun load(): ChangeBook = edit { it }

    /** Compares what is held now with the memory; seeing the same again adds nothing. */
    suspend fun see(readings: List<StockReading>) = edit { book ->
        val now = clock()
        val today = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate()
        readings.fold(book) { b, reading ->
            val (memory, found) = ResearchChanges.compare(b.memory[reading.page.symbol], reading, today, now)
            b.copy(memory = b.memory + (memory.symbol to memory), changes = found + b.changes)
        }
    }

    /** The same change of the same day, found again after the app was killed, is kept once. */
    suspend fun addScores(changes: List<StrengthChange>, day: LocalDate) = edit { book ->
        val had = book.changes.mapTo(HashSet()) { it.symbol to it.text }
        book.copy(changes = changes.map { ResearchChanges.score(it, day, clock()) }.filter { it.symbol to it.text !in had } + book.changes)
    }

    /** Forgets what was seen of stocks no longer watched. Their changes stay until they age out. */
    suspend fun retain(watched: Set<String>, checkedDay: String) = edit { book ->
        book.copy(memory = book.memory.filterKeys { it in watched }, checkedDay = checkedDay)
    }

    private suspend fun edit(change: (ChangeBook) -> ChangeBook): ChangeBook = withContext(Dispatchers.IO) {
        lock.withLock {
            waiting.add(change)
            if (!loaded) {
                // Not read for now: nothing is written, or the history would be lost.
                state.value = runCatching { read() }.getOrNull() ?: return@withLock state.value
                loaded = true
            }
            val before = state.value
            val next = waiting.fold(before) { book, edit -> edit(book) }.let {
                it.copy(startedAtMillis = it.startedAtMillis.takeIf { at -> at > 0 } ?: clock(), changes = ResearchChanges.kept(it.changes, clock()))
            }
            waiting.clear()
            state.value = next
            if (next != before || unsaved) unsaved = runCatching { write(next) }.isFailure
            next
        }
    }

    /**
     * An unreadable line is skipped, after a copy of the damaged file is set aside. Throws when the file
     * is there and cannot be read.
     */
    private fun read(): ChangeBook {
        val lines = if (file.exists()) file.readLines() else emptyList()
        fun head(line: String) = runCatching { org.json.JSONObject(line).let { it.getLong("start") to it.optString("checked") } }.getOrNull()
        if (lines.any { it.isNotBlank() && head(it) == null && ResearchChanges.memory(it) == null && ResearchChanges.change(it) == null }) {
            file.copyTo(File(folder, "changes.damaged"), overwrite = true)
        }
        val head = lines.firstNotNullOfOrNull(::head)
        return ChangeBook(
            startedAtMillis = head?.first ?: 0,
            checkedDay = head?.second.orEmpty(),
            memory = lines.mapNotNull(ResearchChanges::memory).associateBy { it.symbol },
            changes = ResearchChanges.kept(lines.mapNotNull(ResearchChanges::change), clock()),
        )
    }

    private fun write(book: ChangeBook) {
        folder.mkdirs()
        val tmp = File(folder, file.name + ".tmp")
        tmp.writeText(
            buildList {
                add(org.json.JSONObject().put("start", book.startedAtMillis).put("checked", book.checkedDay).toString())
                book.memory.values.forEach { add(ResearchChanges.encode(it)) }
                book.changes.forEach { add(ResearchChanges.encode(it)) }
            }.joinToString("\n"),
        )
        if (!tmp.renameTo(file)) throw java.io.IOException("could not replace the file")
    }
}
