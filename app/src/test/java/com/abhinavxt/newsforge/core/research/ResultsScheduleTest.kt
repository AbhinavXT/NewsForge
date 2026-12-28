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
        reported: Map<String, Long> = emptyMap(),
        asked: Map<String, Long> = emptyMap(),
        done: Set<String> = emptySet(),
        at: Long = now,
    ) = ResultsSchedule.due(followed, meetings, reported, { asked[it] ?: 0L }, { it in done }, at).map { it.symbol }

    @Test
    fun `from the day before the meeting to three days after`() {
        val meetings = listOf(-4L, -3L, 0L, 1L, 2L).associate { "D$it" to meeting(it) }
        assertEquals(setOf("D-3", "D0", "D1"), due(meetings).toSet())
    }

    @Test
    fun `only followed companies, or ones whose results are in the news`() {
        assertEquals(listOf("B"), due(mapOf("A" to meeting(0)), followed = setOf("B", "C"), reported = mapOf("B" to now, "Z" to now)))
    }

    @Test
    fun `not once held, six a run and the longest waiting first`() {
        val all = ('A'..'J').map { it.toString() }.toSet()
        val reported = all.associateWith { now }
        val asked = mapOf("A" to now - 30 * 60_000, "B" to now - 2 * ResultsSchedule.ASK_GAP_MS)
        assertEquals(listOf("D", "E", "F", "G", "H", "I"), due(emptyMap(), all, reported, asked, done = setOf("C")))
        assertEquals(listOf("B"), due(emptyMap(), setOf("A", "B", "C"), reported, asked, done = setOf("C")))
    }

    private fun askedAgo(minutes: Long, meetings: Map<String, List<ResultsMeeting>>, at: Long, reported: Map<String, Long> = emptyMap()) =
        due(meetings, setOf("A"), reported, mapOf("A" to at - minutes * 60_000), at = at).isNotEmpty()

    @Test
    fun `overnight only busy companies are asked about, and they go first`() {
        val meetings = mapOf("A" to meeting(-2))
        assertEquals(emptyList<String>(), due(meetings, at = at(today, 22)))
        assertEquals(emptyList<String>(), due(meetings, at = at(today, 7)))
        assertEquals(listOf("A"), due(meetings, at = at(today, 8)))
        assertEquals(listOf("B"), due(meetings, setOf("A", "B"), mapOf("B" to at(today, 20)), at = at(today, 23)))
        assertEquals(listOf("B", "A"), due(meetings, setOf("A", "B"), mapOf("B" to now), mapOf("B" to 1L)))
    }

    @Test
    fun `hourly for six hours after a story, else every four`() {
        val none = emptyMap<String, List<ResultsMeeting>>()
        val story = mapOf("A" to at(today, 12))
        assertEquals(true, askedAgo(60, none, at(today, 17), story))
        assertEquals(false, askedAgo(59, none, at(today, 17), story))
        assertEquals(false, askedAgo(239, none, at(today, 18), story))
        assertEquals(true, askedAgo(240, none, at(today, 18), story))
    }

    @Test
    fun `hourly on the meeting's afternoon, else every four hours of the window`() {
        val meetings = mapOf("A" to listOf(ResultsMeeting(at(today, 0), at(today.minusDays(20)))))
        assertEquals(false, askedAgo(60, meetings, at(today, 13)))
        assertEquals(true, askedAgo(60, meetings, at(today, 14)))
        assertEquals(true, askedAgo(60, meetings, at(today, 19)))
        assertEquals(false, askedAgo(60, meetings, at(today, 20)))
        assertEquals(false, askedAgo(60, meetings, at(today.plusDays(1), 15)))
        assertEquals(true, askedAgo(240, meetings, at(today.plusDays(1), 15)))
    }
}
