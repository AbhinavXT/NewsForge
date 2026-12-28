package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.AlertType
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.core.summary.RungAlert
import com.abhinavxt.newsforge.core.summary.WeekMove
import com.abhinavxt.newsforge.data.WeeklyReviewRepository
import com.abhinavxt.newsforge.data.WeeklySources
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

class WeeklyReviewStepTest {

    @get:Rule val folder = TemporaryFolder()

    private val monday = LocalDate.of(2026, 3, 2)
    private val sunday = monday.plusDays(6)
    private var now = at(sunday, 18, 30)
    private var followed = setOf("ITC")
    private var log = emptyList<RungAlert>()
    private val posted = ArrayList<List<String>>()
    private var accepts = true
    private var mutes = emptyList<MuteRule>()
    private var shares = emptyMap<String, Double>()

    private fun at(day: LocalDate, hour: Int, minute: Int = 0) = day.atTime(hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private fun bar(day: LocalDate, close: Double) = Candle(at(day, 9, 15), close, close, close, close, 1.0)

    private val sources = object : WeeklySources {
        override suspend fun stocks() = followed to shares
        override suspend fun bars(symbols: Set<String>) = mapOf("ITC" to listOf(bar(monday.minusDays(3), 100.0), bar(monday.plusDays(4), 110.0)))
        override suspend fun muteRules() = mutes
        override suspend fun priceEvents() = emptyList<PriceEvent>()
        override suspend fun alerts() = log
        override suspend fun meetings() = emptyMap<String, List<ResultsMeeting>>()
        override suspend fun dividends() = emptyMap<String, ShareEvents>()
        override suspend fun ipos() = emptyList<IpoListing>()
    }

    private fun repository() = WeeklyReviewRepository(folder.root, sources) { now }

    private fun run(
        repository: WeeklyReviewRepository = repository(),
        settings: AlertSettings = AlertSettings(),
        weeklyOn: Boolean = true,
    ) = runBlocking { weeklyReview(repository, settings, weeklyOn, now) { if (accepts) posted += it; accepts } }

    @Test fun `once a week, also after a restart, and kept for the screen`() = runBlocking {
        run()
        now = at(sunday, 19)
        run()
        assertEquals(1, posted.size)
        assertEquals("Up: ITC +10.0%", posted.single().first())
        assertEquals(monday, repository().saved()!!.weekOf)
        now = at(sunday.plusWeeks(1), 18, 30)
        run()
        assertEquals(monday.plusWeeks(1), repository().saved()!!.weekOf)
    }

    @Test fun `nothing with alerts off or the weekly one off`() {
        run(settings = AlertSettings(enabled = false))
        run(weeklyOn = false)
        assertEquals(0, posted.size)
    }

    @Test fun `quiet hours hold it, and it goes when they end`() {
        now = at(sunday, 23)
        run()
        assertEquals(0, posted.size)
        now = at(sunday.plusDays(1), 7)
        run()
        assertEquals(1, posted.size)
    }

    @Test fun `a refused one is tried again`() {
        accepts = false
        run()
        accepts = true
        run()
        assertEquals(1, posted.size)
    }

    @Test fun `a muted stock is not named, but its holding still counts`() = runBlocking {
        shares = mapOf("ITC" to 10.0)
        mutes = listOf(MuteRule(MuteKind.SYMBOL, "itc"))
        run()
        assertEquals(listOf("Your holdings +10.0% on the week"), posted.single())
        assertEquals(emptyList<WeekMove>(), repository().saved()!!.moves)
    }

    @Test fun `no stocks, no notification`() {
        followed = emptySet()
        run()
        assertEquals(0, posted.size)
        runBlocking { assertNull(repository().lastSent()) }
    }

    @Test fun `the log's first day is the first sync's, or an older entry's`() = runBlocking {
        now = at(monday.plusDays(2), 10)
        run()
        now = at(sunday, 18, 30)
        assertEquals(monday.plusDays(2), repository().refresh().alerts.since)
        log = listOf(RungAlert(at(monday.minusDays(2), 10), AlertType.RESULTS, listOf("ITC"), "ITC results"))
        assertNull(repository().refresh().alerts.since)
    }
}
