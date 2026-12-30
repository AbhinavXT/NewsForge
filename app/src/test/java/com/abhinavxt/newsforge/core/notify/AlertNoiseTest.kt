package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.news.MinorStories
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertNoiseTest {

    private val lexicon = SeedSymbols.LEXICON

    private fun version(title: String, kind: FeedKind = FeedKind.RSS, tier: SourceTier = SourceTier.WIRE, tags: List<String> = listOf("INFY")) =
        NewsVersion("1", "1", title, null, "Wire", "https://x.test/1", NOON, Category.RESULTS, tier, kind, lexicon.match(title), tags, false, false)

    private fun noise(title: String) = AlertNoise.of(version(title), lexicon) == setOf("INFY")

    @Test
    fun `price and quote pages are noise`() {
        for (title in listOf(
            "Infosys (NSEI:INFY) - Stock Analysis",
            "Infosys (INFY.NS) Stock Price & Latest News",
            "Infosys Share Price",
            "INFOSYS LIMITED Share Price",
            "Infosys Share Price Analysis 2027: Q2, Levels, Risks",
            "INFOSYS Stock/Share price , NSE/BSE Forecast News and Live Quotes",
            "Infosys vs Wipro Share: IT Stocks Compared",
            "Infosys News Archives",
            "INFOSYS Share Price - Live NSE: INFY Stock Price & Chart",
            "Infosys Ltd Share Price Today,, INFY Share Price NSE, BSE",
        )) {
            assertTrue(title, noise(title))
        }
    }

    @Test
    fun `news about a share price is not a page`() {
        for (title in listOf(
            "Infosys (NSE:INFY) share price falls 12% after CEO quits",
            "Strong results lift Infosys share price",
            "Infosys wins $2 billion contract; share price jumps",
            "Infosys Q3 net profit rises 11%",
        )) {
            assertTrue(title, !noise(title))
        }
    }

    @Test
    fun `routine notices are noise`() {
        for (title in listOf(
            "Infosys dispatches 13th AGM notice and annual report for FY26",
            "Infosys closes trading window from June 30",
            "Infosys publishes newspaper ads for special window",
            "Infosys appoints A. Rao as Company Secretary",
            "Infosys re-appoints A. Rao as Independent Director for second term",
            "Infosys promoter confirms no encumbrance on shares in FY26",
            "Infosys appoints Bigshare as registrar and share transfer agent",
            "Infosys IPO allotment status: how to check online",
        )) {
            assertTrue(title, noise(title))
        }
    }

    @Test
    fun `a notice gives way to what is not routine`() {
        for (title in listOf(
            "Infosys confirms receipt of SEBI notice over company secretary's appointment",
            "High Court halts Infosys EGM",
            "Infosys independent director resigns over governance",
            "Infosys sets July 30 EGM to approve merger",
            "Infosys defaults on interest payment",
            "Infosys bags Rs 40 crore order from Registrar General",
            "Infosys to consider bonus issue at AGM",
        )) {
            assertTrue(title, !noise(title))
        }
    }

    @Test
    fun `filings, official sources and incidents are never noise`() {
        val title = "Infosys closes trading window from June 30"
        for (kind in FeedKind.entries.filter { it.isNse }) assertEquals(emptySet<String>(), AlertNoise.of(version(title, kind), lexicon))
        assertEquals(emptySet<String>(), AlertNoise.of(version(title, tier = SourceTier.OFFICIAL), lexicon))
        assertTrue(!noise("Infosys hit by ransomware days before AGM"))
        assertTrue(!noise("Infosys, Wipro, TCS and Cipla hit by data breach"))
    }

    @Test
    fun `what the News tab folds away is noise for the stocks it is folded for`() {
        val title = "Stocks to watch: Infosys, Wipro, TCS, Cipla"
        val tags = listOf("INFY", "WIPRO")
        assertEquals(tags.toSet(), AlertNoise.of(version(title, tags = tags), lexicon))
    }

    private fun candidate(noiseFor: Set<String>, symbols: List<String> = listOf("ACME"), id: String = "1", title: String = "Acme annual report") =
        AlertCandidate(id, "c$id", title, "https://x.test/$id", "Wire", Category.REGULATORY, SourceTier.WIRE, NOON, symbols, noiseFor = noiseFor)

    private fun select(c: AlertCandidate, watchlist: Map<String, WatchTier>, levels: Map<String, CompanyAlertLevel> = emptyMap()) =
        NotificationPolicy.select(listOf(c), watchlist, emptySet(), AlertSettings(), NOON, false, levels = levels)

    private val acme = mapOf("ACME" to WatchTier.HOLDING)

    @Test
    fun `noise does not ring for a followed company, not even as market news`() {
        assertEquals(1, select(candidate(emptySet()), acme).size)
        assertTrue(select(candidate(setOf("ACME")), acme).isEmpty())
        // Nobody follows it: the market-wide bar, as before.
        assertEquals(1, select(candidate(setOf("ACME")), emptyMap()).size)
    }

    @Test
    fun `a company set to all news hears noise`() {
        val alert = select(candidate(setOf("ACME")), acme, mapOf("ACME" to CompanyAlertLevel.ALL)).single()
        assertTrue(alert.everyStory)
        assertEquals("ACME", alert.subject)
    }

    @Test
    fun `noise for one company still rings for another`() {
        val both = mapOf("ACME" to WatchTier.HOLDING, "BETA" to WatchTier.WATCHING)
        val alert = select(candidate(setOf("ACME"), listOf("ACME", "BETA")), both).single()
        assertEquals("BETA", alert.subject)
        assertEquals(WatchTier.WATCHING, alert.tier)
    }

    @Test
    fun `the digest leaves out the same noise`() {
        fun digest(levels: Map<String, CompanyAlertLevel>) = NotificationPolicy.digest(
            listOf(candidate(setOf("ACME"), id = "1"), candidate(emptySet(), id = "2")),
            acme, emptySet(), AlertSettings(), NOON, levels = levels,
        ).map { it.candidate.id }.sorted()
        assertEquals(listOf("2"), digest(emptyMap()))
        assertEquals(listOf("1", "2"), digest(mapOf("ACME" to CompanyAlertLevel.ALL)))
    }

    @Test
    fun `news told at a routine occasion rings`() {
        for (title in listOf(
            "Infosys AGM: Q1 net profit rises 12%, dividend of Rs 20 declared",
            "Infosys to pay special dividend of Rs 46; AGM on June 19",
            "Infosys names new CEO; appoints two independent directors",
            "Infosys independent director held by ED",
            "Infosys annual report: Net profit falls 80% on write-offs",
            "Infosys AGM: Chairman says revenue will double by 2030",
            "Infosys postpones AGM",
            "Infosys shareholders vote down pay plan at AGM",
            "Infosys annual report flags $2 billion tax claim",
            "Infosys company secretary arrested",
            "Infosys raises ₹200 crore after CP redemption",
            "Infosys to skip Q1 results at AGM",
            "Infosys appoints Former SEBI Chief as Independent Director",
            "Infosys appoints CEO A. Rao as Independent Director",
            "Infosys closes trading window ahead of stake sale",
            "Infosys closes Pune unit, says annual report",
            "Infosys promoters pledge shares; earlier confirmed no encumbrance",
            "Infosys IPO allotment status in doubt after SEBI order",
        )) {
            assertTrue(title, !noise(title))
        }
    }

    @Test
    fun `a notice in other words is still routine`() {
        for (title in listOf(
            "Infosys releases FY26 annual report ahead of 97th AGM on August 14, 2026",
            "Infosys schedules 84th AGM for Sep 23 via VC",
            "Infosys to close trading window ahead of Q3 results",
            "Infosys AGM & EGM Schedule - Meeting Date, Time, Agenda, Location, Resolutions Passed",
            "Infosys appoints Manoj C. Patade as Company Secretary and Compliance Officer",
            "Infosys Appoints A. Rao and B. Sen As Independent Directors",
            "Infosys shareholders approve director appointments via postal ballot",
            "Infosys names two independent directors",
            "Infosys shareholders approve Sanjiv Rao as Independent Director",
            "Infosys appoints A. Rao as Independent Director for 3 years",
            "Infosys closes trading window from June 30 till Q1FY26 results",
            "Infosys announces relodgement window for physical share transfers",
            "Cura Global confirms no encumbrances on Infosys shares in FY26",
            "Infosys confirms interest payment on non-convertible debentures",
            "Infosys certifies ₹200 crore CP redemption on due date",
        )) {
            assertTrue(title, noise(title))
        }
    }

    @Test
    fun `a short name is no news beside a notice`() {
        val v = version("Reliance to hold AGM on August 29", tags = listOf("RELIANCE"))
        assertEquals(setOf("RELIANCE"), AlertNoise.of(v, lexicon))
    }

    @Test
    fun `what happens to every company named rings however many they are`() {
        for (title in listOf(
            "RBI imposes penalty on SBI, HDFC Bank, ICICI Bank, Axis Bank",
            "Adani Enterprises, Ports, Power, Green face SEBI probe",
            "Adani Enterprises, Adani Ports, Adani Power, Adani Green face SEBI probe",
            "SEBI fines Infosys, Wipro, TCS, Cipla and others",
            "Tax officers raid Infosys, Wipro, TCS and Cipla",
            "Infosys, Wipro, TCS, Cipla to merge payroll arms",
            "CBI books SBI, HDFC Bank, ICICI Bank and Axis Bank officials among others in Rs 500 crore fraud",
            "Police arrest four staff of Infosys, Wipro, TCS and Cipla, among others",
        )) {
            val v = version(title, tags = lexicon.match(title))
            assertTrue(title, v.tags.isNotEmpty())
            assertEquals(title, emptySet<String>(), AlertNoise.of(v, lexicon))
        }
    }

    @Test
    fun `lists of many stay silent, and the News tab folds as before`() {
        for (title in listOf(
            "Stocks to watch: SBI, HDFC Bank, ICICI Bank, Axis Bank after RBI penalty",
            "Infosys, Wipro, TCS, Cipla among 8 stocks with record dates",
            "Infosys, Wipro, TCS, Cipla to announce Q3 results today",
            "Infosys, Wipro lead Nifty gainers; TCS, Cipla among top losers",
            "Buy, Sell or Hold: Infosys, Wipro, TCS, Cipla",
        )) {
            val v = version(title, tags = lexicon.match(title))
            assertEquals(title, v.tags.toSet(), AlertNoise.of(v, lexicon))
        }
        val fined = version("RBI imposes penalty on SBI, HDFC Bank, ICICI Bank, Axis Bank", tags = listOf("SBIN"))
        assertTrue(MinorStories.isMinor(fined, "SBIN", lexicon))
    }

    private companion object {
        /** Noon in India on a Tuesday: the market open, no quiet hours. */
        const val NOON = 1_798_525_800_000L
    }
}
