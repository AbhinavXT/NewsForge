package com.abhinavxt.newsforge.core.summary

import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.notify.AlertType
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class WeeklyReviewJsonTest {

    private val day = LocalDate.of(2026, 3, 6)
    private val up = WeekMove("ITC", 2.5, day.minusWeeks(1))
    private val down = WeekMove("TCS", -1.25, day, partial = true)

    private val review = WeeklyReview(
        weekOf = day.minusDays(4),
        hasStocks = true,
        moves = listOf(up, down),
        gainers = listOf(up),
        losers = listOf(down),
        notPriced = listOf("NEW"),
        pricedTo = day,
        holdings = HoldingsMove(0.75, 2, listOf("NEW")),
        alerts = WeekAlerts(
            3, listOf(AlertType.RESULTS to 3),
            listOf(RungAlert(5L, AlertType.RESULTS, listOf("ITC"), "ITC results")), since = day,
        ),
        ahead = WeekAhead(
            listOf(AheadResults("ITC", day)),
            listOf(AheadExDate("ITC", day, perShare = 6.5, atLeast = true), AheadExDate("TCS", day, action = PriceAction.BONUS), AheadExDate("NEW", day)),
            listOf(AheadIpo("Acme", day, true, IpoBoard.SME)),
        ),
    )

    @Test fun `a review reads back as it was written`() {
        assertEquals(review, WeeklyReviewJson.decode(WeeklyReviewJson.encode(review)))
    }

    @Test fun `one with nothing known reads back too`() {
        val bare = WeeklyReview(day, false, emptyList(), emptyList(), emptyList(), emptyList(), null, null, WeekAlerts(0, emptyList(), emptyList()), WeekAhead(emptyList(), emptyList(), emptyList()))
        assertEquals(bare, WeeklyReviewJson.decode(WeeklyReviewJson.encode(bare)))
    }

    @Test fun `damaged text is nothing, and lists are bounded`() {
        assertNull(WeeklyReviewJson.decode(WeeklyReviewJson.encode(review).dropLast(5)))
        val many = review.copy(notPriced = List(2000) { "S$it" })
        assertEquals(WeeklyReviewJson.MAX_ITEMS, WeeklyReviewJson.decode(WeeklyReviewJson.encode(many))!!.notPriced.size)
    }

    @Test fun `an alert of an unknown kind is left out`() {
        val text = WeeklyReviewJson.encode(review).replace("RESULTS", "SOMETHING_NEW")
        val read = WeeklyReviewJson.decode(text)!!
        assertEquals(emptyList<RungAlert>(), read.alerts.latest)
        assertEquals(3, read.alerts.total)
    }
}
