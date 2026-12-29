package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MinorStoriesTest {

    private fun minor(v: NewsVersion) = MinorStories.isMinor(v, "BEL", LEXICON)

    private fun assertMinor(vararg titles: String) = titles.forEach { assertTrue(it, minor(story(it))) }

    private fun assertKept(vararg titles: String) = titles.forEach { assertFalse(it, minor(story(it))) }

    @Test
    fun `reference pages are minor`() = assertMinor(
        "Bharat Electronics share price today",
        "BEL Share Price - Live NSE quote",
        "BEL Stock Price & Chart",
        "Bharat Electronics Financials: Income Statement and Cash Flow",
        "BEL price prediction for next year",
        "BEL recruitment for trainee engineers",
        "BEL admit card released",
        "Defence index explained",
    )

    @Test
    fun `round-ups are minor`() = assertMinor(
        "Stocks to watch: BEL, Infosys",
        "Stocks in focus today: BEL and Infosys",
        "Top gainers today: BEL leads",
        "BEL among buzzing stocks",
        "Trade setup for Monday",
        "Market wrap: a quiet day",
        "A fund's top 10 holdings",
        "BEL vs Infosys vs TCS: which is better?",
        "Infosys, TCS, Wipro and BEL in the week ahead",
    )

    @Test
    fun `naming another company with nothing to report is a passing mention`() {
        assertMinor("Infosys opens a campus for its staff")
        assertKept("Govt plans a new rule for defence suppliers")
    }

    @Test
    fun `another company's event or figure is a passing mention too`() = assertMinor(
        "Infosys bags order for radar software",
        "Infosys to acquire a stake in a radar maker",
        "Infosys says margins may widen 3%",
        "Shares of Infosys: firm wins Rs 40 crore work",
    )

    @Test
    fun `a name the app does not know standing first keeps the story`() = assertKept(
        "Zentrix beats Infosys to radar work worth Rs 40 crore",
        "Zentrix bags order, Infosys loses out",
        "Jefferies says buy Infosys",
    )

    @Test
    fun `this company in the headline keeps another company's story`() = assertKept(
        "Infosys and BEL sign a pact for radar software",
        "Infosys wins Rs 40 crore work from BEL",
    )

    @Test
    fun `a company of this one's house is not a passing mention`() {
        fun of(title: String, symbol: String) = MinorStories.isMinor(story(title), symbol, LEXICON)
        assertFalse(of("SBI Card profit rises 3%", "SBIN"))
        assertTrue(of("Infosys profit rises 3%", "SBIN"))
    }

    @Test
    fun `a line that tells only of a small price move is minor`() = assertMinor(
        "Bharat Electronics shares rise 2%",
        "BEL stock slips on Tuesday",
        "Bharat Electronics rises Thursday, outperforms competitors",
        "BEL shares fell 2.4% to close at 310 rupees",
        "BEL shares slide over 2% amid broader market weakness",
    )

    @Test
    fun `a price line that tells of anything else stays`() = assertKept(
        "BEL shares rise 2% after Q2 profit jumps",
        "BEL shares slip 1% as company reports cyber incident",
        "BEL shares up 3% on export nod",
        "Why are BEL shares down today? Reform delayed",
        "BEL shares gain 2% after winning order",
    )

    @Test
    fun `a move of five percent or a circuit stays`() = assertKept(
        "Bharat Electronics shares rise 5%",
        "BEL stock falls nearly 8 per cent",
        "BEL shares hit upper circuit",
        "BEL stock locked in lower circuit",
        "Stocks to watch: BEL after 6% rally",
    )

    @Test
    fun `a percentage of five or more keeps a price line wherever it stands`() {
        assertKept("BEL shares down Rs 45, 5.6%", "BEL shares rise over 2 days by 12%")
        assertMinor("BEL shares down Rs 45, 4.6%", "BEL shares rise over 2 days by 2%")
    }

    @Test
    fun `a label over this company's own news does not fold it`() {
        assertKept(
            "Stocks in focus today: Bharat Electronics Q2 results beat estimates",
            "Trade setup: BEL gets SEBI show cause notice",
            "BEL share price live: regulator halts new accounts",
        )
        assertMinor(
            "Stocks in focus today: BEL shares rise",
            "Trade setup: BEL and Infosys",
            "BEL share price live: stock slips in early trade",
            "BEL Share Price - Live NSE quote",
            "BEL Financials: Income Statement and Cash Flow",
        )
    }

    @Test
    fun `news after a price label needs no mark before it`() {
        assertKept("BEL share price today falls as govt ends its monopoly", "Stocks in focus today BEL wins export nod")
        assertMinor("BEL share price today falls in early trade", "BEL share price live updates", "BEL recruitment for trainee engineers")
    }

    @Test
    fun `a story shown as General is not folded for that`() {
        val line = "BEL shares rise 2%"
        assertFalse(minor(story(line, category = Category.ORDER_WIN)))
        assertTrue(minor(story(line, category = Category.OTHER)))
    }

    @Test
    fun `a forecast return is not a move`() = assertMinor("Stocks to buy: BEL, Infosys with up to 20% returns")

    @Test
    fun `an exchange filing or an official source stays`() {
        assertFalse(minor(filing("BEL — Updates", "Stocks to watch")))
        assertFalse(minor(story("Stocks to watch: BEL, Infosys").copy(tier = SourceTier.OFFICIAL)))
    }

    @Test
    fun `a saved story stays`() {
        assertFalse(minor(story("Stocks to watch: BEL, Infosys").copy(saved = true)))
    }

    @Test
    fun `price-only asks for no other category`() {
        assertFalse(minor(story("BEL shares rise 2%", category = Category.RESULTS)))
    }

    @Test
    fun `this company's own event stays whatever the headline opens with`() = assertKept(
        "Stocks to watch: BEL bags Rs 40 crore order",
        "Bharat Electronics share price today: stake sale talk",
    )

    @Test
    fun `an entry is minor only if every version is`() {
        val page = story("BEL shares rise 2%", id = "a", cluster = "x", at = START)
        val real = story("BEL shares rise 2% after order win", id = "b", cluster = "x", at = START + HOUR)
        fun entries(vararg v: NewsVersion) = NewsGroups.of(v.toList(), "BEL", { minor(it) }, LEXICON)

        assertEquals(listOf(true), entries(page).map { it.minor })
        val together = entries(page, page.copy(id = "c", link = "https://example.com/c", source = "Other", title = "BEL order win lifts shares"))
        assertEquals(listOf(false), together.map { it.minor }.distinct())
        assertTrue(entries(page, real).filter { e -> e.versions.any { it.id == "b" } }.none { it.minor })
    }
}
