package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskFilter
import com.abhinavxt.newsforge.core.desk.DeskMessage
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.desk.DeskNotices
import com.abhinavxt.newsforge.core.desk.DeskSpans
import com.abhinavxt.newsforge.core.desk.DeskTag
import com.abhinavxt.newsforge.core.desk.answerId
import com.abhinavxt.newsforge.core.desk.questionId
import com.abhinavxt.newsforge.data.db.DeskDao
import com.abhinavxt.newsforge.data.db.DeskMessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.util.concurrent.atomic.AtomicLong

/** The Desk tab's log: what the app itself noticed, and what was typed there. */
class DeskRepository(
    private val deskDao: DeskDao,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** The chip chosen on the tab, held here so that a tapped notification can put it back to all. */
    val filter = MutableStateFlow(DeskFilter.ALL)

    /** The newest [limit] rows under [filter], so that a quiet kind is not crowded out by the others. */
    fun recent(filter: DeskFilter = DeskFilter.ALL, limit: Int = 200): Flow<List<DeskMessage>> = (
        if (filter == DeskFilter.ALL) deskDao.observeRecent(limit) else deskDao.observeRecentOf(filter.tags, limit)
        ).map { rows ->
        rows.filter { DeskNotices.owns(it.id) }
            .map {
                val (symbols, chart) = DeskSpans.decode(it.tags)
                DeskMessage(it.id, it.topic, it.title, it.body, it.receivedAt, symbols, chart, unread = !it.read)
            }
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

    private val lastKey = AtomicLong()

    /** The next question's key: the time, moved on when two share a millisecond. */
    fun newKey(): String {
        val now = clock()
        return lastKey.updateAndGet { maxOf(now, it + 1) }.toString()
    }

    /** Files a line, typed unless [tag] says otherwise, and returns its key. */
    suspend fun question(line: String, key: String = newKey(), tag: DeskTag = DeskTag.YOU): String {
        // What the reader typed they have seen; what ran by itself they have not.
        val row = row(DeskNotice("", tag, null, line), key.toLong(), read = tag == DeskTag.YOU)
        deskDao.insertAll(listOf(row.copy(id = questionId(key))))
        return key
    }

    suspend fun answer(key: String, line: String, answer: DeskAnswer, read: Boolean = true) {
        // At least a millisecond later, so newest first puts the answer above its question.
        val at = maxOf(clock(), key.toLong() + 1)
        val row = row(DeskNotice("", DeskTag.ANSWER, line, answer.text), at, read)
        deskDao.insertAll(listOf(row.copy(id = answerId(key), tags = DeskSpans.encode(answer.symbols, answer.chart))))
    }

    private fun row(notice: DeskNotice, at: Long, read: Boolean) = DeskMessageEntity(
        id = DeskNotices.id(notice.key),
        topic = notice.tag.label,
        title = notice.title,
        body = notice.body,
        priority = 3,
        tags = DeskSpans.encode(DeskSpans.named(notice.symbols, notice.title, notice.body)),
        clickUrl = null,
        receivedAt = at,
        read = read,
    )

    private companion object {
        const val KEEP_MS = 30L * 24 * 60 * 60 * 1000
    }
}
