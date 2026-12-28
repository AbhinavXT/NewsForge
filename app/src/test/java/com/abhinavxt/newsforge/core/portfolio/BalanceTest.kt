package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.core.tag.Sector
import com.abhinavxt.newsforge.data.net.NseJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BalanceTest {

    private val sectors = mapOf("A" to Sector.BANKING, "B" to Sector.BANKING, "C" to Sector.IT, "E" to Sector.POWER)
    private val held = mapOf("A" to 400.0, "B" to 300.0, "C" to 200.0, "D" to 100.0)
    private val index = mapOf("A" to 0.25, "C" to 0.35, "E" to 0.40)

    private fun balance(
        values: Map<String, Double?> = held,
        index: Map<String, Double> = this.index,
        limits: BalanceLimits = BalanceLimits(),
    ) = Balance.of(values, sectors::get, index, limits)

    @Test
    fun weightsTopThreeAndOverlap() {
        val b = balance()
        assertEquals(listOf("A", "B", "C", "D"), b.stocks.map { it.name })
        assertEquals(0.4, b.stocks.first().share, 1e-9)
        assertEquals(0.9, b.top3Share!!, 1e-9)
        // min(.4,.25) + min(.2,.35); B and D are not in the index.
        assertEquals(0.45, b.overlap!!, 1e-9)
        assertEquals(0.55, b.activeShare!!, 1e-9)
    }

    @Test
    fun sectorsAreSetAgainstTheIndex() {
        val rows = balance().sectors
        assertEquals(listOf("Banking", "IT", Balance.NOT_CLASSIFIED, "Power"), rows.map { it.name })
        assertEquals(0.7, rows[0].mine, 1e-9)
        assertEquals(0.25, rows[0].nifty!!, 1e-9)
        assertEquals(0.0, rows[2].nifty!!, 1e-9)
        assertEquals(0.0, rows[3].mine, 1e-9)
        assertEquals(0.4, rows[3].nifty!!, 1e-9)
    }

    @Test
    fun whatIsOverALimitIsNamed() {
        val b = balance()
        assertEquals(
            listOf(BreachKind.STOCK to "A", BreachKind.STOCK to "B", BreachKind.SECTOR to "Banking", BreachKind.TOP3 to "A, B, C"),
            b.breaches.map { it.kind to it.name },
        )
    }

    @Test
    fun exactlyOnALimitIsNotOverIt() {
        assertTrue(balance(limits = BalanceLimits(stock = 0.4, sector = 0.7, top3 = 0.9)).breaches.isEmpty())
    }

    @Test
    fun unclassifiedIsNeverASectorBreach() {
        val b = Balance.of(mapOf("X" to 1.0, "Y" to 1.0), { null }, emptyMap(), BalanceLimits(stock = 1.0, top3 = 1.0))
        assertEquals(1.0, b.sectors.single().mine, 1e-9)
        assertTrue(b.breaches.isEmpty())
    }

    @Test
    fun unpricedHoldingsAreReportedNotValuedAtZero() {
        val b = balance(values = mapOf("A" to 100.0, "Z" to null, "Q" to 0.0))
        assertEquals(listOf("Q", "Z"), b.unpriced)
        assertEquals(listOf("A"), b.stocks.map { it.name })
        assertEquals(1.0, b.top3Share!!, 1e-9)
    }

    @Test
    fun nothingPricedGivesNoFigures() {
        val b = balance(values = mapOf("A" to null))
        assertNull(b.top3Share)
        assertNull(b.overlap)
        assertNull(b.activeShare)
        assertTrue(b.breaches.isEmpty())
    }

    @Test
    fun withoutAnIndexThereIsNoComparison() {
        val b = balance(index = emptyMap())
        assertNull(b.overlap)
        assertNull(b.activeShare)
        assertTrue(b.sectors.all { it.nifty == null })
    }

    @Test
    fun limitsAreHeldToFiveToHundredPercent() {
        assertEquals(BalanceLimits(0.05, 1.0, 0.5), BalanceLimits(0.0, 3.0, 0.5).clamped())
    }

    @Test
    fun aLimitThatIsNotANumberFallsBackToTheDefault() {
        val bad = BalanceLimits(Double.NaN, Double.POSITIVE_INFINITY, Double.NaN)
        assertEquals(BalanceLimits(), bad.clamped())
        assertEquals(balance().breaches, balance(limits = bad).breaches)
    }

    @Test
    fun threeOrFewerHoldingsNeverBreachTheTopThree() {
        val three = balance(values = mapOf("A" to 1.0, "C" to 1.0, "E" to 1.0))
        assertTrue(three.breaches.none { it.kind == BreachKind.TOP3 })
        val one = balance(values = mapOf("A" to 1.0))
        assertEquals(listOf(BreachKind.STOCK, BreachKind.SECTOR), one.breaches.map { it.kind })
    }

    @Test
    fun aHoldingWithoutAPriceIsWeighedAtCost() {
        val w = Balance.weighed(
            mapOf("A" to (10.0 to 50.0), "B" to (10.0 to 30.0), "C" to (5.0 to null), "D" to (2.0 to null)),
            mapOf("A" to 100.0, "C" to 20.0),
        )
        assertEquals(mapOf("A" to 1000.0, "B" to 300.0, "C" to 100.0, "D" to null), w.values)
        assertEquals(listOf("B"), w.atCost)
        assertEquals(listOf("D"), balance(values = w.values).unpriced)
    }

    @Test
    fun indexWeightsComeFromFreeFloatCap() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("nse/indices-data.json")!!.readBytes()
        val w = Balance.indexWeights(NseJson.rows(bytes))
        assertNull(w["NIFTY 50"])
        assertNotNull(w["HDFCBANK"])
        assertEquals(1.0, w.values.sum(), 1e-9)
    }

    @Test
    fun rowsWithoutCapsGiveNoWeights() {
        assertTrue(Balance.indexWeights(listOf(mapOf("symbol" to "A", "ffmc" to null), mapOf("symbol" to "B"))).isEmpty())
    }
}
