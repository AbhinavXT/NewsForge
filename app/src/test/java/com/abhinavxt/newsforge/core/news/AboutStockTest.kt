package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.model.Category
import org.junit.Assert.assertEquals
import org.junit.Test

class AboutStockTest {

    private fun about(title: String, symbol: String = "SBIN") = AboutStock.of(story(title), symbol, LEXICON)

    private fun assertAbout(expected: About, vararg titles: String) = titles.forEach { assertEquals(it, expected, about(it)) }

    @Test
    fun `a headline that names it is its own`() = assertAbout(
        About.OWN,
        "SBI raises lending rates",
        "SBI board recommends dividend",
        "SBI says buyback is not planned",
        "SBI Securities IPO planned for next year",
        "SBI home loan to get costlier",
        "Infosys and SBI sign a pact",
    )

    @Test
    fun `named only as the broker is another's story`() = assertAbout(
        About.ANOTHERS,
        "Zentrix Mills IPO: SBI Securities recommends subscribing",
        "Zentrix Mills a good bet, says SBI Securities",
        "SBI Securities sees upside in Zentrix Mills",
    )

    @Test
    fun `named only as the lender is another's story`() {
        assertAbout(About.ANOTHERS, "SBI loan to Zentrix Mills under review", "Zentrix Mills seeks Rs 900 crore loan from SBI")
        assertAbout(About.OWN, "SBI loan book grows", "Is a home loan from SBI cheaper now?")
    }

    @Test
    fun `a short name the app does not match may be this one's`() {
        assertEquals(About.UNNAMED, about("Reliance to buy a stake in Infosys", "RELIANCE"))
        assertEquals(About.ANOTHERS, about("Zentrix to buy a stake in Infosys", "RELIANCE"))
    }

    @Test
    fun `a headline of another company is another's`() = assertAbout(About.ANOTHERS, "Zentrix to buy a stake in Infosys")

    @Test
    fun `a headline naming no company it knows may be its own`() = assertAbout(
        About.UNNAMED,
        "Lender raises deposit rates",
        "Zentrix wins a large order",
        "Payments arm files for IPO",
    )

    @Test
    fun `a new issue of an unnamed company is another's`() = assertAbout(
        About.ANOTHERS,
        "Zentrix Mills IPO booked twice on day one",
        "Zentrix Mills GMP points to a weak start",
        "Zentrix Mills lists at a premium",
    )

    @Test
    fun `another Tata headline does not pass by the two Tata Motors pages`() {
        for (symbol in listOf("TMPV", "TMCV")) {
            assertEquals(symbol, false, AboutStock.isPassing("Tata Steel output rises", symbol, LEXICON))
            assertEquals(symbol, true, AboutStock.isPassing("Infosys output rises", symbol, LEXICON))
        }
    }

    @Test
    fun `its own filing is its own whatever the text`() {
        val own = filing("SBI — Updates", "Infosys signs an agreement", symbol = "SBIN")
        assertEquals(About.OWN, AboutStock.of(own, "SBIN", LEXICON))
        assertEquals(About.ANOTHERS, AboutStock.of(own, "BEL", LEXICON))
    }

    @Test
    fun `company events and results hold only its own, and All holds everything`() {
        val cases = listOf(
            NewsFilter.EVENTS to ("Infosys bags order for radar software" to "BEL bags order for coastal radar"),
            NewsFilter.RESULTS to ("Infosys Q2 results: net profit rises 8%" to "BEL Q2 results: net profit rises 12%"),
        )
        for ((chip, titles) in cases) {
            val events = group(story(titles.first, id = "a"), story(titles.second, id = "b", at = START + 10 * DAY))
            val shown = NewsShown.of(events, chip)
            assertEquals(listOf("b"), shown.dated.map { it.key })
            assertEquals(1, shown.counts.getValue(chip))
            assertEquals(2, NewsShown.of(events, NewsFilter.ALL).dated.size)
        }
    }

    @Test
    fun `one version of its own makes the entry its own`() {
        assertEquals(true, AboutStock.entry(listOf(About.ANOTHERS, About.OWN)))
        assertEquals(false, AboutStock.entry(listOf(About.ANOTHERS, About.UNNAMED)))
        assertEquals(true, AboutStock.entry(listOf(About.UNNAMED)))
    }
}
