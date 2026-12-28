package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.data.db.DeskDao
import com.abhinavxt.newsforge.data.db.DeskMessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskRepositoryTest {

    private val dao = FakeDao()
    private val log = DeskRepository(dao, clock = { 1_000L })
    private val notice = DeskNotice("price#1", "Price", "BEL is above 400", "Now 401")

    @Test
    fun `a notice is stored under the app's prefix and returned only the first time`() = runBlocking {
        assertEquals(listOf(notice), log.add(listOf(notice, notice)))
        assertTrue(log.add(listOf(notice)).isEmpty())
        assertEquals(listOf("app:price#1"), dao.rows.keys.toList())
    }

    @Test
    fun `a notice keeps the stocks its words name, in the title too`() = runBlocking {
        log.add(listOf(DeskNotice("set#1", "Set-up", "M&M: breakout", "Above HAL's level", listOf("M&M", "HAL", "BEL", "M"))))
        assertEquals("M&M,HAL", dao.rows.values.single().tags)
        assertEquals(listOf("M&M", "HAL"), log.recent().first().single().symbols)
    }

    @Test
    fun `a row stored before notices named stocks still shows`() = runBlocking {
        dao.rows["app:old"] = DeskMessageEntity("app:old", "Price", "BEL is above 400", "Now 401", 3, "", null, 500L)
        val shown = log.recent().first().single()
        assertEquals(emptyList<String>(), shown.symbols)
        assertEquals(null, shown.chart)
    }

    @Test
    fun `rows an older version stored stay out of the log`() = runBlocking {
        dao.rows["abc123"] = DeskMessageEntity("abc123", "topic", "Old", "bridge message", 3, "", null, 2_000L)
        log.add(listOf(notice))
        assertEquals(listOf("app:price#1"), log.recent().first().map { it.id })
        assertTrue("abc123" in dao.rows)
    }

    @Test
    fun `an answer is filed above its question, with its names`() = runBlocking {
        val key = log.question("price BEL")
        log.answer(key, "price BEL", DeskAnswer("BEL 410", listOf("BEL"), "BEL"))
        val shown = log.recent().first()
        assertEquals(listOf("app:answer#1000", "app:command#1000"), shown.map { it.id })
        assertEquals(listOf("BEL"), shown.first().symbols)
        assertEquals("BEL", shown.first().chart)
        assertTrue(dao.rows.values.all { it.read })
    }

    @Test
    fun `two questions in one millisecond get their own keys`() = runBlocking {
        assertEquals(listOf("1000", "1001"), listOf(log.question("help"), log.question("help")))
        assertEquals(2, dao.rows.size)
    }
}

internal class FakeDao : DeskDao {
    val rows: MutableMap<String, DeskMessageEntity> = java.util.Collections.synchronizedMap(LinkedHashMap())
    override fun observeRecent(limit: Int): Flow<List<DeskMessageEntity>> =
        flowOf(rows.values.sortedByDescending { it.receivedAt }.take(limit))
    override fun observeUnreadCount(): Flow<Int> = flowOf(rows.values.count { !it.read })
    override suspend fun insertAll(messages: List<DeskMessageEntity>) =
        messages.map { if (rows.putIfAbsent(it.id, it) == null) 1L else -1L }
    override suspend fun markAllRead() = Unit
    override suspend fun pruneOlderThan(cutoff: Long) = 0
}
