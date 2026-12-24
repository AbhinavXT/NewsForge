package com.abhinavxt.newsforge.core.links

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.random.Random

/** Headlines are real ones, or close to them, from the news of 2026. */
class StockWebTest {
    private val day = 86_400_000L
    private val start = 1_766_550_000_000L
    private fun story(text: String, at: Long = start, official: Boolean = false) = DealSource(at, text, null, official)
    private fun collect(vararg s: DealSource) =
        Deals.collect(s.toList(), listOf("Bharat Electronics", "BEL")) { it.equals("BEL", true) || it.startsWith("Bharat Electronics", true) }

    @Test
    fun readsTheOtherSideAndTheAmount() {
        val deal = collect(story("Bharat Electronics bags Rs 2,210 crore order from Indian Air Force")).single()
        assertEquals(DealKind.ORDER, deal.kind)
        assertEquals(listOf("Indian Air Force"), deal.partners)
        assertEquals(2210.0, deal.crore!!, 1e-9)
    }

    @Test
    fun anOrderFromTheCompanyIsOneItGave() {
        val deal = collect(story("Data Patterns Secures ₹585.76 Crore Radar Electronics Order From BEL")).single()
        assertEquals(DealKind.PURCHASE, deal.kind)
        assertEquals(listOf("Data Patterns"), deal.partners)
    }

    @Test
    fun namesAPartnerBesideTheCompany() {
        assertEquals(listOf("Ananth Technologies"), collect(story("Ananth Technologies and BEL sign MoU for defence systems")).single().partners)
        assertEquals(listOf("Ananth Technologies"), collect(story("BEL, Ananth Technologies forge partnership for missiles")).single().partners)
    }

    @Test
    fun oneDealInSeveralPapersIsOneDeal() {
        val deals = collect(
            story("Bagging/Receiving of orders/contracts", start, official = true),
            story("BEL wins ₹585 crore order from Indian Navy", start + 3_600_000),
            story("BEL gets orders worth Rs 585 crore", start + day),
        )
        assertEquals(1, deals.size)
        assertTrue(deals[0].official)
        assertEquals(585.0, deals[0].crore!!, 1e-9)
        assertEquals(2, collect(story("BEL wins ₹585 crore order"), story("BEL wins ₹900 crore order", start + day)).size)
    }

    @Test
    fun ignoresWhatIsNotADeal() {
        assertNull(Deals.kindOf("GST demand order received by the company"))
        assertNull(Deals.kindOf("Summit regional editions, in partnership with BEL"))
        assertTrue(collect(story("Smallcap stock jumps 17% after securing Rs 159 crore order from BEL")).single().partners.isEmpty())
        assertNull(Deals.kindOf("BEL Q2 results: net profit rises"))
        assertEquals(585.76, Deals.croreOf("Rs 2,654 Crore Order Book: stock secures Rs 585.76 Crore order")!!, 1e-9)
        assertNull(Deals.croreOf("Part of the ₹1.8 lakh crore terminal project"))
        assertNull(Deals.croreOf("Wins \$40 million order"))
    }

    private val days = generateSequence(LocalDate.of(2025, 1, 1)) { it.plusDays(1) }
        .filter { it.dayOfWeek !in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) }.take(400).toList()

    private fun walk(moves: List<Double>): Map<LocalDate, Double> {
        var price = 100.0
        return days.zip(moves).associate { (d, m) -> price *= 1 + m; d to price }
    }

    @Test
    fun measuresAMaterialOnlyWhenTheLinkIsReal() {
        val random = Random(7)
        fun noise(size: Double) = days.map { (random.nextDouble() - 0.5) * size }
        val crude = noise(0.04)
        val market = noise(0.02)
        val own = noise(0.01)
        val painter = days.indices.map { market[it] - 0.3 * crude[it] + own[it] }
        val hurt = Sensitivity.of(walk(painter), walk(market), walk(crude))!!
        assertTrue(hurt.clear)
        assertEquals(-3.0, hurt.perTenPercent, 0.7)
        assertNull(Sensitivity.of(walk(painter).entries.take(60).associate { it.toPair() }, walk(market), walk(crude)))
        val flat = Sensitivity.of(walk(market), walk(market), walk(crude))
        assertFalse(flat?.clear == true)
    }

    @Test
    fun anEffectTakesTheNiftyOut() {
        fun bars(vararg closes: Double) = closes.mapIndexed { i, c ->
            Candle(LocalDate.of(2026, 1, 5).plusDays(i.toLong()).atTime(MarketClock.OPEN_TIME).atZone(MarketClock.ZONE).toInstant().toEpochMilli(), c, c, c, c, 0.0)
        }
        // Said on Monday evening, so Tuesday is the first session that could react.
        val evening = LocalDate.of(2026, 1, 5).atTime(18, 0).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
        val effect = PriceEffect.of(evening, bars(100.0, 105.0, 105.0), bars(100.0, 102.0, 102.0))
        assertEquals(3.0, effect.day!!, 1e-6)
    }

    @Test
    fun datesAResultByItsFilingAndMatchesTheQuarter() {
        val web = StockWeb.build(
            "BEL", "Bharat Electronics Limited", null,
            listOf(Filing(start, "Outcome of Board Meeting", "Bharat Electronics Limited has submitted to the Exchange, the financial results for the period ended September 30, 2025.", null)),
            emptyList(), emptyList(), emptyList(), emptyMap(),
        ) { emptyList() }
        assertEquals("Sep 2025", web.results.single().quarter?.period)
        assertTrue(web.missing.any { "Screener" in it })
    }

    @Test
    fun skipsMissingCnbcRows() {
        val closes = cnbcCloses(listOf(mapOf("tradeTime" to "20260105000000", "close" to "61.5"), mapOf("tradeTime" to "20260106000000", "close" to "0"), mapOf("close" to "5")))
        assertEquals(mapOf(LocalDate.of(2026, 1, 5) to 61.5), closes)
    }
}
