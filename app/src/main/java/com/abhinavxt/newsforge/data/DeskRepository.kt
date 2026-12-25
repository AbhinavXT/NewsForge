package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskCommands
import com.abhinavxt.newsforge.core.desk.DeskMessage
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.desk.DeskNotices
import com.abhinavxt.newsforge.data.db.DeskDao
import com.abhinavxt.newsforge.data.db.DeskMessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** The Desk tab's log: what the app itself noticed, and what was typed there. */
class DeskRepository(
    private val deskDao: DeskDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun recent(limit: Int = 200): Flow<List<DeskMessage>> = deskDao.observeRecent(limit).map { rows ->
        rows.filter { DeskNotices.owns(it.id) }
            .map { DeskMessage(it.id, it.topic, it.title, it.body, it.receivedAt) }
    }

    fun unreadCount(): Flow<Int> = deskDao.observeUnreadCount()

    suspend fun markAllRead() = deskDao.markAllRead()

    /** Logs what has not been logged before, and returns just those. */
    suspend fun add(notices: List<DeskNotice>): List<DeskNotice> {
        if (notices.isEmpty()) return emptyList()
        val now = clock()
        val rowIds = deskDao.insertAll(notices.map { row(it, now, read = false) })
        deskDao.pruneOlderThan(now - KEEP_MS)
        return notices.filterIndexed { i, _ -> rowIds.getOrNull(i)?.let { it != -1L } == true }
    }

    /** Files a typed line and its answer. */
    suspend fun command(line: String) {
        val now = clock()
        deskDao.insertAll(
            listOf(
                row(DeskNotice("command#$now", "You", null, line), now, read = true),
                // A millisecond later, so newest first puts the answer above its question.
                row(DeskNotice("answer#$now", "Answer", null, DeskCommands.answer(line)), now + 1, read = true),
            )
        )
    }

    private fun row(notice: DeskNotice, at: Long, read: Boolean) = DeskMessageEntity(
        id = DeskNotices.id(notice.key),
        topic = notice.tag,
        title = notice.title,
        body = notice.body,
        priority = 3,
        tags = "",
        clickUrl = null,
        receivedAt = at,
        read = read,
    )

    private companion object {
        const val KEEP_MS = 30L * 24 * 60 * 60 * 1000
    }
}
