package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.PositionSnapshot
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.data.db.ScreenResultDao
import com.abhinavxt.newsforge.data.db.ScreenResultEntity
import com.abhinavxt.newsforge.data.db.WatchlistDao
import com.abhinavxt.newsforge.data.db.WatchlistEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class PositionRowsTest {

    private class Watchlist : WatchlistDao {
        val rows = LinkedHashMap<Pair<String, String>, WatchlistEntity>()
        override fun observeAll(): Flow<List<WatchlistEntity>> = flowOf(rows.values.toList())
        override fun observeSymbols(): Flow<List<String>> = flowOf(rows.values.map { it.symbol })
        override suspend fun symbols() = rows.values.map { it.symbol }
        override suspend fun add(entry: WatchlistEntity) { rows[entry.symbol to entry.source] = entry }
        override suspend fun addAll(entries: List<WatchlistEntity>) = entries.forEach { add(it) }
        override suspend fun addMissing(entries: List<WatchlistEntity>) = entries.forEach { rows.putIfAbsent(it.symbol to it.source, it) }
        override suspend fun entries() = rows.values.toList()
        override suspend fun entriesFrom(source: String) = rows.values.filter { it.source == source }
        override suspend fun setTier(symbol: String, tier: String, source: String) = Unit
        override suspend fun remove(symbol: String, source: String) { rows.remove(symbol to source) }
        override suspend fun clearSource(source: String) { rows.values.removeAll { it.source == source } }
    }

    private class Screens : ScreenResultDao {
        var names = mutableListOf("Old momentum")
        override fun observeAll(): Flow<List<ScreenResultEntity>> = flowOf(emptyList())
        override suspend fun upsertAll(screens: List<ScreenResultEntity>) = Unit
        override suspend fun remove(name: String) = Unit
        override suspend fun clear() = names.clear()
        override suspend fun pruneOlderThan(cutoff: Long) = 0
    }

    private val dao = Watchlist()
    private val screens = Screens()
    private var adopted = false
    private val rows = PositionRows(dao, screens, { adopted }, { adopted = true }, clock = { 9L })

    private fun row(symbol: String, source: String, tier: WatchTier, weight: Double? = null) =
        WatchlistEntity(symbol, source, 1L, tier.name, weight)

    private fun shown() = dao.rows.values.map { Triple(it.symbol, it.source, it.tier) }.toSet()

    @Before
    fun mac() = runBlocking {
        dao.add(row("BEL", "DESK", WatchTier.WATCHING))
        dao.add(row("INFY", "DESK", WatchTier.LEVERAGED, 40.0))
        dao.add(row("TCS", "DESK", WatchTier.HOLDING))
        dao.add(row("TCS", "MANUAL", WatchTier.HOLDING))
    }

    private val followed = setOf(
        Triple("BEL", "MANUAL", "WATCHING"),
        Triple("INFY", "MANUAL", "WATCHING"),
        Triple("TCS", "MANUAL", "HOLDING"),
    )

    @Test
    fun `old rows become follows once, an existing follow is kept`() = runBlocking {
        rows.adoptOld()
        assertEquals(followed, shown())
        assertEquals(listOf<Double?>(null, null, null), dao.rows.values.map { it.weight })
        assertEquals(emptyList<String>(), screens.names)
        screens.names += "New scan"
        rows.adoptOld()
        assertEquals(followed, shown())
        assertEquals(listOf("New scan"), screens.names)
    }

    @Test
    fun `a run stopped before it was marked done can be repeated`() = runBlocking {
        rows.adoptOld()
        adopted = false
        rows.adoptOld()
        assertEquals(followed, shown())
    }

    @Test
    fun `a Zerodha read adopts first, and later reads and removal touch only its rows`() = runBlocking {
        rows.replace(PositionSnapshot(5L, mapOf("SBIN" to WatchTier.LEVERAGED)))
        assertEquals(followed + Triple("SBIN", "DESK", "LEVERAGED"), shown())
        rows.adoptOld()
        assertEquals(followed + Triple("SBIN", "DESK", "LEVERAGED"), shown())
        rows.replace(PositionSnapshot(6L, emptyMap()))
        assertEquals(followed, shown())
    }
}
