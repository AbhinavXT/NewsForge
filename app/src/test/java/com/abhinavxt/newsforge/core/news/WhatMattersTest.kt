package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.CompanySize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class WhatMattersTest {

    private val now = START + 10 * DAY

    private fun entry(
        title: String,
        category: Category = Category.ORDER_WIN,
        at: Long = START,
        sites: Int = 2,
        filings: Int = 0,
        minor: Boolean = false,
        detail: String? = null,
        kind: FeedKind = FeedKind.RSS,
        tags: List<String> = emptyList(),
    ): NewsEvent {
        val v = story(title, at, category = category, kind = kind, detail = detail, tags = tags)
        return NewsEvent(listOf(v), v, category, at, at, sites, filings, minor)
    }

    private val filler = (1..6).map { entry("Weather note $it", Category.OTHER, sites = 1) }
    private val anchor = entry("BEL lands a big job", sites = 3, at = START - DAY)

    /** Whether [e] is picked beside an entry that surely is, in a list long enough to need picks. */
    private fun picked(e: NewsEvent) = e in WhatMatters.of(filler + anchor + e, "BEL", null, now, LEXICON)

    @Test
    fun `an entry with two sites, a filing or a figure qualifies`() {
        assertEquals(true, picked(entry("BEL lands a job")))
        assertEquals(true, picked(entry("BEL lands a job", sites = 0, filings = 1, kind = FeedKind.NSE_ANNOUNCEMENT, tags = listOf("BEL"))))
        assertEquals(true, picked(entry("BEL lands a Rs 40 crore job", sites = 1)))
        assertEquals(true, picked(entry("BEL lifts its stake by 3%", sites = 1)))
        assertEquals(true, picked(entry("BEL Q2 numbers rated", Category.RATING, sites = 1)))
        assertEquals(false, picked(entry("BEL chief tells staff to take care", Category.REGULATORY, sites = 1)))
    }

    @Test
    fun `old, minor, broker, calendar and other companies' entries are left out`() {
        assertEquals(false, picked(entry("BEL lands a job", at = now - 31 * DAY)))
        assertEquals(false, picked(entry("BEL lands a job", minor = true)))
        assertEquals(false, picked(entry("Jefferies says buy BEL", Category.ORDER_WIN)))
        assertEquals(false, picked(entry("BEL meets", kind = FeedKind.NSE_CORP_ACTION, filings = 1, tags = listOf("BEL"))))
        assertEquals(false, picked(entry("Infosys lands a job for BEL")))
        assertEquals(false, picked(entry("A supplier lands a job")))
    }

    @Test
    fun `kinds decide what else is needed`() {
        for (category in Category.entries) {
            val wide = entry("BEL tells of something worth Rs 40 crore", category, sites = 3)
            val narrow = entry("BEL tells of something worth Rs 40 crore", category, sites = 2)
            val never = category in setOf(Category.MACRO, Category.COMMODITY, Category.GLOBAL, Category.GEOPOLITICS, Category.PRICE_TARGET, Category.RESULTS)
            val needsWide = category == Category.POLICY || category == Category.OTHER
            assertEquals(category.name, !never, picked(wide))
            assertEquals(category.name, !never && !needsWide, picked(narrow))
        }
        assertEquals(true, picked(entry("BEL Q2 net profit rises", Category.RESULTS)))
        assertEquals(false, picked(entry("BEL Q2 results preview", Category.RESULTS)))
    }

    @Test
    fun `the top five by score are shown newest first`() {
        val orders = (1..6).map { entry("BEL lands job $it", at = START + it * HOUR, sites = 2) }
        val probe = entry("BEL faces a probe", Category.REGULATORY, at = START)
        val picks = WhatMatters.of(filler + orders + probe, "BEL", null, now, LEXICON)
        // The oldest order loses the tie.
        assertEquals(orders.drop(2).reversed() + probe, picks)
    }

    @Test
    fun `size against the company lifts a big order above a heavier kind`() {
        val big = entry("BEL bags Rs 900 crore order", sites = 1)
        val dollars = entry("BEL bags \$900 million order", sites = 1, at = START + HOUR)
        val deals = (1..5).map { entry("BEL to merge unit $it", Category.MERGER, sites = 2, at = START - it * HOUR) }
        val picks = WhatMatters.of(filler + deals + big + dollars, "BEL", CompanySize(5_000.0, 2_000.0), now, LEXICON)
        assertEquals(true, big in picks)
        assertEquals(false, dollars in picks)
    }

    @Test
    fun `nothing is singled out of a short list or a lone pick`() {
        val two = listOf(anchor, entry("BEL lands a job"))
        assertEquals(emptyList<NewsEvent>(), WhatMatters.of(two + filler.take(3), "BEL", null, now, LEXICON))
        assertEquals(2, WhatMatters.of(two + filler.take(4), "BEL", null, now, LEXICON).size)
        assertEquals(emptyList<NewsEvent>(), WhatMatters.of(filler + anchor, "BEL", null, now, LEXICON))
    }

    private fun at(day: Int, hour: Int, minute: Int = 0) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(MarketClock.ZONE).toInstant().toEpochMilli()

    private fun bar(day: Int, close: Double) =
        Candle(MarketClock.openMillis(LocalDate.of(2026, 12, day)), close, close, close, close, 0.0)

    // 14 December 2026 is a Monday.
    private val bars = listOf(bar(11, 100.0), bar(14, 102.0), bar(15, 99.0))

    private fun move(storyAt: Long, now: Long = at(18, 12), today: Double? = 9.0, daily: List<Candle> = bars) =
        WhatMatters.move(entry("BEL lands a job", at = storyAt), daily, today, now)

    @Test
    fun `the move is that of the first session that could react`() {
        assertEquals(2.0, move(at(14, 14))!!.percent, 1e-9)
        assertEquals(false, move(at(14, 14))!!.soFar)
        assertEquals(-2.94, move(at(14, 16))!!.percent, 0.01)
        // A weekend story is Monday's.
        assertEquals(2.0, move(at(12, 10))!!.percent, 1e-9)
    }

    @Test
    fun `without a bar on both sides there is no figure`() {
        assertNull(move(at(11, 10)))
        assertNull(move(at(16, 10)))
        assertNull(move(at(14, 10), daily = emptyList()))
    }

    @Test
    fun `an open session says so far`() {
        assertEquals(DayMove(9.0, soFar = true), move(at(18, 10), now = at(18, 12)))
        assertEquals(DayMove(9.0, soFar = true), move(at(17, 16), now = at(18, 12)))
        assertNull(move(at(18, 10), today = null))
        // Before the open the quote is the day before's, and after the bell the next session has not begun.
        assertNull(move(at(18, 8), now = at(18, 9)))
        assertNull(move(at(18, 16), now = at(18, 17)))
    }

    @Test
    fun `each pick with bars on both sides gets its figure, and the quote stands for today`() {
        fun pick(title: String, at: Long) = entry("BEL $title", at = at)
        val past = pick("lands a job", at(14, 11))
        val running = pick("lands another job", at(16, 11))
        fun quote(day: Int, hour: Int) = DeskPayload("BEL", "quote", at(day, hour), ltp = 103.95, previousClose = 99.0)

        val open = WhatMatters.moves(listOf(past, running), bars, quote(16, 11), at(16, 12))
        assertEquals(2.0, open.getValue(past.key).percent, 1e-9)
        assertEquals(DayMove(5.0, soFar = true), open.getValue(running.key).let { it.copy(percent = Math.round(it.percent * 10) / 10.0) })
        // Yesterday's quote says nothing of today.
        assertNull(WhatMatters.moves(listOf(running), bars, quote(15, 15), at(16, 12))[running.key])
        // After the close the quote's session is the day's bar, which the history may not hold yet.
        val shut = WhatMatters.moves(listOf(running), bars, quote(16, 15), at(16, 18)).getValue(running.key)
        assertEquals(5.0, shut.percent, 1e-9)
        assertEquals(false, shut.soFar)
    }
}
