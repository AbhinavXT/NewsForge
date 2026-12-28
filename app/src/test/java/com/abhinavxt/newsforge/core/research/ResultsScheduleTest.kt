package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ResultsScheduleTest {
    private fun at(day: LocalDate, hour: Int = 12) = day.atTime(hour, 0).atZone(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()

    private val today = LocalDate.of(2026, 10, 8)
    private val now = at(today)
    private fun meeting(offset: Long) = listOf(ResultsMeeting(at(today.plusDays(offset)), at(today.minusDays(20))))

    private fun due(
        meetings: Map<String, List<ResultsMeeting>>,
        followed: Set<String> = meetings.keys,
        reported: Set<String> = emptySet(),
        asked: Map<String, Long> = emptyMap(),
        done: Set<String> = emptySet(),
    ) = ResultsSchedule.due(followed, meetings, reported, { asked[it] ?: 0L }, { it in done }, now)

    @Test
    fun `from the day before the meeting to three days after`() {
        val meetings = listOf(-4L, -3L, 0L, 1L, 2L).associate { "D$it" to meeting(it) }
        assertEquals(setOf("D-3", "D0", "D1"), due(meetings).toSet())
    }

    @Test
    fun `only followed companies, or ones whose results are in the news`() {
        assertEquals(listOf("B"), due(mapOf("A" to meeting(0)), followed = setOf("B", "C"), reported = setOf("B", "Z")))
    }

    @Test
    fun `once an hour, not once held, six a run and the longest waiting first`() {
        val all = ('A'..'J').map { it.toString() }.toSet()
        val asked = mapOf("A" to now - 30 * 60_000, "B" to now - 2 * ResultsSchedule.ASK_GAP_MS)
        assertEquals(listOf("D", "E", "F", "G", "H", "I"), due(emptyMap(), all, reported = all, asked = asked, done = setOf("C")))
        assertEquals(listOf("B"), due(emptyMap(), setOf("A", "B", "C"), reported = all, asked = asked, done = setOf("C")))
    }
}
