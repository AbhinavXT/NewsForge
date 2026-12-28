package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.portfolio.Payout
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Holder
import com.abhinavxt.newsforge.core.research.Quarter
import com.abhinavxt.newsforge.core.research.QuarterHolders
import com.abhinavxt.newsforge.core.research.ScoreMark
import com.abhinavxt.newsforge.core.research.Shareholders
import com.abhinavxt.newsforge.core.research.StrengthSnapshot
import com.abhinavxt.newsforge.core.research.Valuations
import com.abhinavxt.newsforge.core.research.Verdict
import com.abhinavxt.newsforge.data.brokerTargets
import com.abhinavxt.newsforge.data.model.ArticleSummary
import com.abhinavxt.newsforge.data.model.ScoredArticle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CompanyAnswersTest {

    private val bare = Fundamentals(
        symbol = "BEL", name = null, about = null, broadIndustry = null, industry = null, marketCapCrore = null,
        price = null, yearHigh = null, yearLow = null, pe = null, bookValue = null, dividendYield = null, roce = null,
        roe = null, promoterHolding = null, promoterChange = null, fiiHolding = null, diiHolding = null, fetchedAtMillis = 0L,
    )

    @Test
    fun missingFiguresAreLeftOutNotZero() {
        val text = CompanyAnswers.fundamentals(bare.copy(roe = 24.0))
        assertEquals("BEL\nROE 24.0%\nScreener.in page read 1 Jan.", text)
        assertEquals("These accounts are not enough for a fair value.", CompanyAnswers.valuation("BEL", bare, Valuations.of(bare), null))
    }

    @Test
    fun eachPointForAndAgainstStandsOnItsOwnLine() {
        val text = CompanyAnswers.fundamentals(bare.copy(pros = listOf("Debt free", "Pays out"), cons = listOf("Dear", "Slow")))
        assertTrue(text, "For:\n- Debt free\n- Pays out\nAgainst:\n- Dear\n- Slow\n" in text)
    }

    @Test
    fun lendersGetNoDebtRatioAndAreSaidToSkipQuality() {
        val years = mapOf("Mar 2025" to 100.0)
        val bank = bare.copy(
            price = 100.0, pe = 10.0, bookValue = 50.0,
            statements = mapOf("Net Profit" to years, "Borrowing" to years, "Reserves" to years, "Financing Profit" to years),
        )
        assertFalse(CompanyAnswers.fundamentals(bank).contains("debt"))
        assertTrue(CompanyAnswers.valuation("BEL", bank, Valuations.of(bank), Valuations.quality(bank)).contains("not made for lenders"))
    }

    @Test
    fun resultsSayWhenTheAccountsOrTheDateAreMissing() {
        assertEquals(
            "Screener.in did not answer for BEL, and no earlier page is kept.\nNo results date is known for BEL.",
            CompanyAnswers.results("BEL", null, null),
        )
        val quarters = listOf(Quarter("Sep 2025", 100.0, 10.0), Quarter("Sep 2026", null, 20.0))
        val text = CompanyAnswers.results("BEL", bare.copy(quarters = quarters), null)
        assertTrue(text.startsWith("BEL, quarter to Sep 2026: Profit grew."))
        assertFalse(text.contains("Sales"))
    }

    @Test
    fun noDividendsIsNotTheSameAsNoAnswer() {
        val today = LocalDate.of(2026, 12, 25)
        assertEquals("NSE did not answer.", CompanyAnswers.dividends("BEL", null, today, null))
        assertEquals("No dividend in the last year.", CompanyAnswers.dividends("BEL", ShareEvents(emptyList(), emptyList()), today, null))
        // Paid before a 1:1 bonus, so worth half as much a share today.
        val events = ShareEvents(
            listOf(Payout("BEL", LocalDate.of(2026, 8, 1), 10.0), Payout("BEL", LocalDate.of(2027, 1, 10), 2.0)),
            listOf(LocalDate.of(2026, 9, 1) to 2.0),
        )
        val text = CompanyAnswers.dividends("BEL", events, today, 100.0 to "NSE, 24 Dec")
        assertTrue(text.contains("BEL paid ₹5.00 a share in the last year, adjusted for a split or bonus."))
        assertTrue(text.contains("Yield 5.0% on ₹100.00 (NSE, 24 Dec)."))
        assertTrue(text.contains("Due: ₹2.00 a share, ex-date 10 Jan."))
    }

    @Test
    fun dividendsWithNoStatedAmountAreNeverShownAsTheWhole() {
        val today = LocalDate.of(2026, 12, 25)
        val part = ShareEvents(
            listOf(Payout("BEL", LocalDate.of(2026, 8, 1), 3.0, partial = true)),
            emptyList(),
            unpriced = listOf(LocalDate.of(2026, 3, 1), LocalDate.of(2027, 1, 5)),
        )
        val text = CompanyAnswers.dividends("BEL", part, today, 100.0 to "NSE, 24 Dec")
        assertTrue(text, text.contains("BEL paid at least ₹3.00 a share in the last year."))
        assertTrue(text, text.contains("Yield at least 3.0% on"))
        assertTrue(text, text.contains("1 Aug: at least ₹3.00"))
        assertTrue(text, text.contains("1 Mar: amount not stated"))
        assertTrue(text, text.contains("Due: a dividend, amount not stated, ex-date 5 Jan."))
        val unstated = ShareEvents(emptyList(), emptyList(), unpriced = listOf(LocalDate.of(2026, 3, 1)))
        assertEquals("BEL paid a dividend in the last year; its amount is not stated.", CompanyAnswers.dividends("BEL", unstated, today, null))
    }

    @Test
    fun holdersAndInvestorsSayHowMuchWasRead() {
        assertEquals("No shareholding filing was read for BEL.", CompanyAnswers.holders("BEL", emptyList()))
        val quarter = QuarterHolders("BEL", LocalDate.of(2026, 9, 30), listOf(Holder("Ashish Kacholia", 1.5, 10, false)))
        assertTrue(CompanyAnswers.holders("BEL", listOf(quarter)).endsWith("No earlier quarter to compare with."))
        val who = CompanyAnswers.investor("kacholia")
        val positions = Shareholders.positions(who, mapOf("BEL" to listOf(quarter)))
        assertEquals(
            "Ashish Kacholia:\nBEL 1.50% at Sep 2026\nFrom the 1 company read so far. A namesake would be counted too.",
            CompanyAnswers.positions(who, positions, 1),
        )
        assertEquals("No filings read yet. Start it on the Investors screen.", CompanyAnswers.positions(who, emptyList(), 0))
        assertThrows(DeskProblem::class.java) { CompanyAnswers.investor("ashish") }
        assertThrows(DeskProblem::class.java) { CompanyAnswers.investor("nobody") }
    }

    @Test
    fun scoreShowsTheNewestKeptOne() {
        assertEquals("BEL has not been scored yet. Open its page to score it.", CompanyAnswers.score("BEL", emptyList(), emptyList()))
        val kept = StrengthSnapshot("BEL", "2026-12-03", 62, Verdict.FAVOURABLE, emptyMap(), topFor = "Trend up")
        val old = ScoreMark("BEL", "2026-12-01", 58, Verdict.NEUTRAL, 400.0)
        assertEquals(
            "BEL buy score 62 of 100: Favourable, worked out 3 Dec.\nFor: Trend up\nUp 4 from 58 on 1 Dec.",
            CompanyAnswers.score("BEL", listOf(kept), listOf(old)),
        )
        val newer = old.copy(day = "2026-12-04", score = 40, verdict = Verdict.WEAK)
        val text = CompanyAnswers.score("BEL", listOf(kept), listOf(old, newer))
        assertTrue(text.startsWith("BEL buy score 40 of 100: Weak, worked out 4 Dec."))
        assertFalse(text.contains("Trend up"))
    }

    @Test
    fun aSameDayOrWeekendMarkWinsAndKeepsReasonsOnlyForTheSameScore() {
        val friday = StrengthSnapshot("BEL", "2026-12-04", 62, Verdict.FAVOURABLE, emptyMap(), topFor = "Trend up")
        val sameDay = ScoreMark("BEL", "2026-12-04", 40, Verdict.WEAK, 400.0)
        val text = CompanyAnswers.score("BEL", listOf(friday), listOf(sameDay))
        assertEquals("BEL buy score 40 of 100: Weak, worked out 4 Dec.", text)
        val saturday = sameDay.copy(day = "2026-12-05", score = 62, verdict = Verdict.FAVOURABLE)
        assertEquals(
            "BEL buy score 62 of 100: Favourable, worked out 5 Dec.\nFor: Trend up",
            CompanyAnswers.score("BEL", listOf(friday), listOf(saturday)),
        )
    }

    /** The alert snapshot is scored without filings; the one kept with the ledger mark gives that score's reasons. */
    @Test
    fun reasonsAreThoseOfTheScoreShown() {
        val alert = StrengthSnapshot("BEL", "2026-12-04", 62, Verdict.FAVOURABLE, emptyMap(), topFor = "Trend up")
        val recorded = alert.copy(score = 40, verdict = Verdict.WEAK, topFor = "Cheap", topAgainst = "Promoter selling")
        val mark = ScoreMark("BEL", "2026-12-04", 40, Verdict.WEAK, 400.0)
        assertEquals(
            "BEL buy score 40 of 100: Weak, worked out 4 Dec.\nFor: Cheap\nAgainst: Promoter selling",
            CompanyAnswers.score("BEL", listOf(recorded, alert), listOf(mark)),
        )
    }

    @Test
    fun peSaysWhyThereIsNoRange() {
        val years = mapOf("Mar 2023" to 1.0, "Mar 2024" to 1.0, "Mar 2025" to 1.0)
        fun accounts(pe: Double?, eps: Map<String, Double>) = bare.copy(pe = pe, statements = mapOf("Net Profit" to eps, "EPS in Rs" to eps))
        val losses = "No P/E history for BEL: it has made losses, or its earnings are not on Screener.in's page."
        assertEquals(losses, CompanyAnswers.pe("BEL", accounts(null, years), null, true))
        assertEquals(losses, CompanyAnswers.pe("BEL", accounts(10.0, years.mapValues { -1.0 }), null, true))
        assertTrue(CompanyAnswers.pe("BEL", accounts(10.0, years), null, false).startsWith("No past prices"))
        assertTrue(CompanyAnswers.pe("BEL", accounts(10.0, years), null, true).startsWith("Not enough history"))
    }

    @Test
    fun listsSayTheyCoverTheReadersOwnStocks() {
        val event = UpcomingEvent("1", "BEL", EventType.RESULTS, "Results", 0L, "f")
        assertTrue(CompanyAnswers.upcoming(EventType.RESULTS, listOf(event)).startsWith("Results coming up for your followed and held stocks:"))
        assertTrue(CompanyAnswers.upcoming(EventType.DIVIDEND, listOf(event)).startsWith("Dividends coming up for your followed and held stocks:"))
        assertTrue(CompanyAnswers.reported(listOf(Triple("BEL", 0L, "Q2"))).startsWith("Reported in the last three days by your followed and held stocks:"))
    }

    @Test
    fun targetsAreReadOnlyFromBrokerCallStories() {
        fun story(title: String, category: Category) = ScoredArticle(
            ArticleSummary(
                id = title, clusterId = title, title = title, summary = null, link = "l", sourceName = "Mint",
                category = category, tier = SourceTier.AGGREGATOR, publishedAt = 1L, symbols = listOf("BEL"), outletCount = 1, otherSources = emptyList(), read = false, saved = false,
            ),
            score = 0.0,
        )
        val notes = brokerTargets(
            listOf(story("BEL target price Rs 420", Category.PRICE_TARGET), story("BEL target price Rs 999", Category.OTHER)),
        )
        assertEquals(listOf(420.0), notes.map { it.price })
        assertEquals(
            "Only one recent broker target was found for BEL; two are needed for a range.",
            CompanyAnswers.targets("BEL", null, 1, null),
        )
    }
}
