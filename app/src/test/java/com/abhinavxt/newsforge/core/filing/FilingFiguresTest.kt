package com.abhinavxt.newsforge.core.filing

import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Quarter
import com.abhinavxt.newsforge.core.research.QuarterFigures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class FilingFiguresTest {
    private val url = "https://nsearchives.nseindia.com/corporate/INFY_14102026173000_SEOutcome.pdf"

    private fun quarter(end: String, filed: String, sales: Double, net: Double, consolidated: Boolean = true) =
        QuarterFigures("INFY", LocalDate.parse(end), consolidated, LocalDateTime.parse(filed), sales, null, net, null)

    private val held = listOf(
        quarter("2025-09-30", "2025-10-16T18:00", 1000.0, 100.0),
        quarter("2026-09-30", "2026-10-14T18:00", 1100.0, 90.0),
        quarter("2026-09-30", "2026-10-14T18:00", 900.0, 80.0, consolidated = false),
    )

    @Test
    fun aResultSaysSalesAndProfitAgainstAYearAgo() {
        assertEquals(
            "Q2 FY27, consolidated: Sales ₹1,100 crore (+10% on a year ago)  ·  Net profit ₹90.00 crore (-10% on a year ago)",
            FilingFigures.line(url, "Outcome of Board Meeting - Financial Results", held),
        )
    }

    @Test
    fun nothingForAnotherQuartersFilingOrWhatIsNoResult() {
        assertNull(FilingFigures.line(url.replace("14102026", "14072026"), "Financial results", held))
        assertNull(FilingFigures.line("https://x.com/results.pdf", "Financial results", held))
        assertNull(FilingFigures.line(url.replace("SEOutcome", "Allotment"), "Allotment of shares", held))
        assertNull(FilingFigures.line(url, "Outcome of Board Meeting", emptyList()))
    }

    private val named = "https://nsearchives.nseindia.com/corporate/INFY_14102026173000_"

    @Test
    fun resultsAreSaidByTheSubjectOrTheFilesName() {
        listOf(
            "INFY — Financial Result Updates",
            "Financial Results, 14 Oct 2026",
            "INFY — Integrated Filing- Financial",
            "Infosys Q2 results: profit up",
        ).forEach { assertTrue(it, FilingFigures.isResult("${named}SEOutcome.pdf", it)) }
        listOf("FinancialResults30092026.pdf", "OutcomeResults.pdf").forEach { assertTrue(it, FilingFigures.isResult(named + it, null)) }
    }

    @Test
    fun votingMeetingsAndOtherOutcomesAreNot() {
        listOf(
            "INFY — Outcome of Board Meeting",
            "Outcome of Board Meeting, 14 Oct 2026",
            "INFY — Shareholders meeting",
            "INFY — Voting Results",
            "INFY — Scrutinizers Report",
            "Results of Postal Ballot",
            "Voting results of the Annual General Meeting",
            "INFY — AGM results",
            "INFY — Board Meeting Intimation for Financial Results",
            "Closure of Trading Window till the financial results",
            "INFY — Fund raising",
        ).forEach {
            assertFalse(it, FilingFigures.isResult("${named}SEOutcome.pdf", it))
            assertNull(it, FilingFigures.line("${named}SEOutcome.pdf", it, held))
        }
        listOf("VotingResults.pdf", "ScrutinizersReportResults.pdf", "EGM_Results.pdf", "ResultingCompany.pdf").forEach {
            assertFalse(it, FilingFigures.isResult(named + it, "Outcome of Board Meeting"))
        }
    }

    @Test
    fun aBareOutcomeIsSettledByItsFirstPages() {
        val outcome = "${named}SEOutcome.pdf"
        assertTrue(FilingFigures.isUnclear(outcome, "Outcome of Board Meeting, 14 Oct 2026"))
        // A real name: the letter is an intimation to the exchange, and encloses results.
        assertTrue(FilingFigures.isUnclear("${named}SE_intimation_Financials_Signed.pdf", "Outcome of Board Meeting, 22 Oct 2026"))
        assertFalse(FilingFigures.isUnclear(outcome, "INFY — Board Meeting Intimation"))
        assertFalse(FilingFigures.isUnclear(outcome, "Financial Results"))
        assertFalse(FilingFigures.isUnclear(outcome, "INFY — Voting Results"))
        assertFalse(FilingFigures.isUnclear("${named}Allotment.pdf", "Allotment of shares"))

        listOf(
            "the Board of Directors of the\nCompany at its meeting held today, i.e., Thursday, October 22, 2026, has approved the unaudited\nfinancial results (consolidated and standalone) for the quarter and half year ended September 30, 2026.",
            "The Board has inter alia considered and approved:\n1. Audited Financial Results of the Company for the year ended March 31, 2026",
            "The Board took on record the Un-audited Financial Results for the quarter ended 30th June, 2026",
        ).forEach { assertTrue(it, FilingFigures.saysResults(listOf("To, BSE Limited", it))) }
        listOf(
            "The Board has approved raising of funds up to Rs 500 crore by a qualified institutions placement.",
            "The Board approved the appointment of Ms A as Chief Financial Officer with effect from 1 November 2026.",
            "A meeting of the Board is scheduled on October 22, 2026 to consider and approve the unaudited financial results for the quarter ended September 30, 2026.",
            "The trading window stays closed until 48 hours after the financial results are declared.",
        ).forEach { assertFalse(it, FilingFigures.saysResults(listOf(it))) }
        assertFalse(FilingFigures.saysResults(emptyList()))

        assertTrue(FilingFigures.line(outcome, "Outcome of Board Meeting", held, results = true)!!.startsWith("Q2 FY27, consolidated"))
    }

    private fun page(vararg quarters: Quarter) =
        Fundamentals(
            symbol = "INFY", name = null, about = null, broadIndustry = null, industry = null, marketCapCrore = null,
            price = null, yearHigh = null, yearLow = null, pe = null, bookValue = null, dividendYield = null, roce = null,
            roe = null, promoterHolding = null, promoterChange = null, fiiHolding = null, diiHolding = null,
            quarters = quarters.toList(), fetchedAtMillis = 0,
        )

    @Test
    fun aQuarterNotReadFromTheExchangeComesFromTheSavedPage() {
        val quarters = arrayOf(
            Quarter("Sep 2025", 1000.0, 100.0), Quarter("Dec 2025", 1010.0, 90.0), Quarter("Mar 2026", 1020.0, 90.0),
            Quarter("Jun 2026", 1030.0, 90.0), Quarter("Sep 2026", 1100.0, 90.0),
        )
        val said = FilingFigures.lineFromPage(url, "Financial Results", page(*quarters))
        assertEquals(
            "Q2 FY27, consolidated: Sales ₹1,100 crore (+10% on a year ago)  ·  Net profit ₹90.00 crore (-10% on a year ago)  ·  from Screener.in",
            said,
        )
        // A page read before this quarter was on it.
        assertNull(FilingFigures.lineFromPage(url, "Financial Results", page(*quarters.dropLast(1).toTypedArray())))
        assertNull(FilingFigures.lineFromPage(url, "Outcome of Board Meeting", page(*quarters)))
        // Half years are not quarters.
        assertNull(
            FilingFigures.lineFromPage(
                url, "Financial Results",
                page(Quarter("Sep 2025", 1.0, 1.0), Quarter("Mar 2026", 1.0, 1.0), Quarter("Sep 2026", 1.0, 1.0)),
            ),
        )
    }

    @Test
    fun theDayIsReadFromTheExchangesName() {
        assertEquals(LocalDate.of(2026, 10, 14), FilingFigures.filedOn(url))
        assertEquals(LocalDate.of(2026, 10, 14), FilingFigures.filedOn("https://x.com/A_14102026_r.pdf"))
        assertNull(FilingFigures.filedOn("https://x.com/A_99992026_r.pdf"))
    }
}
