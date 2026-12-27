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

    suspend fun addScores(changes: List<StrengthChange>, day: LocalDate) = edit { book ->
        book.copy(changes = changes.map { ResearchChanges.score(it, day, clock()) } + book.changes)
    }

    /** Forgets what was seen of stocks no longer watched. Their changes stay until they age out. */
    suspend fun retain(watched: Set<String>, checkedDay: String) = edit { book ->
        book.copy(memory = book.memory.filterKeys { it in watched }, checkedDay = checkedDay)
    }

    private suspend fun edit(change: (ChangeBook) -> ChangeBook): ChangeBook = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!loaded) {
                state.value = read()
                loaded = true
            }
            val before = state.value
            val next = change(before).let {
                it.copy(startedAtMillis = it.startedAtMillis.takeIf { at -> at > 0 } ?: clock(), changes = ResearchChanges.kept(it.changes, clock()))
            }
            if (next != before) {
                runCatching { write(next) }
                state.value = next
            }
            next
        }
    }

    /** An unreadable line is skipped, and an unreadable file is an empty book. */
    private fun read(): ChangeBook {
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        val head = lines.firstNotNullOfOrNull { line -> runCatching { org.json.JSONObject(line).let { it.getLong("start") to it.optString("checked") } }.getOrNull() }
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
        tmp.renameTo(file)
    }
}
