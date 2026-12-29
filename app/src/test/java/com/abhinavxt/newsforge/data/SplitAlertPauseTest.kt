package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.data.db.PriceAlertDao
import com.abhinavxt.newsforge.data.db.PriceAlertEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An alert set before a share split up stays quiet until its level is confirmed. */
class SplitAlertPauseTest {

    private val dao = Dao()
    private val split = SplitAlerts(FakePreferences())
    private val repo = PriceAlertRepository(dao, splitAlerts = split)

    /** A level set on TATAMOTORS, marked as the rename leaves it. */
    private suspend fun marked(): Long = repo.add("TMPV", PriceAlertKind.BELOW, 800.0).also { split.add(listOf(it)) }

    private suspend fun checked() = repo.armed().map { it.id }

    @Test
    fun aMarkedAlertIsNotCheckedUntilItIsConfirmed() = runBlocking {
        val id = marked()
        val other = repo.add("TCS", PriceAlertKind.BELOW, 800.0)
        assertEquals(listOf(other), checked())
        assertTrue(repo.alertsFor("TMPV").first().single().paused)

        repo.rearm(id)
        assertEquals(listOf(id, other), checked())
        val item = repo.alertsFor("TMPV").first().single()
        assertTrue(item.armed)
        assertEquals(800.0, item.rule.threshold, 0.0)
    }

    @Test
    fun deletingAnAlertClearsItsMark() = runBlocking {
        repo.remove(marked())
        assertTrue(split.ids().isEmpty())
    }

    @Test
    fun aMarkWhoseAlertIsGoneDoesNoHarm() = runBlocking {
        split.add(listOf(99))
        val id = repo.add("TCS", PriceAlertKind.ABOVE, 5.0)
        assertEquals(listOf(id), checked())
        repo.rearm(98)
        repo.remove(99)
        assertEquals(listOf(id), checked())
        assertTrue(split.ids().isEmpty())
    }

    @Test
    fun aPausedAlertPutBackIsStillPaused() = runBlocking {
        val id = repo.add("TMPV", PriceAlertKind.BELOW, 800.0, checkLevel = true)
        assertEquals(setOf(id), split.ids())
        assertTrue(checked().isEmpty())
    }

    private class Dao : PriceAlertDao {
        private val rows = MutableStateFlow(emptyList<PriceAlertEntity>())
        private var next = 1L
        override fun observeAll(): Flow<List<PriceAlertEntity>> = rows
        override fun observeFor(symbol: String) = rows.map { all -> all.filter { it.symbol == symbol } }
        override suspend fun armed() = rows.value.filter { it.triggeredAt == null }
        override suspend fun add(alert: PriceAlertEntity): Long = next++.also { rows.value = rows.value + alert.copy(id = it) }
        override suspend fun markTriggered(id: Long, at: Long, price: Double) = 0
        override suspend fun remove(id: Long) {
            rows.value = rows.value.filterNot { it.id == id }
        }
        override suspend fun rearm(id: Long) {
            rows.value = rows.value.map { if (it.id == id) it.copy(triggeredAt = null, triggeredPrice = null) else it }
        }
    }
}
