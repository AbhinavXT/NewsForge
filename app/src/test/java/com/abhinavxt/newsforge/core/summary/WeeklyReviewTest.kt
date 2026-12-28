package com.abhinavxt.newsforge.core.summary

import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.ipo.IpoStatus
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.AlertType
import com.abhinavxt.newsforge.core.portfolio.Payout
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class WeeklyReviewTest {
    private fun day(s: String) = LocalDate.parse(s)
    private fun at(s: String) = LocalDateTime.parse(s).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
    private fun bar(date: String, close: Double, open: Double = close) =
        Candle(at("${date}T09:15"), open, maxOf(open, close), minOf(open, close), close, 100.0)

    // The week reviewed is Monday 21 to Sunday 27 December 2026.
    private val sunday = at("2026-12-27T18:00")

    private fun build(
        followed: Set<String> = emptySet(),
        holdings: Map<String, Double> = emptyMap(),
        bars: Map<String, List<Candle>> = emptyMap(),
        events: List<PriceEvent> = emptyList(),
        alerts: List<RungAlert> = emptyList(),
        meetings: Map<String, List<ResultsMeeting>> = emptyMap(),
        payouts: List<Payout> = emptyList(),
        unpriced: Map<String, List<LocalDate>> = emptyMap(),
        ipos: List<IpoListing> = emptyList(),
        now: Long = sunday,
        since: LocalDate? = null,
        muted: Set<String> = emptySet(),
    ) = WeeklyReview.build(now, followed, holdings, bars, events, alerts, meetings, dividends(payouts, unpriced), ipos, since, muted)

    private fun dividends(payouts: List<Payout>, unpriced: Map<String, List<LocalDate>>) =
        (payouts.map { it.symbol } + unpriced.keys).distinct().associateWith { symbol ->
            ShareEvents(payouts.filter { it.symbol == symbol }, emptyList(), unpriced = unpriced[symbol].orEmpty())
        }

    private fun weekTo(close: Double) = listOf(bar("2026-12-18", 100.0), bar("2026-12-21", 101.0), bar("2026-12-25", close))

    private fun moveOf(vararg bars: Candle, events: List<PriceEvent> = emptyList()) =
        build(followed = setOf("X"), bars = mapOf("X" to bars.toList()), events = events).moves.singleOrNull()

    @Test
    fun `a muted stock is left out of the week ahead, and weighs in the holdings`() {
        val review = WeeklyReview.build(
            sunday, setOf("X"), mapOf("X" to 1.0), mapOf("X" to weekTo(110.0)),
            listOf(PriceEvent("X", day("2026-12-29"), PriceAction.BONUS, 0.5)), emptyList(), emptyMap(), emptyMap(), emptyList(),
            muted = setOf("X"),
        )
        assertTrue(review.moves.isEmpty() && review.gainers.isEmpty() && review.notPriced.isEmpty())
        assertTrue(review.ahead.exDates.isEmpty())
        assertEquals(10.0, review.holdings!!.percent, 1e-9)
    }

    @Test
    fun `a muted holding with no price is not named`() {
        val review = build(holdings = mapOf("X" to 1.0, "Y" to 1.0), bars = mapOf("X" to weekTo(110.0)), muted = setOf("Y"))
        assertTrue(review.holdings!!.leftOut.isEmpty())
    }

    @Test
    fun `a weekend reviews the week just gone and a weekday the one before`() {
        assertEquals(day("2026-12-21"), WeeklyReview.weekOf(day("2026-12-26")))
        assertEquals(day("2026-12-21"), WeeklyReview.weekOf(day("2026-12-27")))
        assertEquals(day("2026-12-21"), WeeklyReview.weekOf(day("2026-12-28")))
        assertEquals(day("2026-12-21"), WeeklyReview.weekOf(day("2027-01-01")))
        assertEquals(day("2026-12-28"), WeeklyReview.weekOf(day("2027-01-03")))
    }

    private fun due(now: String, last: String? = null, settings: AlertSettings = AlertSettings(), on: Boolean = true) =
        WeeklyReview.dueWeek(at(now), last?.let(::day), settings, on)

    @Test
    fun `no shares held is told apart from none priced`() {
        assertEquals(false, build(holdings = emptyMap()).hasHoldings)
        val unpriced = build(holdings = mapOf("X" to 1.0), bars = emptyMap())
        assertTrue(unpriced.hasHoldings && unpriced.holdings == null)
        assertTrue(WeeklyReviewJson.decode(WeeklyReviewJson.encode(unpriced))!!.hasHoldings)
    }

    @Test
    fun `a saved review is outdated when a later week has finished`() {
        val review = build(followed = setOf("X"))
        assertEquals(true, WeeklyReview.outdated(null, sunday, false))
        assertEquals(false, WeeklyReview.outdated(review, at("2027-01-01T18:00"), true))
        assertEquals(true, WeeklyReview.outdated(review, at("2027-01-02T09:00"), false))
    }

    @Test
    fun `a review built with no stocks is outdated once there is one`() {
        val empty = build(followed = emptySet(), holdings = emptyMap())
        assertEquals(false, WeeklyReview.outdated(empty, sunday, false))
        assertEquals(true, WeeklyReview.outdated(empty, sunday, true))
    }

    @Test
    fun `it is time from Sunday evening until Monday morning`() {
        val open = AlertSettings(quietFrom = LocalTime.MIDNIGHT, quietUntil = LocalTime.MIDNIGHT)
        val week = day("2026-12-21")
        assertNull(due("2026-12-27T17:59", settings = open))
        assertEquals(week, due("2026-12-27T18:00", settings = open))
        assertEquals(week, due("2026-12-28T08:29", settings = open))
        assertNull(due("2026-12-28T08:30", settings = open))
        assertNull(due("2026-12-26T19:00", settings = open))
        assertNull(due("2026-12-29T07:00", settings = open))
    }

    @Test
    fun `once a week, and not with alerts or the review turned off`() {
        assertNull(due("2026-12-27T19:00", last = "2026-12-21"))
        assertNull(due("2026-12-28T07:00", last = "2026-12-21"))
        assertEquals(day("2026-12-21"), due("2026-12-27T19:00", last = "2026-12-14"))
        assertNull(due("2026-12-27T19:00", settings = AlertSettings(enabled = false)))
        assertNull(due("2026-12-27T19:00", on = false))
    }

    @Test
    fun `quiet hours are waited out`() {
        assertNull(due("2026-12-27T22:30"))
        assertNull(due("2026-12-28T06:00"))
        assertEquals(day("2026-12-21"), due("2026-12-28T06:30"))
        // Quiet past the end of the window: the week is skipped.
        val late = AlertSettings(quietUntil = LocalTime.of(9, 0))
        assertNull(due("2026-12-28T08:00", settings = late))
        assertNull(due("2026-12-28T09:00", settings = late))
    }

    @Test
    fun `the move is from the week before's last close to this week's`() {
        val move = moveOf(bar("2026-12-11", 50.0), *weekTo(110.0).toTypedArray(), bar("2026-12-28", 500.0))!!
        assertEquals(10.0, move.percent, 1e-9)
        assertEquals(day("2026-12-18"), move.from)
        assertEquals(false, move.partial)
    }

    @Test
    fun `a stock followed part way through the week is measured from its first close and marked`() {
        val move = moveOf(bar("2026-12-22", 200.0), bar("2026-12-24", 210.0))!!
        assertEquals(5.0, move.percent, 1e-9)
        assertTrue(move.partial)
        // A close from weeks ago is not the week before's.
        assertTrue(moveOf(bar("2026-11-02", 100.0), bar("2026-12-22", 200.0), bar("2026-12-24", 210.0))!!.partial)
    }

    @Test
    fun `missing, single and stale prices are not priced rather than flat`() {
        val review = build(
            followed = setOf("A", "NONE", "ONE", "OLD", "STALE"),
            bars = mapOf(
                "A" to weekTo(110.0),
                "ONE" to listOf(bar("2026-12-24", 10.0)),
                "OLD" to listOf(bar("2026-12-11", 10.0), bar("2026-12-18", 11.0)),
                "STALE" to listOf(bar("2026-12-18", 10.0), bar("2026-12-22", 11.0)),
            ),
        )
        assertEquals(listOf("A"), review.moves.map { it.symbol })
        assertEquals(listOf("NONE", "OLD", "ONE", "STALE"), review.notPriced)
        assertEquals(day("2026-12-25"), review.pricedTo)
    }

    @Test
    fun `splits and bonuses are not falls`() {
        val split = listOf(PriceEvent("X", day("2026-12-23"), PriceAction.SPLIT, 0.5))
        val asTraded = arrayOf(bar("2026-12-18", 1000.0), bar("2026-12-22", 1000.0), bar("2026-12-23", 505.0, open = 500.0), bar("2026-12-24", 510.0))
        assertEquals(2.0, moveOf(*asTraded, events = split)!!.percent, 1e-9)
        // A 1:4 bonus falls by less than a band, so only the listing tells.
        val bonus = listOf(PriceEvent("X", day("2026-12-23"), PriceAction.BONUS, 0.8))
        val small = arrayOf(bar("2026-12-18", 100.0), bar("2026-12-23", 81.0, open = 80.0), bar("2026-12-24", 84.0))
        assertEquals(5.0, moveOf(*small, events = bonus)!!.percent, 1e-9)
    }

    @Test
    fun `bars already restated are not restated again`() {
        val bonus = listOf(PriceEvent("X", day("2026-12-23"), PriceAction.BONUS, 0.8))
        val adjusted = arrayOf(bar("2026-12-18", 80.0), bar("2026-12-23", 81.0, open = 80.0), bar("2026-12-24", 84.0))
        assertEquals(5.0, moveOf(*adjusted, events = bonus)!!.percent, 1e-9)
    }

    @Test
    fun `an adjusted series that really fell on a bonus day is not adjusted again`() {
        val bonus = listOf(PriceEvent("X", day("2026-12-23"), PriceAction.BONUS, 0.8))
        val fell = arrayOf(bar("2026-12-18", 100.0), bar("2026-12-23", 88.0), bar("2026-12-24", 88.0))
        assertEquals(-12.0, moveOf(*fell, events = bonus)!!.percent, 1e-9)
    }

    @Test
    fun `losers are worst first, ties go by name, and holdings weigh by value not shares`() {
        val bars = mapOf(
            "B" to weekTo(90.0),
            "A" to weekTo(90.0),
            "C" to weekTo(80.0),
            "D" to weekTo(95.0),
            "F" to weekTo(105.0),
            "E" to weekTo(105.0),
        )
        val review = build(followed = bars.keys, bars = bars)
        assertEquals(listOf("C", "A", "B"), review.losers.map { it.symbol })
        assertEquals(listOf("E", "F"), review.gainers.map { it.symbol })
        // 1,000 rupees up 10% and 100 rupees down 10%, though the second is more shares.
        val held = build(
            holdings = mapOf("BIG" to 1.0, "SMALL" to 10.0),
            bars = mapOf(
                "BIG" to listOf(bar("2026-12-18", 1000.0), bar("2026-12-24", 1100.0)),
                "SMALL" to listOf(bar("2026-12-18", 10.0), bar("2026-12-24", 9.0)),
            ),
        )
        assertEquals(90.0 / 1100 * 100, held.holdings!!.percent, 1e-9)
    }

    @Test
    fun `a small demerger leaves the move not known`() {
        val events = listOf(PriceEvent("X", day("2026-12-23"), PriceAction.DEMERGER))
        assertNull(moveOf(bar("2026-12-18", 100.0), bar("2026-12-23", 85.0), bar("2026-12-24", 86.0), events = events))
    }

    @Test
    fun `best and worst three, and holdings weighed by value`() {
        val closes = mapOf("A" to 110.0, "B" to 105.0, "C" to 102.0, "D" to 101.5, "E" to 90.0, "F" to 100.0)
        val review = build(
            followed = closes.keys,
            holdings = mapOf("A" to 1.0, "E" to 3.0, "GONE" to 5.0),
            bars = closes.mapValues { weekTo(it.value) },
        )
        assertEquals(listOf("A", "B", "C"), review.gainers.map { it.symbol })
        assertEquals(listOf("E"), review.losers.map { it.symbol })
        assertEquals(-5.0, review.holdings!!.percent, 1e-9)
        assertEquals(listOf("GONE"), review.holdings!!.leftOut)
    }

    @Test
    fun `alerts of the week are counted, newest first, without the review's own`() {
        fun alert(time: String, type: AlertType) = RungAlert(at(time), type, listOf("X"), time)
        val review = build(
            alerts = listOf(
                alert("2026-12-20T23:59", AlertType.PRICE),
                alert("2026-12-21T00:00", AlertType.STORY),
                alert("2026-12-22T10:00", AlertType.PRICE),
                alert("2026-12-23T10:00", AlertType.PRICE),
                alert("2026-12-24T10:00", AlertType.WORDS),
                alert("2026-12-24T11:00", AlertType.WORDS),
                alert("2026-12-27T10:00", AlertType.PRICE),
                alert("2026-12-22T08:30", AlertType.MORNING_BRIEF),
                alert("2026-12-22T16:00", AlertType.EVENING_WRAP),
                alert("2026-12-23T08:45", AlertType.LOGIN),
            ),
            since = day("2026-12-22"),
        )
        assertEquals(6, review.alerts.total)
        assertEquals(listOf(AlertType.PRICE to 3, AlertType.WORDS to 2, AlertType.STORY to 1), review.alerts.counts)
        assertEquals(5, review.alerts.latest.size)
        assertEquals("2026-12-27T10:00", review.alerts.latest.first().title)
        assertEquals(day("2026-12-22"), review.alerts.since)
        assertNull(build(since = day("2026-12-01")).alerts.since)
    }

    private fun ipo(name: String, open: String?, listing: String?) = IpoListing(
        id = name.hashCode(), name = name, status = IpoStatus.UPCOMING, board = IpoBoard.MAINBOARD,
        price = null, gmp = null, gmpPercent = null, sizeCrore = null, lot = null, pe = null, subscribed = null,
        open = open?.let(::day), close = null, allotment = null, listing = listing?.let(::day), source = "test",
    )

    @Test
    fun `next week lists followed and held stocks' dates in order, and new issues`() {
        fun meeting(date: String, seen: String = "2026-12-01", title: String = "") =
            ResultsMeeting(at("${date}T00:00"), at("${seen}T10:00"), title)
        val review = build(
            followed = setOf("B", "A", "C", "D"),
            holdings = mapOf("H" to 1.0),
            meetings = mapOf(
                "A" to listOf(meeting("2027-01-02")),
                "H" to listOf(meeting("2026-12-28")),
                // Moved out of the week.
                "B" to listOf(meeting("2026-12-30"), meeting("2027-01-08", seen = "2026-12-20")),
                "C" to listOf(meeting("2027-01-04")),
                "D" to listOf(meeting("2026-12-30"), meeting("2026-12-30", "2026-12-20", "Board meeting cancelled")),
                "OTHER" to listOf(meeting("2026-12-29")),
            ),
            payouts = listOf(Payout("B", day("2027-01-03"), 5.0), Payout("A", day("2027-01-04"), 1.0), Payout("OTHER", day("2026-12-29"), 1.0)),
            events = listOf(PriceEvent("H", day("2026-12-29"), PriceAction.SPLIT, 0.5)),
            ipos = listOf(ipo("Late", "2027-01-04", null), ipo("Lists", null, "2026-12-31"), ipo("Opens", "2026-12-28", "2027-01-05")),
        )
        assertEquals(listOf(AheadResults("H", day("2026-12-28")), AheadResults("A", day("2027-01-02"))), review.ahead.results)
        assertEquals(
            listOf(AheadExDate("H", day("2026-12-29"), action = PriceAction.SPLIT), AheadExDate("B", day("2027-01-03"), perShare = 5.0)),
            review.ahead.exDates,
        )
        assertEquals(listOf("Opens" to true, "Lists" to false), review.ahead.ipos.map { it.name to it.opens })
    }

    @Test
    fun `dividends with no stated or only part of an amount say so`() {
        val date = day("2026-12-30")
        val review = build(
            followed = setOf("A", "B", "C"),
            payouts = listOf(Payout("B", date, 2.5, partial = true), Payout("C", date, 10.0)),
            unpriced = mapOf("A" to listOf(date, day("2027-01-05")), "B" to listOf(date)),
        )
        assertEquals(
            listOf("A" to "Dividend, amount not stated", "B" to "Dividend at least ₹2.5 a share", "C" to "Dividend ₹10 a share"),
            review.ahead.exDates.map { it.symbol to it.label },
        )
    }

    private fun holdingsLine(holdings: Set<String>, priced: Set<String>): String? = WeeklyReview.lines(
        build(holdings = holdings.associateWith { 1.0 }, bars = priced.associateWith { weekTo(104.0) }),
    ).firstOrNull { it.startsWith("Your holdings") }

    @Test
    fun `the holdings line says how many are priced, and is left out under half`() {
        val held = setOf("A", "B", "C", "D")
        assertEquals("Your holdings +4.0% on the week (3 of 4 priced)", holdingsLine(held, setOf("A", "B", "C")))
        assertEquals("Your holdings +4.0% on the week (2 of 4 priced)", holdingsLine(held, setOf("A", "B")))
        assertNull(holdingsLine(held, setOf("A")))
    }

    @Test
    fun `prices that stop early say how far they reach`() {
        val review = build(
            holdings = mapOf("A" to 1.0),
            followed = setOf("E"),
            bars = mapOf(
                "A" to listOf(bar("2026-12-18", 100.0), bar("2026-12-22", 110.0)),
                "E" to listOf(bar("2026-12-18", 100.0), bar("2026-12-22", 90.0)),
            ),
        )
        assertEquals(listOf("Your holdings +10.0% to Tue", "Up to Tue: A +10.0%", "Down to Tue: E -10.0%"), WeeklyReview.lines(review))
    }

    @Test
    fun `the notice has at most six lines, and none with nothing followed`() {
        assertEquals(emptyList<String>(), WeeklyReview.lines(build(ipos = listOf(ipo("New", "2026-12-29", null)))))
        val review = build(
            followed = setOf("A", "E"),
            holdings = mapOf("A" to 1.0),
            bars = mapOf("A" to weekTo(110.0), "E" to weekTo(90.0)),
            alerts = listOf(RungAlert(at("2026-12-22T10:00"), AlertType.PRICE, listOf("A"), "A")),
            payouts = listOf(Payout("E", day("2026-12-30"), 2.0)),
            meetings = mapOf("A" to listOf(ResultsMeeting(at("2026-12-31T00:00"), at("2026-12-01T10:00")))),
            ipos = listOf(ipo("New", "2026-12-29", null)),
        )
        assertEquals(
            listOf(
                "Your holdings +10.0% on the week",
                "Up: A +10.0%",
                "Down: E -10.0%",
                "1 alert rang",
                "Next week: results A; ex-dates E",
                "IPOs: New opens Tue",
            ),
            WeeklyReview.lines(review),
        )
    }

    @Test
    fun `a summed dividend prints without floating point noise`() {
        assertEquals("Dividend ₹3.3 a share", AheadExDate("XYZ", java.time.LocalDate.of(2027, 1, 4), perShare = 1.1 + 2.2).label)
    }
}
