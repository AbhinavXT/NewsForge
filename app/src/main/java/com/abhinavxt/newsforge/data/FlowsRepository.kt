package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.market.FlowDay
import com.abhinavxt.newsforge.core.market.FlowHistory
import com.abhinavxt.newsforge.core.market.Rotation
import com.abhinavxt.newsforge.core.market.SectorRotation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** FII/DII days kept as they arrive, and the sector rotation from a year of index closes. */
class FlowsRepository(context: Context, private val market: MarketDataRepository) {
    private val prefs = context.applicationContext.getSharedPreferences("flows", Context.MODE_PRIVATE)
    private val daysState = MutableStateFlow(FlowHistory.decode(prefs.getString(KEY_DAYS, null)))
    val days: StateFlow<List<FlowDay>> = daysState.asStateFlow()

    /** Fetches today's flows and keeps the day. */
    suspend fun refreshFlows() {
        market.refreshMood(force = true)
        val day = market.moodInputs().value?.flows?.let(FlowHistory::day) ?: return
        record(day)
    }

    @Synchronized
    private fun record(day: FlowDay) {
        val next = FlowHistory.merge(daysState.value, day)
        prefs.edit().putString(KEY_DAYS, FlowHistory.encode(next)).apply()
        daysState.value = next
    }

    /** Every sector against the Nifty; a few requests at a time, kept for the session. */
    suspend fun rotation(force: Boolean = false): List<SectorRotation> = withContext(Dispatchers.IO) {
        cached?.takeIf { !force && System.currentTimeMillis() - it.first < CACHE_MS }?.let { return@withContext it.second }
        val bench = market.indexYear(Rotation.BENCHMARK)
        if (bench.isEmpty()) return@withContext emptyList()
        val gate = Semaphore(3)
        val result = coroutineScope {
            Rotation.SECTORS.map { (name, label) ->
                async { gate.withPermit { runCatching { Rotation.of(name, label, market.indexYear(name), bench) }.getOrNull() } }
            }.awaitAll().filterNotNull()
        }
        if (result.isNotEmpty()) cached = System.currentTimeMillis() to result
        result
    }

    @Volatile private var cached: Pair<Long, List<SectorRotation>>? = null

    /** When the kept [rotation] was fetched. */
    val rotationAtMillis: Long? get() = cached?.first

    private companion object {
        const val KEY_DAYS = "days"
        const val CACHE_MS = 60L * 60 * 1000
    }
}
