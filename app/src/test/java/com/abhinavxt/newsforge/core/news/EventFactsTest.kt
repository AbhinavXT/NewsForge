package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.news.Currency.INR
import com.abhinavxt.newsforge.core.news.Currency.USD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventFactsTest {

    private fun reads(text: String, vararg expected: Money) = assertEquals(text, expected.toList(), EventFacts.money(text))

    private fun inr(value: Double) = Money(INR, value)

    @Test
    fun readsEveryWayOfWritingRupees() {
        reads("BEL bags ₹500 crore order", inr(5e9))
        reads("BEL bags Rs 500 crore order", inr(5e9))
        reads("BEL bags Rs. 500 cr order", inr(5e9))
        reads("POWERGRID approves Rs 4,000 Crore loan", inr(4e10))
        reads("SBI to raise INR 500 crore", inr(5e9))
        reads("ICRA rates SBI's INR100 Billion bonds", inr(1e11))
        reads("SBI eyes 100 billion rupees in bonds", inr(1e11))
        reads("SBI eyes ₹10,000-crore bond issue", inr(1e11))
        reads("BEL order inflow hits 10,000-crore mark", inr(1e11))
        reads("Capex of Rs 1.2 lakh crore planned", inr(1.2e12))
        reads("Six get Rs 2 lakh insurance cheques", inr(2e5))
        reads("Shares close at 1083 rupees", inr(1083.0))
        reads("Citi keeps Buy, ₹1,300 target", inr(1300.0))
    }

    @Test
    fun readsForeignMoneyApartFromRupees() {
        reads("SBI eyes $1.1 billion", Money(USD, 1.1e9))
        reads("$1.8B bonanza awaits SBI", Money(USD, 1.8e9))
        reads("Raises US$ 500 million", Money(USD, 5e8))
        reads("Deal worth 200 million dollars", Money(USD, 2e8))
    }

    @Test
    fun readsRanges() {
        reads("SBI to raise ₹500-600 crore", Money(INR, 5e9, 6e9))
        reads("Orders of Rs 500 to Rs 600 crore", Money(INR, 5e9, 6e9))
        reads("Issue of 500-600 crore", Money(INR, 5e9, 6e9))
    }

    @Test
    fun leavesOutSizesOfTheCompanyItself() {
        reads("BEL order book at Rs 75,000 crore")
        reads("BEL's Rs 75,000 crore order book")
        reads("Market cap of Rs 2 lakh crore")
        reads("Infosys revenue up 5% at Rs 44,000 crore")
        reads("Turnover rises to Rs 900 crore")
        reads("BEL bags Rs 500 crore order, order book at Rs 75,000 crore", inr(5e9))
        reads("BEL order book at Rs 75,000 crore after Rs 500 crore order", inr(5e9))
        // A mention of revenue elsewhere does not disown the order.
        reads("Revenue boost for BEL as it bags Rs 500 crore order", inr(5e9))
    }

    @Test
    fun readsBothAmountsAndLeadsWithTheFirst() {
        val facts = facts(story("BEL bags Rs 500 crore order and Rs 200 crore repeat deal worth $20 million"))
        assertEquals(listOf(inr(5e9), inr(2e9), Money(USD, 2e7)), facts.money)
        assertEquals(mapOf(INR to inr(5e9), USD to Money(USD, 2e7)), facts.lead)
        reads("SBI sells 3 lakh shares, 5% stake")
    }

    @Test
    fun readsPeriods() {
        assertEquals(Period(2, null), facts(story("Infosys Q2 results")).period)
        assertEquals(Period(2, 2027), facts(story("Infosys Q2FY27 results")).period)
        assertEquals(Period(2, null), facts(story("Infosys September quarter profit up")).period)
        assertEquals(Period(3, 2027), facts(story("Results for the quarter ended December 31, 2026")).period)
        assertEquals(Period(4, 2026), facts(story("Results for quarter ended 31 March 2026")).period)
        assertTrue(facts(story("Results for quarter ended September 30, 2026")).days.isEmpty())
    }

    @Test
    fun readsDaysStanceCustomerAndNumbers() {
        assertEquals(setOf("12-16", "WEDNESDAY"), facts(story("Top traded 16-Dec-2026")).days)
        assertEquals(setOf("12-16", "WEDNESDAY"), facts(story("News 2026-12-16")).days)
        assertEquals(setOf("12-15"), facts(story("SBI raises rates from December 15")).days)
        assertNull(facts(story("SBI raises rates from December 15")).customer)
        assertNull(facts(story("Raises target to Rs 500 from Rs 400")).customer)
        assertEquals(Stance.DENIED, facts(story("Zee denies merger talks")).stance)
        assertEquals(Stance.NONE, facts(story("Infosys second quarter profit up")).stance)
        assertEquals(setOf("777", "30"), facts(story("SBI raises rates by 30 bps, floats 777-day plan in 2026, up 5%")).numbers)
        assertEquals(setOf("nhai"), facts(story("Order from NHAI for road")).customer?.words)
        assertTrue("nhai" in facts(story("Order from National Highways Authority of India")).customer!!.initials)
    }

    @Test
    fun aFilingIsReadFromItsDetailAndOwnsItsSymbol() {
        val facts = facts(filing("BEL — Award of Order(s)", "Received an order worth Rs 500 crore from Indian Navy for radars"))
        assertEquals(listOf("BEL"), facts.named)
        assertEquals(inr(5e9), facts.lead[INR])
        assertEquals(setOf("navy"), facts.customer?.words)
    }

    @Test
    fun knowsStoriesThatStandByThemselves() {
        assertTrue(EventFacts.isReferencePage("SBIN Share Price Today - State Bank of India on NSE/BSE"))
        assertTrue(EventFacts.isReferencePage("NSE:SBIN Chartbild von DrAnandM"))
        assertTrue(EventFacts.isReferencePage("SBI share price target 2030"))
        assertFalse(EventFacts.isReferencePage("BEL bags Rs 500 crore order"))
        assertTrue(facts(story("Key facts: Citi keeps Buy, ₹1,300 target on SBI")).alone)
        assertTrue(facts(story("Jefferies says buy SBI after Q2")).alone)
        assertFalse(facts(story("HSBC cuts India GDP forecast")).alone)
    }
}
