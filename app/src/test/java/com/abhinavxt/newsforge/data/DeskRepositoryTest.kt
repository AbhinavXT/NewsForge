package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskCommands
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

    private class FakeDao : DeskDao {
        val rows = LinkedHashMap<String, DeskMessageEntity>()
        override fun observeRecent(limit: Int): Flow<List<DeskMessageEntity>> =
            flowOf(rows.values.sortedByDescending { it.receivedAt }.take(limit))
        override fun observeUnreadCount(): Flow<Int> = flowOf(rows.values.count { !it.read })
        override suspend fun insertAll(messages: List<DeskMessageEntity>) =
            messages.map { if (rows.putIfAbsent(it.id, it) == null) 1L else -1L }
        override suspend fun markAllRead() = Unit
        override suspend fun pruneOlderThan(cutoff: Long) = 0
    }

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
    fun `rows an older version stored stay out of the log`() = runBlocking {
        dao.rows["abc123"] = DeskMessageEntity("abc123", "topic", "Old", "bridge message", 3, "", null, 2_000L)
        log.add(listOf(notice))
        assertEquals(listOf("app:price#1"), log.recent().first().map { it.id })
        assertTrue("abc123" in dao.rows)
    }

    @Test
    fun `a command files the line and its answer, answer first`() = runBlocking {
        log.command("help")
        val shown = log.recent().first()
        assertEquals(listOf(DeskCommands.answer("help"), "help"), shown.map { it.body })
        assertTrue(dao.rows.values.all { it.read })
    }

    @Test
    fun `only help is known so far`() {
        assertTrue(DeskCommands.answer(" /HELP ").startsWith("help:"))
        assertEquals("Unknown command \"price BEL\". Only help works so far.", DeskCommands.answer(" price BEL "))
    }
}
