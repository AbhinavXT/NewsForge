package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.feed.FeedParser
import com.abhinavxt.newsforge.core.model.Category
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class NewsGroupsTest {

    private fun one(a: String, b: String, symbol: String = "BEL") =
        assertEquals("$a | $b", 1, group(story(a), story(b, START + HOUR), symbol = symbol).size)

    private fun apart(a: String, b: String, symbol: String = "BEL") =
        assertEquals("$a | $b", 2, group(story(a), story(b, START + HOUR), symbol = symbol).size)

    private fun keptApartBy(reasons: Array<Against>, a: String, b: String, symbol: String = "BEL") {
        assertEquals(reasons.toSet(), NewsGroups.against(facts(story(a), symbol), facts(story(b), symbol)))
        assertEquals(2, group(story(a), story(b, START + HOUR), symbol = symbol).size)
    }

    /** Only [reason] stands between the two, so without its check they would join. */
    private fun keptApartBy(reason: Against, a: NewsVersion, b: NewsVersion, symbol: String = "BEL") {
        val x = facts(a, symbol)
        val y = facts(b, symbol)
        assertEquals(setOf(reason), NewsGroups.against(x, y))
        assertNotNull("evidence: ${a.title} | ${b.title}", NewsGroups.evidence(a, x, b, y))
        assertEquals(2, group(a, b, symbol = symbol).size)
    }

    private fun keptApartBy(reason: Against, a: String, b: String, symbol: String = "BEL") =
        keptApartBy(reason, story(a), story(b, START + HOUR), symbol)

    private fun real(): List<NewsVersion> {
        val xml = javaClass.classLoader!!.getResourceAsStream("research/gnews-sbin.xml")!!.readBytes()
        return FeedParser.parse(xml).items.map {
            story(it.title, it.publishedAtMillis, id = it.link, source = it.sourceName.orEmpty(), link = it.link)
        }
    }

    @Test
    fun theRealBondStoriesAreOneEventAndTheRatingAnother() {
        val events = NewsGroups.of(real(), "SBIN", lexicon = LEXICON)
        events.filter { it.versions.size > 1 }.forEach { e -> println("GROUP\n" + e.versions.joinToString("\n") { "  ${it.title}" }) }
        fun of(start: String) = events.single { e -> e.versions.any { it.title.startsWith(start) } }
        val bonds = of("SBI to raise ₹10,000 crore")
        assertEquals(bonds, of("SBI to tap infrastructure bonds"))
        assertEquals(bonds, of("SBI eyes ₹10,000-crore"))
        assertEquals(6, bonds.versions.size)
        val rating = of("ICRA Assigns 'AAA'")
        assertEquals(rating, of("SBI’s ₹10,000 crore infrastructure bonds get AAA"))
        assertTrue(rating != bonds)
        assertTrue(of("State Bank of India rises Thursday") != of("State Bank of India rallies Tuesday"))
    }

    @Test
    fun theThreeBondHeadlinesOfTheDesignAreOneEvent() {
        val events = group(
            story("SBI to tap infrastructure bonds after 2-year hiatus, eyes $1.1 billion"),
            story("SBI eyes ₹10,000-crore infrastructure bond issue after 2-year hiatus", START + HOUR),
            story("SBI to raise ₹10,000 crore via infra bonds after a gap of over two years", START + 2 * HOUR),
            symbol = "SBIN",
        )
        assertEquals(listOf(3), events.map { it.versions.size })
    }

    @Test
    fun aStoryNamingNoCompanyIsThePagesAndABareFilingStandsAlone() {
        one("BEL bags Rs 500 crore order", "Navratna PSU wins ₹500 crore contract")
        val events = group(
            story("BEL bags Rs 500 crore order"),
            story("BEL — Award of Order(s)", START + HOUR, id = "nse", kind = FeedKind.NSE_ANNOUNCEMENT, tags = listOf("BEL")),
        )
        assertEquals(2, events.size)
    }

    @Test
    fun theExamplesOfTheDesign() {
        one(
            "ICRA Assigns 'AAA' Rating to State Bank of India's INR100 Billion Bonds",
            "SBI's ₹10,000 crore infrastructure bonds get AAA rating from ICRA, CARE",
            "SBIN",
        )
        apart("State Bank of India rises Thursday, outperforms competitors", "State Bank of India rallies Tuesday, outperforms competitors", "SBIN")
        one("BEL bags Rs 500 crore order from Indian Navy", "BEL wins ₹502 crore Navy contract")
        apart("BEL bags Rs 500 crore order from Indian Navy", "BEL bags Rs 700 crore order from Indian Navy")
        apart("BEL bags Rs 500 crore order from Indian Navy", "BEL bags Rs 500 crore order from Indian Army")
        apart("BEL bags Rs 500 crore order, order book at Rs 75,000 crore", "BEL secures Rs 300 crore order, order book at Rs 75,000 crore")
        one(
            "RVNL bags Rs 200 crore contract from NHAI",
            "RVNL wins Rs 200 crore contract from National Highways Authority of India",
            "RVNL",
        )
        one("Infosys Q2 net profit rises 11% to Rs 7,300 crore", "Infosys Q2 results: revenue up 5% at Rs 44,000 crore", "INFY")
        apart("Infosys Q2 net profit rises 11% to Rs 7,300 crore", "Infosys Q3 net profit rises 11% to Rs 7,300 crore", "INFY")
        apart("Zee in talks to merge with Sony's India unit", "Zee denies talks to merge with Sony's India unit", "ZEEL")
        apart("Tata Steel to raise Rs 3,000 crore via NCDs", "Tata Steel board approves raising Rs 3,000 crore through NCDs", "TATASTEEL")
    }

    @Test
    fun contradictions() {
        keptApartBy(Against.STANCE, "Zee Entertainment confirms talks to merge with Sony unit", "Zee Entertainment denies talks to merge with Sony unit")
        keptApartBy(Against.STANCE, "BEL bags Rs 500 crore order from Indian Navy", "BEL bags another Rs 500 crore order from Indian Navy")
        keptApartBy(Against.COMPANY, "HAL bags Rs 500 crore order from Indian Navy", "BEL bags Rs 500 crore order from Indian Navy")
        keptApartBy(Against.COMPANY, "SBI Card Q2 net profit rises to Rs 600 crore", "SBI Q2 net profit rises to Rs 600 crore", "SBIN")
        keptApartBy(Against.COMPANY, "HAL and BEL bag Rs 500 crore order from Indian Navy", "BEL bags Rs 500 crore order from Indian Navy")
        keptApartBy(
            Against.ROUND_UP,
            "BEL, HAL, BHEL, RVNL bag orders from Indian Navy today",
            "BEL, HAL, BHEL, RVNL bag orders from Indian Navy",
        )
        keptApartBy(Against.PERIOD, "Infosys Q2 net profit rises to Rs 7,300 crore", "Infosys Q3 net profit rises to Rs 7,300 crore", "INFY")
        keptApartBy(Against.PERIOD, "Infosys Q2FY26 net profit rises", "Infosys Q2FY27 net profit rises", "INFY")
        keptApartBy(Against.DAY, "State Bank of India shares rise sharply Thursday, outperform banking peers", "State Bank of India shares rise sharply Friday, outperform banking peers", "SBIN")
        keptApartBy(
            Against.AMOUNT,
            "BEL bags Rs 500 crore order from Indian Navy for warships",
            "BEL bags Rs 700 crore order from Indian Navy for warships",
        )
        // Another customer is another telling word too.
        val customer = arrayOf(Against.CUSTOMER, Against.TELLING)
        keptApartBy(customer, "BEL bags Rs 500 crore order from Indian Navy", "BEL bags Rs 500 crore order from Indian Army")
        keptApartBy(
            customer,
            "RVNL bags Rs 200 crore contract from South Central Railway",
            "RVNL bags Rs 200 crore contract from East Central Railway",
            "RVNL",
        )
        keptApartBy(Against.NUMBER, "SBI floats 777-day deposit plan with higher rates", "SBI floats 444-day deposit plan with higher rates", "SBIN")
        keptApartBy(Against.PERCENT, "Adani Enterprises to acquire 5% stake in PSP Projects", "Adani Enterprises to acquire 26% stake in PSP Projects", "ADANIENT")
    }

    @Test
    fun noticesPagesAndBrokerCallsAreNeverGrouped() {
        val notice = "BEL board meeting on dividend"
        for (kind in listOf(FeedKind.NSE_BOARD_MEETING, FeedKind.NSE_CORP_ACTION)) {
            keptApartBy(Against.ALONE, story(notice, id = "a", kind = kind), story(notice, START + HOUR, id = "b", kind = kind))
        }
        val page = "News by CNBC TV18 on TradingView"
        keptApartBy(Against.ALONE, story(page, id = "a"), story(page, id = "b"))
        val call = "Citi keeps Buy on SBI with ₹1,300 target"
        keptApartBy(Against.ALONE, story(call, id = "a"), story(call, id = "b"), "SBIN")
    }

    @Test
    fun eachKindOfEvidenceJoinsByItself() {
        fun joinsBy(expected: Evidence, a: NewsVersion, b: NewsVersion, symbol: String = "BEL") {
            assertEquals(expected, NewsGroups.evidence(a, facts(a, symbol), b, facts(b, symbol)))
            assertEquals(1, group(a, b, symbol = symbol).size)
        }
        joinsBy(Evidence.SAME, story("BEL opens new unit", id = "a"), story("BEL opens new unit", id = "b"))
        joinsBy(Evidence.SAME, story("BEL opens new unit", cluster = "c"), story("BEL opens new unit at Pune", cluster = "c"))
        joinsBy(Evidence.WORDS, story("BEL opens radar testing centre in Pune"), story("BEL opens radar testing centre at Pune campus"))
        joinsBy(Evidence.RESULTS, story("Infosys net profit beats estimates"), story("Infosys quarterly results: margin expands"), "INFY")
        joinsBy(Evidence.KIND_AMOUNT, story("BEL bags Rs 500 crore order"), story("Navratna PSU wins ₹500 crore contract"))
        joinsBy(
            Evidence.AMOUNT_WORDS,
            story("BEL radar facility expansion in Pune gets Rs 500 crore nod, capacity doubling planned", category = Category.OTHER),
            story("Rs 500 crore for BEL radar facility at Pune, board sources say in report on order this week", category = Category.OTHER),
        )
    }

    @Test
    fun amountsAloneOrAFewWordsAreNotEnough() {
        apart("BEL to spend Rs 500 crore on land", "Navratna pays Rs 500 crore dividend")
        apart("BEL opens radar unit", "BEL opens radar school")
    }

    @Test
    fun twoFilingsDoNotJoinOnTheirBoilerplate() {
        val text = "Bharat Electronics Limited has informed the Exchange about receipt of orders in the normal course of business"
        val events = group(
            filing("BEL — Award of Order(s)", "$text for radars", id = "a"),
            filing("BEL — Award of Order(s)", "$text for sonars", START + HOUR, id = "b"),
        )
        assertEquals(2, events.size)
    }

    @Test
    fun theWindowRunsFromTheFirstStory() {
        val title = "BEL opens radar testing centre in Pune"
        fun at(hours: Long) = story(title, START + hours * HOUR, id = "$hours")
        assertEquals(1, group(at(0), at(72)).size)
        assertEquals(2, group(at(0), at(73)).size)
        // No chain: the third is near the second but too far from the first.
        assertEquals(listOf(1, 2), group(at(0), at(70), at(100)).map { it.versions.size })
    }

    @Test
    fun resultsGetFourDays() {
        val a = story("Infosys net profit beats estimates")
        fun after(ms: Long) = story("Infosys quarterly results: margin expands", START + ms)
        assertEquals(1, group(a, after(4 * DAY), symbol = "INFY").size)
        assertEquals(2, group(a, after(4 * DAY + HOUR), symbol = "INFY").size)
    }

    @Test
    fun aStoryThatFitsTwoContradictingGroupsStaysAlone() {
        val events = group(
            story("BEL bags Rs 500 crore order from Indian Navy"),
            story("BEL bags Rs 700 crore order from Indian Navy", START + HOUR),
            story("BEL bags order from Indian Navy", START + 2 * HOUR),
        )
        assertEquals(listOf(1, 1, 1), events.map { it.versions.size })
    }

    @Test
    fun theBestEvidenceWins() {
        val events = group(
            story("BEL opens radar testing centre in Pune", cluster = "c"),
            story("BEL bags Rs 500 crore order", START + HOUR),
            story("Navratna wins ₹500 crore contract", START + 2 * HOUR, cluster = "c"),
        )
        // The shared cluster outranks the shared kind and amount.
        assertEquals(2, events.single { it.versions.size == 2 }.versions.count { it.clusterId == "c" })
    }

    @Test
    fun theOrderStoriesArriveInDoesNotMatter() {
        val all = real()
        val expected = NewsGroups.of(all, "SBIN", lexicon = LEXICON)
        repeat(20) { assertEquals(expected, NewsGroups.of(all.shuffled(Random(it)), "SBIN", lexicon = LEXICON)) }
    }

    @Test
    fun anEntryLeadsWithTheStoredReportAndListsFilingsFirst() {
        val web = story("BEL bags Rs 500 crore order from Indian Navy", START + HOUR, id = "web")
        val filed = filing("BEL — Award of Order(s)", "Order worth Rs 500 crore from Indian Navy", START + 2 * HOUR, id = "nse")
        val stored = story("BEL wins ₹500 crore Navy contract", START + 3 * HOUR, id = "stored", cluster = "s", source = "Mint")
        val late = story("BEL wins ₹501 crore contract", START + 5 * HOUR, id = "late", source = "Mint")
        val event = group(web, filed, stored, late).single()
        assertEquals(listOf("nse", "web", "stored", "late"), event.versions.map { it.id })
        assertEquals("stored", event.headline.id)
        assertEquals("stored", event.key)
        assertEquals(Category.ORDER_WIN, event.kind)
        assertEquals(START + HOUR, event.firstAt)
        assertEquals(START + 5 * HOUR, event.latestAt)
        assertEquals(2, event.sites)
        assertEquals(1, event.filings)
        assertEquals("web", group(web, filed).single().headline.id)
        assertEquals("nse", group(filed).single().headline.id)
    }

    @Test
    fun aMinorFollowUpNeitherNamesNorMovesTheEntry() {
        val first = story("BEL bags Rs 500 crore order", id = "a", cluster = "a")
        val second = story("BEL wins ₹500 crore contract", START + HOUR, id = "b")
        val third = story("BEL secures Rs 500 crore order", START + 9 * HOUR, id = "c")
        val minor = setOf("a", "c")
        val event = NewsGroups.of(listOf(first, second, third), "BEL", { it.id in minor }, LEXICON).single()
        assertEquals("b", event.headline.id)
        assertEquals(START + HOUR, event.latestAt)
        assertTrue(!event.minor)
        assertTrue(NewsGroups.of(listOf(first), "BEL", { true }, LEXICON).single().minor)
    }

    @Test
    fun theEventWithTheLatestStoryComesFirst() {
        val events = group(
            story("BEL bags Rs 500 crore order", id = "old"),
            story("BEL opens radar school", START + HOUR, id = "middle"),
            story("BEL wins ₹500 crore contract", START + 2 * HOUR, id = "follow"),
            story("BEL appoints new director", null, id = "undated"),
        )
        assertEquals(listOf("old", "middle", "undated"), events.map { it.key })
    }

    @Test
    fun anUndatedStoryJoinsOnlyOnTheSameWords() {
        val dated = story("BEL bags Rs 500 crore order", id = "a")
        assertEquals(1, group(dated, story("BEL bags Rs 500 crore order", null, id = "b")).size)
        val events = group(dated, story("BEL wins ₹500 crore contract", null, id = "c"))
        assertEquals(2, events.size)
        assertEquals(0L, events.last().latestAt)
    }

    @Test
    fun aStoredClusterThatContradictsItselfIsSplit() {
        val events = group(
            story("BEL bags Rs 500 crore order from Indian Navy", cluster = "c"),
            story("BEL bags Rs 700 crore order from Indian Navy", START + HOUR, cluster = "c"),
        )
        assertEquals(2, events.size)
    }

    @Test
    fun dropsOnlyTheWebCopyOfAStoredArticle() {
        val stored = story("BEL opens radar unit", id = "s", cluster = "s", source = "Mint", link = "https://www.mint.com/a")
        val sameLink = story("Another title altogether", id = "l", link = "https://mint.com/a?utm_source=x")
        val sameWords = story("BEL opens radar unit", id = "w", source = "mint")
        val otherSite = story("BEL opens radar unit", START + HOUR, id = "o", source = "Business Standard")
        assertEquals(listOf("s", "o"), group(stored, sameLink, sameWords, otherSite).single().versions.map { it.id })
    }

    @Test
    fun nothingGroupsToNothing() {
        assertTrue(group().isEmpty())
    }

    @Test
    fun fiveHundredVersionsAreQuick() {
        val base = real()
        val many = List(500) { i -> base[i % base.size].let { it.copy(id = "$i", link = "https://example.com/$i", at = START + i * 60_000L) } }
        repeat(5) { NewsGroups.of(many, "SBIN", lexicon = LEXICON) }
        val from = System.nanoTime()
        val events = NewsGroups.of(many, "SBIN", lexicon = LEXICON)
        println("500 versions into ${events.size} events in ${(System.nanoTime() - from) / 1_000_000} ms")
    }
}
