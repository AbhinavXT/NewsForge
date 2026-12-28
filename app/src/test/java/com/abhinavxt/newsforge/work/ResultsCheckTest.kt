package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.research.QuarterFigures
import com.abhinavxt.newsforge.core.research.ResultFigures
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.ResultsRepository
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.NseFilingsClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime

class ResultsCheckTest {
    @get:Rule val folder = TemporaryFolder()

    private val filed = LocalDateTime.of(2026, 10, 8, 18, 30)
    private var now = ZonedDateTime.parse("2026-10-08T19:00:00+05:30[Asia/Kolkata]")
    private val posted = mutableListOf<String>()
    private val state = FakePreferences()

    private fun figures(year: Int, sales: Double?, net: Double?, consolidated: Boolean = true) =
        QuarterFigures("ABC", LocalDate.of(year, 9, 30), consolidated, filed.withYear(year), sales, null, net, null)

    /** Never asked anything: the figures come from the file. */
    private fun check(vararg held: QuarterFigures): ResultsCheck {
        val dir = folder.newFolder()
        dir.resolve("results.jsonl").writeText(held.joinToString("") { ResultFigures.encode(it) + "\n" })
        val nse = NseFilingsClient(FeedFetcher(OkHttpClient.Builder().addInterceptor { error("no network") }.build()))
        return ResultsCheck(
            ResultsRepository(nse, dir), state,
            post = { _, title, text -> posted.add("$title | $text") },
            clock = { now.toInstant().toEpochMilli() },
        )
    }

    @Test
    fun `stops at the first company NSE does not answer for`() = runBlocking {
        val check = check()
        check.fetch(setOf("ABC", "DEF"), emptyMap(), mapOf("ABC" to 0L, "DEF" to 0L))
        assertEquals(setOf("asked:ABC"), state.all.keys)
    }

    private fun ResultsCheck.run(on: Boolean = true, enabled: Boolean = true, armedAt: Long = 0, muted: Boolean = false) =
        runBlocking { notify(setOf("ABC"), on, AlertSettings(enabled = enabled), armedAt) { _, _ -> muted } }

    @Test
    fun `tells once`() {
        val check = check(figures(2026, 108.0, 103.0), figures(2025, 100.0, 100.0))
        check.run()
        check.run()
        assertEquals(listOf("ABC results filed | ABC Q2: sales +8%, net profit +3% on a year ago"), posted)
    }

    @Test
    fun `an unknown figure is left out, never shown as nothing`() {
        now = now.plusHours(2)
        check(figures(2026, null, 103.0, consolidated = false), figures(2025, 100.0, 100.0, consolidated = false)).run()
        assertEquals(listOf("ABC results filed | ABC Q2: net profit +3% on a year ago (standalone)"), posted)
    }

    @Test
    fun `a standalone filing waits for the group's`() {
        val alone = arrayOf(figures(2026, 50.0, 40.0, consolidated = false), figures(2025, 50.0, 40.0, consolidated = false))
        check(*alone).run()
        assertEquals(emptyList<String>(), posted)
        check(*alone, figures(2026, 108.0, 103.0), figures(2025, 100.0, 100.0)).run()
        assertEquals(listOf("ABC results filed | ABC Q2: sales +8%, net profit +3% on a year ago"), posted)
    }

    @Test
    fun `waits out quiet hours`() {
        val check = check(figures(2026, 108.0, 103.0), figures(2025, 100.0, 100.0))
        now = now.withHour(23)
        check.run()
        assertEquals(emptyList<String>(), posted)
        now = now.plusHours(8)
        check.run()
        assertEquals(1, posted.size)
    }

    @Test
    fun `what was turned off or muted does not ring later`() {
        val held = arrayOf(figures(2026, 108.0, 103.0), figures(2025, 100.0, 100.0))
        for (turnedOff in listOf<ResultsCheck.() -> Unit>({ run(on = false) }, { run(enabled = false) }, { run(muted = true) })) {
            state.edit().clear().apply()
            val check = check(*held)
            check.turnedOff()
            check.run()
        }
        assertEquals(emptyList<String>(), posted)
    }

    @Test
    fun `old filings and those from before alerts were on are not news`() {
        val check = check(figures(2026, 108.0, 103.0))
        check.run(armedAt = now.toInstant().toEpochMilli())
        now = now.plusDays(4)
        check.run()
        assertEquals(emptyList<String>(), posted)
    }

    @Test
    fun `gives a missing year-ago a while to arrive`() {
        val check = check(figures(2026, 108.0, 103.0))
        check.run()
        assertEquals(emptyList<String>(), posted)
        now = now.plusHours(2)
        check.run()
        assertEquals(listOf("ABC results filed | ABC Q2: results filed, year-ago not available"), posted)
    }
}
