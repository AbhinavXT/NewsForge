package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.ipo.IpoChecks
import com.abhinavxt.newsforge.core.ipo.IpoParser
import com.abhinavxt.newsforge.core.ipo.IpoStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Investorgain's and NSE's IPO responses as they were on 23 Dec 2026. */
class IpoLiveTest {

    private val today = LocalDate.of(2026, 12, 23)

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("ipo/$name")) { "missing fixture $name" }.readBytes()

    private fun detail(name: String) = IpoParser.detail(IpoJson.detail(fixture(name))!!)!!

    @Test
    fun `board reads every row with premium, dates and status`() {
        val board = IpoParser.board(IpoJson.board(fixture("board.json"))!!, today)
        assertEquals(40, board.size)
        val conceptia = board.first { it.id == 2488 }
        assertEquals("Conceptia Technologies", conceptia.name)
        assertEquals(IpoStatus.UPCOMING, conceptia.status)
        assertEquals(IpoBoard.SME, conceptia.board)
        assertEquals(81.0, conceptia.price!!, 0.0)
        assertEquals(50.0, conceptia.gmp!!, 0.0)
        assertEquals(61.73, conceptia.gmpPercent!!, 0.001)
        assertEquals(131.0, conceptia.estimatedListing!!, 0.0)
        assertEquals(21.07, conceptia.sizeCrore!!, 0.001)
        assertEquals(1600, conceptia.lot)
        assertEquals(LocalDate.of(2026, 12, 28), conceptia.open)
        assertEquals(LocalDate.of(2027, 1, 4), conceptia.listing)
        assertEquals(5, conceptia.rating)
        assertEquals(true, conceptia.anchorDone)

        val supreet = board.first { it.id == 1882 }
        assertEquals(IpoStatus.OPEN, supreet.status)
        assertEquals(IpoBoard.MAINBOARD, supreet.board)
        assertEquals(2.52, supreet.subscribed!!, 0.001)
        // Today's premium, not the ₹15 peak the board also carries.
        assertEquals(5.0, supreet.gmp!!, 0.0)
        assertEquals(15.0, supreet.peakGmp!!, 0.0)

        val ecofuel = board.first { it.id == 1634 }
        assertEquals(IpoStatus.CLOSING_TODAY, ecofuel.status)
        assertEquals(false, ecofuel.anchorDone)

        val listed = board.first { it.id == 2374 }
        assertEquals(IpoStatus.LISTED, listed.status)
        assertEquals(true, listed.listedAbove)
    }

    @Test
    fun `a stale status code gives way to the dates`() {
        val open = LocalDate.of(2026, 12, 21)
        val close = LocalDate.of(2026, 12, 23)
        assertEquals(IpoStatus.CLOSING_TODAY, IpoParser.statusOf("O", open, close, null, today))
        assertEquals(IpoStatus.CLOSED, IpoParser.statusOf("O", open, close, null, today.plusDays(1)))
        assertEquals(IpoStatus.UPCOMING, IpoParser.statusOf("U", open, close, null, today.minusDays(3)))
    }

    @Test
    fun `open issue detail carries the company, issue and subscription`() {
        val d = detail("detail-open.json")
        assertEquals(1882, d.id)
        assertEquals("Supreet Chemicals", d.name)
        assertEquals("Supreet Chemicals Ltd.", d.legalName)
        assertEquals("Specialty Chemicals", d.sector)
        assertEquals(134.0, d.priceLow!!, 0.0)
        assertEquals(142.0, d.priceHigh!!, 0.0)
        assertEquals(105, d.lotSize)
        assertEquals(400.0, d.sizeCrore!!, 0.01)
        assertEquals(400.0, d.freshCrore!!, 0.01)
        assertNull(d.ofsCrore)
        assertEquals("SUPREET", d.symbol)
        assertEquals(LocalDate.of(2026, 12, 22), d.dates.open)
        assertEquals(LocalDate.of(2026, 12, 24), d.dates.close)
        assertEquals(LocalDate.of(2026, 12, 28), d.dates.allotment)
        assertEquals(LocalDate.of(2026, 12, 30), d.dates.listing)
        assertEquals(73.22, d.promoterPre!!, 0.001)
        assertEquals(3, d.promoters.size)
        assertEquals(listOf("IIFL Capital Services Ltd."), d.leadManagers)
        assertEquals("MUFG Intime India Pvt.Ltd.", d.registrar)
        assertEquals(21.91, d.kpis.roe!!, 0.001)

        val f = d.financials!!
        assertEquals(listOf("30 Jun 2026", "31 Mar 2026", "31 Mar 2025", "31 Mar 2024"), f.periods)
        assertEquals(58.22, f.row("Profit After Tax")!![1]!!, 0.001)
        assertNotNull(f.note)

        assertEquals(3, d.objects.size)
        assertEquals(272.50, d.objects[0].amountCrore!!, 0.001)
        assertNull(d.objects[2].amountCrore)

        assertTrue(d.peers!!.rows.size >= 5)
        assertNotNull(d.anchors)

        assertEquals(7, d.gmpHistory.size)
        assertEquals(LocalDate.of(2026, 12, 23), d.latestGmp!!.date)
        assertEquals(5.0, d.latestGmp!!.gmp, 0.0)
        assertEquals(3.52, d.gmpPercent!!, 0.01)

        assertEquals(2, d.subscription.size)
        val sub = d.latestSubscription!!
        assertEquals(2.52, sub.total!!, 0.001)
        assertEquals(2.03, sub.qib!!, 0.001)
        assertEquals(5.27, sub.bigNii!!, 0.001)
        assertNull("no employee quota", sub.employee)
        assertTrue(d.reservation.any { it.category == "Retail" && it.shares == 9_859_154L })
    }

    @Test
    fun `listed and SME issues parse`() {
        val listed = detail("detail-listed.json")
        assertEquals(112.0, listed.listingPrice!!, 0.0)
        assertEquals(110.0, listed.finalPrice!!, 0.0)
        assertEquals(1.82, listed.listingGainPercent!!, 0.01)
        assertEquals("SVATANTRA", listed.symbol)

        val sme = detail("detail-sme.json")
        assertEquals(IpoBoard.SME, sme.board)
        assertTrue(sme.subscription.isEmpty())
    }

    @Test
    fun `checks read demand, money use and the business`() {
        val checks = IpoChecks.of(detail("detail-open.json"))
        val labels = checks.map { it.label }
        assertTrue(labels.toString(), "All fresh money" in labels)
        assertTrue(labels.toString(), "Thin grey-market premium" in labels)
        assertTrue(labels.toString(), "Premium fading" in labels)
        assertTrue(labels.toString(), "Priced below peers" in labels)
        assertTrue(labels.toString(), "High returns" in labels)
        assertTrue(IpoChecks.of(detail("detail-sme.json")).any { it.label == "SME platform" })
    }

    @Test
    fun `NSE issue lists and the bid book`() {
        val current = IpoParser.nseIssues(IpoJson.nseRows(fixture("nse-current.json"))!!, today)
        assertEquals(4, current.size)
        val eco = current.first { it.symbol == "ECOFUEL" }
        assertEquals(IpoBoard.SME, eco.board)
        assertEquals(108.0, eco.price!!, 0.0)
        assertEquals(3.75, eco.subscribed!!, 0.001)
        assertEquals(IpoStatus.CLOSING_TODAY, eco.status)
        assertTrue(eco.id < 0)

        val upcoming = IpoParser.nseIssues(IpoJson.nseRows(fixture("nse-upcoming.json"))!!, today)
        assertTrue(upcoming.all { it.status == IpoStatus.UPCOMING })

        val book = IpoParser.bidBook(IpoJson.nseRows(fixture("nse-bid-book.json"))!!)
        assertEquals("Qualified Institutional Buyers(QIBs)", book.first().category)
        assertEquals(1.919, book.first().times!!, 0.001)
        assertEquals(0, book.first().depth)
        assertTrue(book.any { it.depth == 2 })
    }
}
