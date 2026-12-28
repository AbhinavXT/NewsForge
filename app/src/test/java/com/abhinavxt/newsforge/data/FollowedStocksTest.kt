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
import org.junit.Assert.assertThrows
import org.junit.Test

class FollowedStocksTest {

    private class Watchlist(private val levels: Levels) : WatchlistDao {
        val rows = LinkedHashMap<Pair<String, String>, WatchlistEntity>()
        override fun observeAll(): Flow<List<WatchlistEntity>> = flowOf(rows.values.toList())
        override fun observeSymbols(): Flow<List<String>> = flowOf(rows.values.map { it.symbol })
        override suspend fun symbols() = rows.values.map { it.symbol }
        override suspend fun add(entry: WatchlistEntity) { rows[entry.symbol to entry.source] = entry }
        override suspend fun addAll(entries: List<WatchlistEntity>) = entries.forEach { add(it) }
        override suspend fun addMissing(entries: List<WatchlistEntity>) =
            entries.forEach { rows.putIfAbsent(it.symbol to it.source, it) }
        /** Stands in for Room's rollback, over this table and [levels]. */
        override suspend fun inOneTransaction(block: suspend () -> Unit) {
            val follows = LinkedHashMap(rows)
            val levelled = LinkedHashMap(levels.rows)
            try {
                block()
            } catch (e: Exception) {
                rows.clear()
                rows.putAll(follows)
                levels.rows.clear()
                levels.rows.putAll(levelled)
                throw e
            }
        }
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
        var failOn: String? = null
        override suspend fun set(entry: SymbolAlertEntity) { rows[entry.symbol] = entry }
        override suspend fun setMissing(entry: SymbolAlertEntity) {
            check(entry.symbol != failOn) { "disk full" }
            rows.putIfAbsent(entry.symbol, entry)
        }
        override suspend fun remove(symbol: String) { rows.remove(symbol) }
    }

    private class Phone {
        val levels = Levels()
        val list = Watchlist(levels)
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

        assertEquals(FollowedRestore(stocks = 3, alerts = 2), new.restore(old().export()))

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

        assertEquals(FollowedRestore(stocks = 2, alerts = 1), new.restore(old().export()))

        assertEquals(mapOf("INFY" to "WATCHING", "ITC" to "HOLDING", "BEL" to "WATCHING", "TCS" to "LEVERAGED"), new.tiers())
        // INFY had no level here, so the file's is added; WIPRO keeps the phone's.
        assertEquals(mapOf("WIPRO" to "SILENT", "INFY" to "SILENT"), new.alerts())
        assertEquals(FollowedRestore(), new.restore(old().export()))
    }

    @Test
    fun `a tier from a newer build is kept as written and an unknown alert level is left out`() {
        val new = Phone()

        assertEquals(FollowedRestore(stocks = 1), new.restore("NEWCO\tFUTURE\t5\tLOUDER\textra\n\n\t\t\t"))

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
        assertEquals(FollowedRestore(), new.restore(BackupJson.books(before)[FollowedBackup.NAME].orEmpty()))
        assertEquals(mapOf("ITC" to "HOLDING"), new.tiers())
    }

    @Test
    fun `a restore says what it added and left out`() {
        fun note(followed: FollowedRestore) = TradeBooks.restoredNote(0, 0, followed = followed)

        assertEquals("", note(FollowedRestore()))
        assertEquals(". Followed stocks added: 3", note(FollowedRestore(stocks = 3)))
        assertEquals(". Alert levels added: 2", note(FollowedRestore(alerts = 2)))
        assertEquals(
            ". Followed stocks added: 500, alert levels added: 1. Followed stocks left out: 4 (a file brings at most 500)",
            note(FollowedRestore(stocks = 500, alerts = 1, leftOut = 4)),
        )
    }

    @Test
    fun `a restore that fails part way leaves the phone as it was`() {
        val new = Phone().apply {
            follow("ITC", "HOLDING")
            levels.failOn = "WIPRO"
        }

        assertThrows(IllegalStateException::class.java) { new.restore(old().export()) }

        assertEquals(mapOf("ITC" to "HOLDING"), new.tiers())
        assertEquals(emptyMap<String, String>(), new.alerts())
    }

    @Test
    fun `a second restore adds a level missing from a followed stock`() {
        val new = Phone()
        new.restore(old().export())
        runBlocking { new.levels.remove("INFY") }

        assertEquals(FollowedRestore(alerts = 1), new.restore(old().export()))

        assertEquals(mapOf("INFY" to "SILENT", "WIPRO" to "ALL"), new.alerts())
    }

    @Test
    fun `lines for one symbol are merged`() {
        val new = Phone()

        new.restore("BEL\tWATCHING\t1\t\nbel\tLEVERAGED\t2\tSILENT\nBEL\tHOLDING\t3\tALL\nBEL\tFUTURE\t4\t")

        assertEquals(mapOf("BEL" to "LEVERAGED"), new.tiers())
        assertEquals(mapOf("BEL" to "SILENT"), new.alerts())
        assertEquals(2L, new.list.rows.getValue("BEL" to "MANUAL").addedAt)
    }

    @Test
    fun `follows past the cap are left out whole and stay out`() {
        val file = (1..FollowedBackup.MAX_FOLLOWS + 2).joinToString("\n") { "S$it\tWATCHING\t1\tALL" }
        val new = Phone()
        val cap = FollowedBackup.MAX_FOLLOWS

        assertEquals(FollowedRestore(stocks = cap, alerts = cap, leftOut = 2), new.restore(file))
        assertEquals(FollowedRestore(leftOut = 2), new.restore(file))
        assertEquals(cap, new.tiers().size)
        assertEquals(cap, new.alerts().size)
    }
}
