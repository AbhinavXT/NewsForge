package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ResearchChangesTest {
    private val today = LocalDate.parse("2026-12-24")
    private val tcs = ScreenerParser.parse("TCS", javaClass.getResource("/research/screener-tcs.html")!!.readText(), 1_000)!!

    private fun quarters(vararg q: Pair<String, Double?>) = q.map { Quarter(it.first, it.second, it.second) }
    private val june = quarters("Jun 2025" to 100.0, "Sep 2025" to 110.0, "Dec 2025" to 100.0, "Mar 2026" to 100.0, "Jun 2026" to 120.0)
    private val september = june + quarters("Sep 2026" to 132.0)

    private fun page(
        results: List<Quarter> = june, promoters: Map<String, Double> = emptyMap(), at: Long = 1_000, consolidated: Boolean = true,
    ) = tcs.copy(quarters = results, quarterlyHoldings = mapOf("Promoters" to promoters), fetchedAtMillis = at, consolidated = consolidated)

    /** Each reading in turn against the memory the last left; the changes of each. */
    private fun see(vararg readings: StockReading): List<List<ResearchChange>> {
        var memory: StockMemory? = null
        return readings.map { r -> ResearchChanges.compare(memory, r, today, 5).let { memory = it.first; it.second } }
    }

    private fun texts(vararg readings: StockReading) = see(*readings).last().map { it.text }

    @Test
    fun firstSightReportsNothingAndTheSameAgainNothing() {
        val holders = listOf(quarter("2026-06-30", "Vijay Kedia" to 1.0), quarter("2026-09-30", "Vijay Kedia" to 2.0))
        val reading = StockReading(page(september, mapOf("Jun 2026" to 70.0, "Sep 2026" to 60.0)), holders, close(1.0))
        assertEquals(listOf(emptyList<ResearchChange>(), emptyList()), see(reading, reading))
    }

    @Test
    fun aLaterQuarterIsSaidWithBothFigures() {
        assertEquals(
            listOf("Sep 2026 quarter results: sales and profit grew together. Profit ₹132 crore, against ₹110 crore in Sep 2025."),
            texts(StockReading(page()), StockReading(page(september, at = 2_000))),
        )
    }

    @Test
    fun restatedFiguresAndAnOlderPageAreNotNews() {
        val restated = june.dropLast(1) + quarters("Jun 2026" to 90.0)
        assertEquals(emptyList<String>(), texts(StockReading(page()), StockReading(page(restated, at = 2_000))))
        // An older copy of the page must not take the memory back, or the newer one reads as news again.
        val found = see(
            StockReading(page(promoters = mapOf("Sep 2026" to 70.0), at = 2_000, consolidated = false)),
            StockReading(page(promoters = mapOf("Sep 2026" to 70.0), at = 1_000)),
        )
        assertEquals(emptyList<ResearchChange>(), found[1])
        var memory = ResearchChanges.compare(null, StockReading(page(september, at = 2_000)), today, 1).first
        memory = ResearchChanges.compare(memory, StockReading(page(consolidated = false, at = 1_000)), today, 2).first
        assertEquals(true to "Sep 2026", memory.consolidated to memory.results)
    }

    @Test
    fun unknownKeepsTheOldMemory() {
        val blank = june + quarters("Sep 2026" to null)
        val found = see(
            StockReading(page(promoters = mapOf("Jun 2026" to 70.0))),
            StockReading(page(blank, at = 2_000)),
            StockReading(page(september, mapOf("Jun 2026" to 70.0, "Sep 2026" to 69.0), at = 3_000)),
        )
        assertEquals(emptyList<ResearchChange>(), found[1])
        assertEquals(listOf(ChangeKind.RESULTS, ChangeKind.PROMOTERS), found[2].map { it.kind })
    }

    @Test
    fun aHalfYearlyReporterIsComparedByDate() {
        val march = quarters("Mar 2024" to 50.0, "Sep 2024" to 60.0, "Mar 2025" to 70.0, "Sep 2025" to 80.0, "Mar 2026" to 90.0)
        val said = texts(StockReading(page(march)), StockReading(page(march + quarters("Sep 2026" to 100.0), at = 2_000))).single()
        assertTrue(said, said.startsWith("Sep 2026 half year results: ") && said.endsWith("against ₹80 crore in Sep 2025."))
    }

    @Test
    fun promotersNeedHalfAPoint() {
        fun move(to: Double) = texts(
            StockReading(page(promoters = mapOf("Jun 2026" to 72.10))),
            StockReading(page(promoters = mapOf("Jun 2026" to 72.10, "Sep 2026" to to), at = 2_000)),
        )
        assertEquals(emptyList<String>(), move(71.61))
        assertEquals(listOf("Promoters held 71.60% in Sep 2026, down from 72.10% in Jun 2026. They sold, or new shares were issued."), move(71.60))
        assertEquals(listOf("Promoters held 72.60% in Sep 2026, up from 72.10% in Jun 2026."), move(72.60))
    }

    private fun quarter(end: String, vararg held: Pair<String, Double>) =
        QuarterHolders("TCS", LocalDate.parse(end), held.map { Holder(it.first, it.second, (it.second * 1000).toLong(), false) })

    @Test
    fun aBigInvestorComingGoingOrMovingAQuarterPoint() {
        val before = quarter("2026-06-30", "Vijay Kedia" to 1.5, "Dolly Khanna" to 1.2, "Nemish Shah" to 2.0, "Ashish Dhawan" to 2.0)
        val after = quarter("2026-09-30", "Vijay Kedia" to 1.75, "Mukul Agrawal" to 1.1, "Nemish Shah" to 2.24, "Ashish Dhawan" to 2.0)
        val said = texts(StockReading(page(), listOf(before)), StockReading(page(), listOf(before, after)))
        assertEquals(
            setOf(
                "Vijay Kedia held 1.75% for the quarter to Sep 2026, up from 1.50% in Jun 2026.",
                "Mukul Agrawal is newly named with 1.10% for the quarter to Sep 2026; not above 1% in Jun 2026.",
                "Dolly Khanna is no longer named above 1% for the quarter to Sep 2026; held 1.20% in Jun 2026.",
            ),
            said.toSet(),
        )
    }

    @Test
    fun withoutTheQuarterBeforeTheHoldersAreNotKnown() {
        val june = quarter("2026-06-30", "Vijay Kedia" to 1.5)
        val september = quarter("2026-09-30", "Vijay Kedia" to 2.0)
        val december = quarter("2026-12-31", "Vijay Kedia" to 3.0)
        val found = see(StockReading(page(), listOf(june)), StockReading(page(), listOf(june, december)), StockReading(page(), listOf(june, september, december)))
        assertEquals(emptyList<ResearchChange>(), found[1])
        assertEquals("Vijay Kedia held 3.00% for the quarter to Dec 2026, up from 2.00% in Sep 2026.", found[2].single().text)
    }

    private fun close(price: Double, day: LocalDate = today) = LastClose(day, price)
    private val fair = Valuations.of(tcs)!!.fair
    private fun at(times: Double, page: Fundamentals = tcs) = StockReading(page, close = close(fair * times))

    @Test
    fun fairValueCrossedByFivePerCent() {
        assertEquals(emptyList<String>(), texts(at(1.2), at(0.96)))
        val said = texts(at(1.2), at(0.94)).single()
        assertTrue(said, said.startsWith("Price is now below fair value: ₹") && "The price moved, not the fair value." in said)
    }

    @Test
    fun aPriceHoveringAtTheValueKeepsItsSide() {
        val found = see(at(1.2), at(0.98), at(1.02), at(0.97), at(1.06))
        assertEquals(List(5) { 0 }, found.map { it.size })
    }

    @Test
    fun itSaysWhenTheValueMovedRatherThanThePrice() {
        // Earnings and book value twice as high: the same price is now below what they are worth.
        val eps = tcs.statements.getValue("EPS in Rs")
        val better = tcs.copy(statements = tcs.statements + ("EPS in Rs" to eps.mapValues { it.value * 2 }), bookValue = tcs.bookValue!! * 2, fetchedAtMillis = 2_000)
        val said = texts(at(1.1), at(1.1, better)).single()
        assertTrue(said, "The fair value moved, not the price." in said)
    }

    @Test
    fun noFairValueChangeForLendersLossMakersStaleClosesOrASplit() {
        val lender = tcs.copy(statements = tcs.statements + ("Financing Profit" to emptyMap()))
        val loss = tcs.copy(statements = tcs.statements + ("EPS in Rs" to mapOf("TTM" to -3.0)))
        for (p in listOf(lender, loss)) assertEquals(emptyList<String>(), texts(at(3.0, p), at(0.1, p)))
        assertEquals(emptyList<String>(), texts(at(1.2), StockReading(tcs, close = close(fair * 0.5, today.minusDays(8)))))
    }

    private val bonus = PriceEvent("TCS", today.minusDays(3), PriceAction.BONUS, 0.5)

    /** A sight at [times] the value on [day], with [events] the ex-dates known from [from] on; null for none known. */
    private fun sight(times: Double, day: LocalDate, events: List<PriceEvent>?, page: Fundamentals = tcs, from: LocalDate = today.minusDays(400)) =
        StockReading(page, close = close(fair * times, day), actions = { a, b -> events?.takeIf { from <= a }?.filter { it.exDate in a..b } })

    @Test
    fun aCrossingWaitsUntilTheActionsAreKnown() {
        val read = tcs.copy(fetchedAtMillis = java.time.Instant.parse("2026-12-14T12:00:00Z").toEpochMilli())
        val before = sight(1.2, today.minusDays(5), emptyList(), read)
        val unknown = sight(0.5, today, null, read)
        val found = see(before, unknown, unknown, sight(0.5, today, emptyList(), read), sight(0.5, today, emptyList(), read))
        assertEquals(listOf(0, 0, 0, 1, 0), found.map { it.size })
        // It was a bonus after all: nothing is said.
        assertEquals(emptyList<ResearchChange>(), see(before, unknown, sight(0.5, today, listOf(bonus), read)).last())
    }

    @Test
    fun aSplitBetweenTheSightsLeavesTheOldPriceOut() {
        // Read before the ex-date, then a fresh page after it.
        val fresh = tcs.copy(fetchedAtMillis = java.time.Instant.parse("2026-12-23T12:00:00Z").toEpochMilli())
        val then = today.minusDays(20)
        val old = tcs.copy(fetchedAtMillis = java.time.Instant.parse("2026-12-04T12:00:00Z").toEpochMilli())
        val memory = ResearchChanges.compare(null, sight(1.2, then, emptyList(), old), then, 1).first
        val said = ResearchChanges.compare(memory, sight(0.5, today, listOf(bonus.copy(exDate = today.minusDays(12))), fresh), today, 2)
            .second.single().text
        assertTrue(said, said.startsWith("Price is now below fair value: ") && "It was" !in said && "moved" !in said)
    }

    @Test
    fun aPageFromBeforeASplitIsNotSetBesideTheClose() {
        val found = see(sight(1.2, today, emptyList()), sight(0.5, today, listOf(bonus), tcs.copy(fetchedAtMillis = java.time.Instant.parse("2026-12-14T12:00:00Z").toEpochMilli())))
        assertEquals(emptyList<ResearchChange>(), found.last())
    }

    @Test
    fun aMissingFigureAYearBeforeIsNotAMissingPeriod() {
        fun said(then: Double?) = texts(
            StockReading(page()), StockReading(page(june.map { if (it.period == "Sep 2025") Quarter(it.period, then, then) else it } + quarters("Sep 2026" to 132.0), at = 2_000)),
        ).single()
        assertEquals("Sep 2026 quarter results are in: profit ₹132 crore. The page shows no profit figure for Sep 2025.", said(null))
        assertEquals("Sep 2026 quarter results are in: profit ₹132 crore, against ₹0.0 crore in Sep 2025.", said(0.0))
    }

    @Test
    fun smallCroresShowADecimalAndNeverMinusZero() {
        val small = june.dropLast(2) + quarters("Mar 2026" to 1.0, "Jun 2026" to 1.0)
        val year = quarters("Jun 2025" to -0.01, "Sep 2025" to -0.04, "Dec 2025" to 1.0, "Mar 2026" to 1.0, "Jun 2026" to 1.2)
        fun said(a: List<Quarter>, b: List<Quarter>) = texts(StockReading(page(a)), StockReading(page(b, at = 2_000))).single()
        assertTrue(said(small, small + quarters("Sep 2026" to 1.4)).contains("Profit ₹1.4 crore, against ₹110 crore"))
        assertTrue(said(year, year + quarters("Sep 2026" to 9.0)).contains("Profit ₹9.0 crore, against ₹0.0 crore"))
    }

    @Test
    fun aPageReadAgainWithWholeSecondTimesIsNotOlder() {
        val found = see(StockReading(page(at = 2_500)), StockReading(page(september, at = 2_000)))
        assertEquals(1, found.last().size)
    }

    @Test
    fun sinceIsNoOlderThanWhatIsKeptOrTheFirstSightOfWhatIsShown() {
        val day = 24L * 60 * 60 * 1000
        val memory = mapOf("A" to StockMemory("A", firstSeenMillis = 10 * day), "B" to StockMemory("B", firstSeenMillis = 200 * day))
        assertEquals(200 * day, ResearchChanges.since(memory, setOf("A", "B", "NEVER"), 201 * day))
        assertEquals(111 * day, ResearchChanges.since(memory, setOf("A"), 201 * day))
        assertEquals(null, ResearchChanges.since(memory, setOf("NEVER"), 201 * day))
    }

    @Test
    fun aSwitchToStandaloneAccountsResetsQuietly() {
        val found = see(StockReading(page()), StockReading(page(september, at = 2_000, consolidated = false)))
        assertEquals(emptyList<ResearchChange>(), found[1])
        val alone = javaClass.getResource("/research/screener-tcs.html")!!.readText().replace("data-consolidated=\"true\"", "data-consolidated=\"false\"")
        assertEquals(false, ScreenerParser.parse("TCS", alone, 1)!!.consolidated)
        assertEquals(true, tcs.consolidated)
    }

    @Test
    fun aScoreChangeSaysBeforeAfterAndTheDay() {
        val change = StrengthChange("TCS", Verdict.NEUTRAL, Verdict.FAVOURABLE, 55, 66, Pillar.entries.first(), 12, null, false)
        assertEquals(
            "Buy score up from Neutral (55) to Favourable (66) after the close on 24 Dec 2026. ${Pillar.entries.first().label} +12 drove it.",
            ResearchChanges.score(change, today, 1).text,
        )
    }
}
