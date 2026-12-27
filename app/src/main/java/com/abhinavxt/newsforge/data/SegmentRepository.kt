package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.research.QuarterSegments
import com.abhinavxt.newsforge.core.research.ResultFiling
import com.abhinavxt.newsforge.core.research.Segments
import com.abhinavxt.newsforge.data.net.NseFilingsClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId

/** Sales and profit by business, read from NSE when a company's page asks. Each filing is read once and kept in [folder]. */
class SegmentRepository(
    private val nse: NseFilingsClient,
    private val folder: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val file = File(folder, "segments.jsonl")
    private val bookState = MutableStateFlow<Map<String, List<QuarterSegments>>>(emptyMap())
    private val loading = Mutex()
    private var loaded = false
    private val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    val book: StateFlow<Map<String, List<QuarterSegments>>> = bookState.asStateFlow()

    /** Asks NSE at most once while the app runs, and not at all when the last quarter to end is held with the one a year before. */
    suspend fun ensure(symbol: String) = withContext(Dispatchers.IO) {
        load()
        val key = symbol.trim().uppercase()
        val ended = Segments.ended(Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate())
        // Those kept without their period are read again, once.
        val held = bookState.value[key].orEmpty().filter { it.months != null }
        if (held.size > 1 && held.any { it.quarter == ended } || !asked.add(key)) return@withContext
        var done = false
        try {
            done = refresh(key)
        } finally {
            // Leaving the page part-way counts as not asked.
            if (!done) asked.remove(key)
        }
    }

    private suspend fun refresh(symbol: String): Boolean {
        val rows = nse.list("integrated-filing-results?index=equities&symbol=${URLEncoder.encode(symbol, "UTF-8")}") ?: return false
        return Segments.wanted(Segments.filings(rows).filter { it.symbol == symbol }).all { read(it) }
    }

    private suspend fun read(filing: ResultFiling): Boolean {
        if (held(filing)) return true
        val bytes = nse.get(filing.url) ?: return false
        val (segments, months) = try {
            Segments.parse(bytes) to Segments.months(bytes)
        } catch (e: Exception) {
            Log.w(TAG, "unreadable filing for ${filing.symbol} ${filing.quarter}")
            return true
        }
        val entry = QuarterSegments(filing.symbol, filing.quarter, filing.consolidated, segments, months)
        loading.withLock {
            if (held(filing)) return true
            folder.mkdirs()
            // A leading newline closes any line the app was stopped in the middle of.
            file.appendText("\n" + Segments.encode(entry))
            bookState.update { it + (filing.symbol to latest(it[filing.symbol].orEmpty() + entry)) }
        }
        return true
    }

    private fun held(filing: ResultFiling) =
        bookState.value[filing.symbol].orEmpty().any { it.quarter == filing.quarter && it.consolidated == filing.consolidated && it.months != null }

    /** A filing read again is written again: the later line stands. */
    private fun latest(entries: List<QuarterSegments>) = entries.associateBy { it.quarter to it.consolidated }.values.toList()

    private suspend fun load() = loading.withLock {
        if (loaded) return@withLock
        bookState.value = (if (file.exists()) file.readLines().mapNotNull(Segments::decode) else emptyList()).groupBy { it.symbol }.mapValues { latest(it.value) }
        loaded = true
    }

    private companion object {
        const val TAG = "Segments"
        val IST: ZoneId = ZoneId.of("Asia/Kolkata")
    }
}
