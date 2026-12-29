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
        WhatMatters.move(entry("BEL lands a job", at = storyAt), daily, today?.let { quoteNow(now, it) }, now)

    /** A quote taken at [now] with that change on the day, from the close before it in [bars]. */
    private fun quoteNow(now: Long, percent: Double): DeskPayload {
        val base = bars.last { it.openTimeMillis < MarketClock.openMillis(dayOf(now)) }.close
        return DeskPayload("BEL", "quote", now, ltp = base * (1 + percent / 100), previousClose = base)
    }

    private fun dayOf(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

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
        fun soFar(words: DayMove?) = words!!.let { assertEquals(9.0, it.percent, 1e-9); assertEquals("so far today", it.words) }
        soFar(move(at(16, 10), now = at(16, 12)))
        soFar(move(at(15, 16), now = at(16, 12)))
        assertNull(move(at(16, 10), now = at(16, 12), today = null))
        // Before the open the quote is the day before's, and after the bell the next session has not begun.
        assertNull(move(at(16, 8), now = at(16, 9)))
        assertNull(move(at(16, 16), now = at(16, 17)))
    }

    @Test
    fun `a move on a later day than the story says next trading day`() {
        assertEquals("that day", move(at(14, 14))!!.words)
        assertEquals("next trading day", move(at(14, 16))!!.words)
        assertEquals("next trading day", move(at(12, 10))!!.words)
    }

    @Test
    fun `a missing bar borrows no other day's`() {
        val gap = listOf(bar(11, 100.0), bar(15, 99.0))
        assertNull(move(at(14, 10), daily = gap))
        // Nor may the move span the missing day.
        assertNull(move(at(15, 10), daily = gap))
        assertEquals(-2.94, move(at(15, 10))!!.percent, 0.01)
    }

    @Test
    fun `a finished day is read from its bar or from a quote taken after the close`() {
        val story = entry("BEL lands a job", at = at(16, 10))
        fun quote(hour: Int, previous: Double = 99.0) = DeskPayload("BEL", "quote", at(16, hour), ltp = 103.95, previousClose = previous)

        // Stuck at 11:00.
        assertNull(WhatMatters.move(story, bars, quote(11), at(17, 12)))
        assertEquals(5.0, WhatMatters.move(story, bars, quote(16), at(17, 12))!!.percent, 1e-9)
        assertEquals(1.0, WhatMatters.move(story, bars + bar(16, 99.99), quote(11), at(17, 12))!!.percent, 1e-9)
    }

    @Test
    fun `bars that a split has left behind give no figure`() {
        val story = entry("BEL lands a job", at = at(16, 10))
        fun quote(previous: Double) = DeskPayload("BEL", "quote", at(16, 16), ltp = 50.0, previousClose = previous)

        assertNull(WhatMatters.move(story, bars + bar(16, 50.0), quote(49.5), at(16, 18)))
        assertNull(WhatMatters.move(story, bars, quote(49.5), at(16, 12)))
        // Within a paise or two the two agree.
        assertEquals(-49.5, WhatMatters.move(story, bars + bar(16, 50.0), quote(99.5), at(16, 18))!!.percent, 0.1)
    }

    @Test
    fun `an amount that is tiny for the company neither qualifies an event nor lifts it`() {
        fun picked(e: NewsEvent, size: CompanySize?) = e in WhatMatters.of(filler + anchor + e, "BEL", size, now, LEXICON)
        val small = entry("BEL fined Rs 2 lakh", Category.REGULATORY)
        val real = entry("BEL fined Rs 20 crore", Category.REGULATORY)
        assertEquals(false, picked(small, null))
        assertEquals(true, picked(real, null))
        val large = CompanySize(700_000.0, null)
        assertEquals(false, picked(real, large))
        assertEquals(true, picked(entry("BEL fined Rs 200 crore", Category.REGULATORY), large))
        // A payout per share is no sum of money.
        assertEquals(true, picked(entry("BEL to pay Rs 5 dividend", Category.DIVIDEND), large))
        assertEquals(true, picked(entry("BEL sells a unit at Rs 500 a share", Category.MERGER), large))
    }

    @Test
    fun `a change at the top qualifies without a figure and ranks with orders`() {
        val chief = entry("BEL chief executive steps down", Category.OTHER, sites = 1)
        assertEquals(true, picked(chief))
        assertEquals(true, picked(entry("BEL names new CFO", Category.MANAGEMENT, sites = 1)))
        assertEquals(false, picked(entry("BEL names new regional head", Category.MANAGEMENT, sites = 1)))
        assertEquals(false, picked(entry("BEL chairman visits a school", Category.OTHER, sites = 1)))
        // It outlasts a lighter kind when only five are kept.
        val ratings = (1..5).map { entry("BEL rating $it", Category.RATING, at = START + it * HOUR) }
        assertEquals(true, chief in WhatMatters.of(filler + ratings + chief, "BEL", null, now, LEXICON))
    }

    @Test
    fun `the change word has to govern the post`() {
        fun top(title: String) = picked(entry(title, Category.OTHER, sites = 1))
        for (title in listOf(
            "BEL appoints Asha Rao as chief executive", "BEL elevates a veteran as the new CFO", "Asha Rao takes over as BEL chairman",
            "BEL MD Asha Rao resigns", "BEL chairman to retire in June", "BEL CEO replaced", "BEL names successor to its chairman",
            "Asha Rao quits as MD and CEO of BEL",
        )) assertEquals(title, true, top(title))
        for (title in listOf(
            "BEL chairman warns of new fraud calls", "BEL CEO names AI as top priority", "BEL chairman says exports are new focus",
            "BEL CEO says the new plant exits testing",
        )) assertEquals(title, false, top(title))
    }

    @Test
    fun `one person's dividend and an article on many companies are not the company's event`() {
        assertEquals(false, picked(entry("BEL founder's grandson gets Rs 4 crore dividend", Category.DIVIDEND)))
        assertEquals(true, picked(entry("BEL declares Rs 4 dividend", Category.DIVIDEND)))
        assertEquals(false, picked(entry("BEL leads: how the 5 biggest IPOs of the year fared", Category.FUNDRAISE)))
        assertEquals(false, picked(entry("BEL tops as IPO mopup hits record Rs 2 lakh crore", Category.FUNDRAISE)))
        assertEquals(true, picked(entry("BEL IPO of its unit raises Rs 400 crore", Category.FUNDRAISE)))
    }

    @Test
    fun `what is done to a customer is not the company's event`() {
        assertEquals(false, picked(entry("Man loses Rs 3 crore in BEL card fraud", Category.REGULATORY)))
        assertEquals(false, picked(entry("BEL card: fraudsters dupe a retired officer's family of Rs 3 crore", Category.REGULATORY)))
        assertEquals(false, picked(entry("BEL branch: woman cheated of Rs 3 crore", Category.REGULATORY)))
        assertEquals(true, picked(entry("BEL manager held for Rs 3 crore fraud", Category.REGULATORY)))
        assertEquals(true, picked(entry("BEL loses Rs 3 crore customer contract", Category.REGULATORY)))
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
        assertNull(WhatMatters.moves(listOf(running), bars, quote(16, 15), at(16, 18))[running.key])
        val shut = WhatMatters.moves(listOf(running), bars, quote(16, 16), at(16, 18)).getValue(running.key)
        assertEquals(5.0, shut.percent, 1e-9)
        assertEquals(false, shut.soFar)
    }
}
