package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.portfolio.Balance
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate

/** Each constituent's share of an index, as read on [asOf]. */
data class IndexWeights(val weights: Map<String, Double>, val asOf: LocalDate)

/**
 * The Nifty 50's weights, kept in [cacheDir]: once read, NSE is not asked again that day. A read
 * that fails is tried again no sooner than an hour later, at most 3 times a day, and until one
 * works the last weights are given with their date for up to 30 days.
 */
class IndexWeightsRepository(
    /** NSE's `getIndicesData` rows for the Nifty 50; null when it will not answer. */
    private val fetch: suspend () -> List<Map<String, String?>>?,
    cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /** An answer naming fewer stocks than this is a part of the index, and is not kept. */
    private val minStocks: Int = 45,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val file = File(cacheDir, "nifty50_weights.txt")
    private val lock = Mutex()
    private var read = false
    private var triedAt: Long? = null
    private var tries = 0
    private var held: IndexWeights? = null

    /** Today's weights, or the last ones read; null when there are none from the last 30 days. */
    suspend fun nifty50(): IndexWeights? = lock.withLock {
        // Finished even if the screen is left: a request already made must not be thrown away.
        withContext(NonCancellable + io) {
            if (!read) {
                load()
                read = true
            }
            val now = clock()
            val today = day(now)
            val last = triedAt
            val triesToday = if (last != null && day(last) == today) tries else 0
            // A clock set back does not hold the next try off.
            val tooSoon = last != null && now - last in 0 until RETRY_GAP_MS
            if (held?.asOf != today && triesToday < MAX_TRIES && !tooSoon) {
                triedAt = now
                tries = triesToday + 1
                // Noted before asking, so that a restart does not ask again.
                save()
                val weights = try {
                    fetch()?.let(Balance::indexWeights)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (weights != null && weights.size >= minStocks) {
                    held = IndexWeights(weights, today)
                    save()
                }
            }
            held?.takeIf { !it.asOf.isBefore(today.minusDays(MAX_STALE_DAYS)) }
        }
    }

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private fun load() {
        runCatching {
            val lines = file.readLines().map { it.split('|') }.filter { it.size == 2 }
            val head = lines.associate { it[0] to it[1] }
            triedAt = head[TRIED_AT]?.toLongOrNull()
            tries = head[TRIES]?.toIntOrNull() ?: 0
            val asOf = head[AS_OF]?.let(LocalDate::parse) ?: return
            val weights = lines.filter { it[0] != TRIED_AT && it[0] != TRIES && it[0] != AS_OF }
                .mapNotNull { (symbol, w) -> w.toDoubleOrNull()?.let { symbol to it } }.toMap()
            if (weights.size >= minStocks) held = IndexWeights(weights, asOf)
        }
    }

    /** A cache that cannot be written is only held in memory. */
    private fun save() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(
                buildString {
                    triedAt?.let { appendLine("$TRIED_AT|$it") }
                    appendLine("$TRIES|$tries")
                    held?.let { index ->
                        appendLine("$AS_OF|${index.asOf}")
                        index.weights.forEach { (symbol, w) -> appendLine("$symbol|$w") }
                    }
                },
            )
            if (!tmp.renameTo(file)) tmp.delete()
        }
    }

    private companion object {
        // Lower case, which no symbol is.
        const val TRIED_AT = "tried_at"
        const val TRIES = "tries"
        const val AS_OF = "as_of"
        const val MAX_STALE_DAYS = 30L
        const val MAX_TRIES = 3
        const val RETRY_GAP_MS = 3_600_000L
    }
}
