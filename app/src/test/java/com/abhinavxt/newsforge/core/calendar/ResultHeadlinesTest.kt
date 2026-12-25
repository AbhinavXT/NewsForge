package com.abhinavxt.newsforge.core.calendar

import com.abhinavxt.newsforge.core.model.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every line here came through the app's own feeds on 25 December 2026. */
class ResultHeadlinesTest {
    @Test
    fun realResultsPass() = listOf(
        "Mehta Hitech Industries Q2 Results FY27: PAT up 31.38%",
        "Mehta Hitech September Profit Rises 31% as Revenue Gains 31%",
        "BF Utilities Q2FY27 Results: Net loss widens to ₹2.5 crore, revenue down 20.9%",
        "SBC Exports Q4 PAT surges 105% YoY to ₹8.20 Cr on robust revenue growth",
        "Emmvee Photovoltaic Q2FY27 results: Net profit up 60.6% YoY to ₹382 crore",
    ).forEach { assertTrue(it, ResultHeadlines.isReport(it)) }

    @Test
    fun datesPagesAndOtherNewsDoNot() = listOf(
        "ENDURANCE — Board Meeting Intimation",
        "Mankind Pharma Q3 Results: Date, Time, Dividend News, Earnings Call Schedule And More",
        "MedPlus Q3 Results 2027 Date: Pharmacy Chain To Announce December Quarter Earnings On January 28",
        "Transline Technologies IPO: Profit surges 45%, Samsung-linked funds join anchor book",
        "SCI Share Price Today - Shipping Corporation of India on NSE/BSE",
        "BASF INDIA Stock/Share price , NSE/BSE Forecast News and Live Quotes",
        "LCC Projects (NSEI:LCCPROJECT) - Stock Analysis",
        "HUL down 7% over 5 years: Is it a Buy, Hold or Sell now after Q2 volume pick-up?",
        "Carlsberg India Limited Income Statement – NSE:CARLINDIA",
    ).forEach { assertFalse(it, ResultHeadlines.isReport(it)) }

    @Test
    fun anExchangeNoticeIsJudgedByWhatItSays() {
        assertFalse(ResultHeadlines.isReport("ARE&M — Financial Results", "To consider and approve the financial results for the period ended December 31, 2026"))
        assertFalse(ResultHeadlines.isReport("MEDPLUS — Financial Results", "Intimation of Board Meeting under Regulation 29 of SEBI"))
        assertTrue(ResultHeadlines.isReport("ARE&M — Financial Results", "Submission of unaudited financial results for the quarter ended December 31, 2026"))
    }

    @Test
    fun aNoticeOfAMeetingIsOrdinaryNews() {
        assertEquals(Category.OTHER, ResultHeadlines.category(Category.RESULTS, "ENDURANCE — Board Meeting Intimation", null))
        assertEquals(Category.RESULTS, ResultHeadlines.category(Category.RESULTS, "SBC Exports Q4 PAT surges 105% YoY to ₹8.20 Cr", null))
        assertEquals(Category.DIVIDEND, ResultHeadlines.category(Category.DIVIDEND, "Board Meeting Intimation", null))
    }
}
