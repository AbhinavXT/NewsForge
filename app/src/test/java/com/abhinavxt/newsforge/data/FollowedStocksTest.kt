package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.backup.FeedBackup
import com.abhinavxt.newsforge.core.backup.FollowedBackup
import com.abhinavxt.newsforge.data.db.SymbolAlertDao
import com.abhinavxt.newsforge.data.db.SymbolAlertEntity
import com.abhinavxt.newsforge.data.db.WatchlistDao
import com.abhinavxt.newsforge.data.db.WatchlistEntity
import com.abhinavxt.newsforge.data.net.BackupJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FollowedStocksTest {

    private class Watchlist : WatchlistDao {
        val rows = LinkedHashMap<Pair<String, String>, WatchlistEntity>()
        override fun observeAll(): Flow<List<WatchlistEntity>> = flowOf(rows.values.toList())
        override fun observeSymbols(): Flow<List<String>> = flowOf(rows.values.map { it.symbol })
        override suspend fun symbols() = rows.values.map { it.symbol }
        override suspend fun add(entry: WatchlistEntity) { rows[entry.symbol to entry.source] = entry }
        override suspend fun addAll(entries: List<WatchlistEntity>) = entries.forEach { add(it) }
        override suspend fun entries() = rows.values.toList()
        override suspend fun entriesFrom(source: String) = rows.values.filter { it.source == source }
        override suspend fun setTier(symbol: String, tier: String, source: String) = Unit
        override suspend fun remove(symbol: String, source: String) { rows.remove(symbol to source) }
        override suspend fun clearSource(source: String) { rows.values.removeAll { it.source == source } }
    }

    private class Levels : SymbolAlertDao {
        val rows = LinkedHashMap<String, SymbolAlertEntity>()
        override fun observeAll(): Flow<List<SymbolAlertEntity>> = flowOf(rows.values.toList())
        override suspend fun all() = rows.values.toList()
        override suspend fun set(entry: SymbolAlertEntity) { rows[entry.symbol] = entry }
        override suspend fun remove(symbol: String) { rows.remove(symbol) }
    }

    private class Phone {
        val list = Watchlist()
        val levels = Levels()
        val stocks = FollowedStocks(list, levels, clock = { 9L })

        fun follow(symbol: String, tier: String, source: String = "MANUAL") = runBlocking {
            list.add(WatchlistEntity(symbol, source, 1L, tier))
        }

        fun level(symbol: String, level: String) = runBlocking { levels.set(SymbolAlertEntity(symbol, level, 1L)) }
        fun tiers() = list.rows.values.filter { it.source == "MANUAL" }.associate { it.symbol to it.tier }
        fun alerts() = levels.rows.mapValues { it.value.level }
        fun export() = runBlocking { stocks.export() }
        fun restore(raw: String) = runBlocking { stocks.restore(raw) }
    }

    private fun old() = Phone().apply {
        follow("BEL", "WATCHING")
        follow("INFY", "HOLDING")
        follow("TCS", "LEVERAGED")
        follow("SBIN", "HOLDING", source = "DESK")
        level("INFY", "SILENT")
        level("WIPRO", "ALL")
    }

    @Test
    fun `an empty phone gets every followed stock with its level`() {
        val new = Phone()

        assertEquals(3, new.restore(old().export()))

        assertEquals(mapOf("BEL" to "WATCHING", "INFY" to "HOLDING", "TCS" to "LEVERAGED"), new.tiers())
        assertEquals(mapOf("INFY" to "SILENT", "WIPRO" to "ALL"), new.alerts())
        assertEquals(1L, new.list.rows.getValue("BEL" to "MANUAL").addedAt)
        assertEquals("broker rows do not travel", 3, new.list.rows.size)
    }

    @Test
    fun `the phone wins for a stock on both and nothing is deleted`() {
        val new = Phone().apply {
            follow("INFY", "WATCHING")
            follow("ITC", "HOLDING")
            level("WIPRO", "SILENT")
        }

        assertEquals(2, new.restore(old().export()))

        assertEquals(mapOf("INFY" to "WATCHING", "ITC" to "HOLDING", "BEL" to "WATCHING", "TCS" to "LEVERAGED"), new.tiers())
        // INFY was at the default here, which is a choice too.
        assertEquals(mapOf("WIPRO" to "SILENT"), new.alerts())
        assertEquals(0, new.restore(old().export()))
    }

    @Test
    fun `a tier from a newer build is kept as written and an unknown alert level is left out`() {
        val new = Phone()

        assertEquals(1, new.restore("NEWCO\tFUTURE\t5\tLOUDER\textra\n\n\t\t\t"))

        assertEquals(mapOf("NEWCO" to "FUTURE"), new.tiers())
        assertEquals(emptyMap<String, String>(), new.alerts())
    }

    @Test
    fun `the file carries them beside the books and an older file restores as before`() {
        val raw = old().export()
        val file = BackupJson.encode(emptyList(), "2026-12-28", mapOf(FollowedBackup.NAME to raw))

        assertEquals(raw, BackupJson.books(file)[FollowedBackup.NAME])
        // An older reader takes this version and passes over a name it does not know.
        assertEquals(2, FeedBackup.VERSION)
        assertEquals(emptyList<Map<String, String?>>(), BackupJson.decode(file))

        val before = BackupJson.encode(emptyList(), "2026-12-01", mapOf("journal" to ""))
        assertNull(BackupJson.books(before)[FollowedBackup.NAME])
        val new = Phone().apply { follow("ITC", "HOLDING") }
        assertEquals(0, new.restore(BackupJson.books(before)[FollowedBackup.NAME].orEmpty()))
        assertEquals(mapOf("ITC" to "HOLDING"), new.tiers())
    }

    @Test
    fun `a restore says how many followed stocks it added`() {
        assertEquals(". Followed stocks added: 3", TradeBooks.restoredNote(0, 0, stocks = 3))
    }
}
