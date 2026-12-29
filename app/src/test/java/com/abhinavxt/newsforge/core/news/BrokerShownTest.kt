package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.desk.CompanyAnswers
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.WebStory
import com.abhinavxt.newsforge.data.asVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** Headlines here are made up. */
class BrokerShownTest {

    private val now = START

    private fun stored(title: String, daysAgo: Long) = story(title, now - daysAgo * DAY, cluster = title)

    private fun web(title: String, daysAgo: Long) =
        WebStory(title, "Wire", "https://example.com/${title.hashCode()}", now - daysAgo * DAY).asVersion()

    private val versions = listOf(
        stored("Citi keeps Buy on SBI, target price Rs 1,300", 2),
        stored("Nomura sets SBI price target of Rs 1,100", 3),
        stored("Jefferies keeps Sell on SBI, target price Rs 1,200", 20),
        stored("MOFSL sets SBI price target of Rs 1,900", 60),
    )
    private val list = listOf(web("CLSA keeps Hold on SBI, target price Rs 980", 4))
    private val cut = listOf(web("Jefferies cuts target on SBI", 1))
    private val split = listOf(Instant.ofEpochMilli(START - 30 * DAY).atZone(MarketClock.ZONE).toLocalDate())

    private fun shown(
        stored: List<NewsVersion> = versions,
        web: List<NewsVersion>? = list,
        found: List<NewsVersion>? = cut,
        price: Double? = 1000.0,
        exDates: List<LocalDate>? = split,
    ) = BrokerShown.of("sbin", stored, web, found, LEXICON, price, exDates, now)

    @Test
    fun `the card, the strip and the Desk answer give the same figures`() {
        val shown = shown()
        // The strip draws the consensus and takes these words.
        assertEquals("from 3 targets", shown.countedWords())
        assertEquals("middle ₹1,100", BrokerShown.middle(shown.view.consensus!!.median))
        val consensus = shown.view.consensus!!
        assertEquals(listOf(980.0, 1300.0, 1100.0), listOf(consensus.low, consensus.high, consensus.median))
        assertEquals(3, consensus.count)
        assertEquals("Targets ₹980 to ₹1,300, middle ₹1,100 (+10% from now)", shown.rangeLine())
        assertEquals("1 buy · 1 hold", shown.ratingLine())
        assertEquals("5 in the last 4 months", shown.countLine())
        val desk = CompanyAnswers.targets("SBIN", shown, "NSE").lines()
        assertEquals("SBIN broker targets: ₹980 to ₹1,300, middle ₹1,100, from 3 targets.", desk[0])
        assertEquals("1 buy · 1 hold", desk[1])
        assertEquals("The middle is +10.00% from ₹1,000 (NSE).", desk[2])
        assertNull(shown.noRangeLine())
    }

    @Test
    fun `a cut without a figure ends the old target and a split leaves one out`() {
        val view = shown().view
        assertTrue(view.calls.single { it.broker == "Jefferies" }.target == null)
        assertEquals(1200.0, view.earlier.single { it.broker == "Jefferies" }.target!!, 0.0)
        assertEquals(LeftOut.SPLIT, view.calls.single { it.broker == "Motilal Oswal" }.leftOut)
    }

    @Test
    fun `a target far from the price says so`() {
        val call = shown(price = 500.0, exDates = emptyList()).view.calls.single { it.broker == "Citi" }
        assertEquals(LeftOut.FAR, call.leftOut)
    }

    @Test
    fun `without split dates or a price there are calls and no range`() {
        val cases = listOf(
            shown(exDates = null) to NoRange.DATES,
            shown(price = null) to NoRange.PRICE,
        )
        for ((shown, why) in cases) {
            assertNull(shown.view.consensus)
            assertNull(shown.rangeLine())
            assertEquals(why.words, shown.noRangeLine())
            assertTrue(shown.view.calls.isNotEmpty())
            assertTrue(CompanyAnswers.targets("SBIN", shown, null).contains(why.words))
        }
    }

    @Test
    fun `with web headlines missing the range stands and all three places say so`() {
        val line = "Some web headlines are missing, so this may be incomplete."
        for (shown in listOf(shown(web = null), shown(found = null))) {
            assertTrue(shown.view.consensus != null)
            assertTrue(shown.rangeLine() != null)
            assertNull(shown.noRangeLine())
            assertEquals(line, shown.incompleteLine())
            assertEquals(1, CompanyAnswers.targets("SBIN", shown, null).lines().count { it == line })
        }
        // A search that found nothing has answered.
        val answered = shown(web = emptyList(), found = emptyList())
        assertNull(answered.incompleteLine())
        assertTrue(line !in CompanyAnswers.targets("SBIN", answered, null))
        // Without prices or dates there is no range, whatever the headlines.
        assertNull(shown(web = null, price = null).rangeLine())
        assertTrue(line in CompanyAnswers.targets("SBIN", shown(stored = emptyList(), web = null, found = null), null))
    }

    @Test
    fun `one target is said to be one, and none says nothing`() {
        val one = shown(stored = versions.take(1), web = listOf(web("SBI shares in focus", 1)), found = emptyList())
        assertEquals("One target found; two are needed for a range.", one.noRangeLine())
        val none = shown(stored = listOf(stored("Nomura upgrades SBI to Buy from Hold", 1)), web = listOf(web("SBI shares in focus", 1)), found = emptyList())
        assertNull(none.noRangeLine())
        assertEquals(1, none.listed)
    }

    @Test
    fun `a call reads as one line, with the date of an older target it repeats`() {
        val shown = shown(
            stored = listOf(stored("Citi keeps Buy on SBI, target price Rs 1,300", 30), stored("Citi keeps Buy on SBI", 2)),
            found = emptyList(), exDates = emptyList(),
        )
        val citi = shown.view.calls.single { it.broker == "Citi" }
        val day = { ago: Long -> java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.US).format(Instant.ofEpochMilli(now - ago * DAY).atZone(MarketClock.ZONE)) }
        assertEquals("Citi · Buy · ₹1,300 (given ${day(30)}) · ${day(2)}", shown.callLine(citi, now))
    }

    @Test
    fun `the card takes its stories from the list and counts its calls`() {
        val unread = stored("Brokerages see SBI margins under pressure", 1)
        val all = versions + list + unread
        val events = all.map { NewsEvent(listOf(it), it, it.category, it.at!!, it.at!!, 1, 0, false) }
        val card = shown()
        val shown = NewsShown.of(events, NewsFilter.ALL, card)
        assertEquals(listOf(unread.id), shown.dated.map { it.headline.id })
        assertEquals(1 + card.listed, shown.counts[NewsFilter.ALL])
        // Elsewhere there is no card, so nothing leaves.
        assertEquals(events.size, NewsShown.of(events.map { it.copy(filings = 1) }, NewsFilter.FILINGS, card).dated.size)
        // An entry with a version the card does not hold stays.
        val both = NewsEvent(listOf(versions[0], unread), versions[0], versions[0].category, now, now, 2, 0, false)
        assertEquals(1, NewsShown.of(listOf(both), NewsFilter.ALL, card).dated.size)
    }

    @Test
    fun `the price is this session's quote, else the last close`() {
        // A Tuesday, 11:00 in India, then the same day's evening.
        val open = Instant.parse("2026-12-29T05:30:00Z").toEpochMilli()
        val bar = { day: String, close: Double -> Candle(Instant.parse("${day}T03:45:00Z").toEpochMilli(), close, close, close, close, 1.0) }
        val quote = { last: Double, at: Long -> DeskPayload(symbol = "SBIN", kind = "quote", ltp = last, timestampMillis = at) }
        val bars = listOf(bar("2026-12-28", 900.0))
        assertEquals(950.0, brokerPrice(quote(950.0, open), bars, open))
        assertEquals(900.0, brokerPrice(quote(700.0, open - 5 * DAY), bars, open))
        assertEquals(900.0, brokerPrice(null, bars, open))
        assertNull(brokerPrice(quote(700.0, open - 5 * DAY), emptyList(), open))
        assertEquals(960.0, brokerPrice(quote(950.0, open), bars + bar("2026-12-29", 960.0), open + 8 * HOUR))
    }

    @Test
    fun `a new price leaves the card's outline, a new call or a missing line changes it`() {
        assertEquals(shown().outline(), shown(price = 1001.0).outline())
        assertTrue(shown().outline() != shown(stored = versions + stored("UBS keeps Buy on SBI, target price Rs 1,150", 1)).outline())
        assertTrue(shown().outline() != shown(web = null).outline())
    }

    @Test
    fun `a close over two weeks old is no price`() {
        val at = Instant.parse("2026-12-29T05:30:00Z").toEpochMilli()
        fun bar(daysAgo: Long) = Candle(at - daysAgo * DAY, 900.0, 900.0, 900.0, 900.0, 1.0)
        assertEquals(900.0, brokerPrice(null, listOf(bar(13)), at))
        assertNull(brokerPrice(null, listOf(bar(15)), at))
    }
}
