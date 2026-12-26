package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.DeliveryHistory
import com.abhinavxt.newsforge.core.market.DeliverySpike
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate

/** A month of NSE's daily price files, for how many shares were taken home each day. */
class DeliveryRepository(
    private val market: MarketDataRepository,
    cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val folder = File(cacheDir, "delivery")
    private val lock = Mutex()
    @Volatile
    private var days: Map<LocalDate, Map<String, DeliveryDay>> = emptyMap()
    private var checkedAt = 0L

    /** The sessions a file has been read for, each with its rows by symbol; loaded first when [fetch]. */
    suspend fun sessions(fetch: Boolean = true): Map<LocalDate, Map<String, DeliveryDay>> {
        if (fetch) load()
        return days
    }

    /** One stock's days, oldest first. */
    suspend fun history(symbol: String): List<DeliveryDay> = load().mapNotNull { it[symbol.trim().uppercase()] }

    /** The stocks whose delivery stood out most on the newest day, the biggest first. */
    suspend fun spikes(minRupees: Double = 5e7, limit: Int = 60): Pair<LocalDate?, List<DeliverySpike>> = load().let { all ->
        withContext(Dispatchers.Default) {
            all.lastOrNull()?.values?.firstOrNull()?.day to all.lastOrNull().orEmpty().keys.mapNotNull { s -> DeliveryHistory.spike(s, all.mapNotNull { it[s] }) }
                // Ten times nothing is nothing: ₹5 crore taken home is the floor.
                .filter { it.times >= DeliveryHistory.SPIKE && it.latest.shares * it.latest.close >= minRupees }
                .sortedByDescending { it.times }.take(limit)
        }
    }

    private suspend fun load(): List<Map<String, DeliveryDay>> = lock.withLock {
        if (days.isEmpty() || clock() - checkedAt > GAP_MS) withContext(Dispatchers.IO) {
            val today = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
            val wanted = generateSequence(today) { it.minusDays(1) }.filter { MarketClock.isTradingDay(it) }.take(DeliveryHistory.SESSIONS + 2).toList()
            val gate = Semaphore(4)
            days = coroutineScope { wanted.map { d -> async { gate.withPermit { d to (days[d] ?: day(d)) } } }.awaitAll() }.filter { it.second.isNotEmpty() }.sortedBy { it.first }.toMap()
            folder.listFiles()?.filter { f -> wanted.none { f.name == "$it.csv" } }?.forEach(File::delete)
            // Left at zero when nothing came, so the next visit asks again.
            checkedAt = if (days.isEmpty()) 0L else clock()
        }
        days.values.toList()
    }

    private suspend fun day(d: LocalDate): Map<String, DeliveryDay> {
        val file = File(folder, "$d.csv")
        if (file.exists()) return runCatching { DeliveryHistory.parse(file.readText(), d) }.getOrDefault(emptyMap())
        val csv = market.dailyPrices(d) ?: return emptyMap()
        val parsed = DeliveryHistory.parse(csv, d)
        if (parsed.isNotEmpty()) runCatching { folder.mkdirs(); file.writeText(csv) }
        return parsed
    }

    private companion object { const val GAP_MS = 60L * 60 * 1000 }
}
