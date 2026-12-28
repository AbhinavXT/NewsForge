package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.notify.AlertLog
import com.abhinavxt.newsforge.core.notify.AlertType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AlertLogRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val day = 24 * 60 * 60 * 1000L
    private var now = 100 * day

    private val file by lazy { File(folder.root, "alert_log.jsonl") }

    private fun repository() = AlertLogRepository(file, clock = { now }, warn = { _, _ -> })

    private fun all(r: AlertLogRepository) = r.entries(0L, Long.MAX_VALUE).map { it.title }

    private fun written() = file.readLines().filter { it.isNotBlank() }

    @Test
    fun whatIsRecordedIsStillThereNextTime() {
        repository().record(AlertType.PRICE, listOf("ITC"), "one")
        assertEquals(listOf("one"), all(repository()))
    }

    @Test
    fun aTornOrDamagedLineCostsOnlyItself() {
        repository().record(AlertType.PRICE, emptyList(), "one")
        file.appendText("\nrubbish\n{\"at\":1,\"k\":\"PR")
        val again = repository()
        again.record(AlertType.PRICE, emptyList(), "two")
        assertEquals(listOf("one", "two"), all(again))
        assertEquals(listOf("one", "two"), all(repository()))
        assertEquals(2, written().size)
    }

    @Test
    fun oldEntriesAreDroppedFromTheFileOnLoad() {
        repository().record(AlertType.PRICE, emptyList(), "old")
        now += (AlertLog.KEEP_DAYS + 1) * day
        repository().record(AlertType.PRICE, emptyList(), "new")
        assertEquals(listOf("new"), all(repository()))
        assertEquals(1, written().size)
    }

    @Test
    fun theFileDoesNotGrowWithoutEnd() {
        val r = repository()
        repeat(AlertLog.MAX_ENTRIES + 250) { r.record(AlertType.STORY, emptyList(), "n$it") }
        assertTrue(written().size <= AlertLog.MAX_ENTRIES + 100)
        assertEquals("n${AlertLog.MAX_ENTRIES + 249}", all(repository()).last())
        assertEquals(AlertLog.MAX_ENTRIES, all(repository()).size)
    }

    @Test
    fun aFileThatCannotBeWrittenDoesNotThrow() {
        file.mkdirs()
        val r = repository()
        r.record(AlertType.PRICE, emptyList(), "one")
        assertEquals(listOf("one"), all(r))
    }
}
