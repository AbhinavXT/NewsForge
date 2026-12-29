package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import org.junit.Assert.assertEquals
import org.junit.Test

/** Headlines alike enough to tempt a merge, each beside a counterpart that should merge. */
class NewsGroupsHardTest {

    private fun count(a: String, b: String, symbol: String) = group(story(a), story(b, START + HOUR), symbol = symbol).size

    private fun one(a: String, b: String, symbol: String = "BEL") = assertEquals("$a | $b", 1, count(a, b, symbol))

    private fun apart(a: String, b: String, symbol: String = "BEL") = assertEquals("$a | $b", 2, count(a, b, symbol))

    @Test
    fun oneWordSwappedIsAnotherEvent() {
        apart("BEL bags radar order from Indian Navy", "BEL bags sonar order from Indian Navy")
        one("BEL bags radar order from Indian Navy", "BEL wins radar contract from Indian Navy")
        apart("BEL wins Rs 500 crore Navy contract", "BEL wins Rs 500 crore Army contract")
        one("BEL wins Rs 500 crore Navy contract", "BEL secures Rs 500 crore order from Navy")
        apart("RBI imposes Rs 2 crore penalty on SBI", "SEBI imposes Rs 2 crore penalty on SBI", "SBIN")
        one("RBI imposes Rs 2 crore penalty on SBI", "SBI gets Rs 2 crore penalty from RBI", "SBIN")
        apart("L&T wins order for Nagpur metro project", "L&T wins order for Chennai metro project", "LT")
        one("L&T wins order for Nagpur metro project", "L&T bags Nagpur metro project order", "LT")
        apart("BEL appoints Rajesh Sharma as director", "BEL appoints Sunil Verma as director")
        one("BEL appoints Rajesh Sharma as director", "Rajesh Sharma appointed BEL director")
    }

    @Test
    fun aVagueStoryDoesNotBridgeTwoEvents() {
        val events = group(
            story("BEL bags large order from Indian Navy for warships"),
            story("BEL bags large radar order from Indian Navy for warships", START + HOUR),
            story("BEL bags large sonar order from Indian Navy for warships", START + 2 * HOUR),
        )
        assertEquals(2, events.size)
    }

    @Test
    fun onlyStatedResultsJoin() {
        val actual = "Infosys Q2 net profit rises 6% to Rs 7,300 crore"
        apart("Infosys Q2 results tomorrow", actual, "INFY")
        apart("Infosys Q2 net profit seen up 6%", actual, "INFY")
        one(actual, "Infosys Q2 profit up 6% at Rs 7,300 crore", "INFY")
        apart("Tata Motors JLR Q2 profit rises", "Tata Motors Q2 profit rises", "TATAMOTORS")
        one("Tata Motors Q2 net profit rises", "Tata Motors Q2 results: revenue up", "TATAMOTORS")
        one("Infosys Q2 standalone net profit Rs 7,300 crore, up 6%", "Infosys Q2 consolidated net profit Rs 7,300 crore, up 6%", "INFY")
        apart("Infosys Q2 standalone net profit Rs 6,100 crore", "Infosys Q2 consolidated net profit Rs 7,300 crore", "INFY")
    }

    @Test
    fun oppositeMovesStayApart() {
        apart("SBI shares up 3%", "SBI shares down 3%", "SBIN")
        one("SBI shares up 3%", "SBI shares up 3% today", "SBIN")
        apart("SBI shares rise 3% in trade", "SBI shares rise 7% in trade", "SBIN")
        apart("SBI raises FD rates", "SBI cuts FD rates", "SBIN")
    }

    @Test
    fun onlyACopyOfAStoredStoryIsDropped() {
        fun sizes(web: NewsVersion, title: String) = group(
            story(title, id = "s", cluster = "s", source = "Mint"),
            web,
        ).sumOf { it.versions.size }
        val title = "BEL shares up 3%"
        assertEquals(1, sizes(story(title, START + HOUR, id = "w", source = "Mint"), title))
        assertEquals(2, sizes(story(title, START + 30 * DAY, id = "w", source = "Mint"), title))
        assertEquals(2, sizes(story("BEL shares down 3%", START + HOUR, id = "w", source = "Mint"), title))
        val hindi = "बीईएल को नौसेना से बड़ा ऑर्डर मिला"
        assertEquals(1, sizes(story(hindi, START + HOUR, id = "w", source = "Mint"), hindi))
        assertEquals(2, sizes(story("बीईएल के शेयर में भारी गिरावट", START + HOUR, id = "w", source = "Mint"), hindi))
        apart(hindi, "बीईएल के शेयर में भारी गिरावट")
        one(hindi, hindi.replace("मिला", "मिला।"))
    }

    @Test
    fun moreDenialsAreStances() {
        for (denial in listOf("Zee calls off merger with Sony", "Zee rules out merger with Sony", "No truth in Zee merger with Sony")) {
            apart("Zee merger with Sony", denial, "ZEEL")
        }
        one("Zee calls off merger with Sony", "Zee merger with Sony called off", "ZEEL")
    }

    @Test
    fun aRuleCitedByAFilingBlocksNothing() {
        val filed = filing(
            "BEL — Award of Order(s)",
            "Under Regulation 30 of SEBI (Listing Obligations) Regulations, 2015: order worth Rs 500 crore for radars",
        )
        assertEquals(Category.REGULATORY, filed.category)
        assertEquals(1, group(filed, story("BEL bags Rs 500 crore radar order for 24 months", START + HOUR)).size)
        assertEquals(2, group(filed, story("BEL bags Rs 500 crore sonar order", START + HOUR)).size)
    }

    @Test
    fun onlyThePagesThemselvesStandAlone() {
        for (news in listOf("SBI exam of bad loans ends", "RBI charts new course for SBI", "SBI financials stocks rally")) {
            assertEquals(news, false, EventFacts.isReferencePage(news))
        }
        for (page in listOf("SBI Clerk Exam 2026", "SBIN stock price chart", "SBI Financials: Balance Sheet")) {
            assertEquals(page, true, EventFacts.isReferencePage(page))
        }
    }

    @Test
    fun aVeryLongTitleIsReadOnlyAtItsStart() {
        val long = "BEL order book " + "at 5 ".repeat(20_000)
        assertEquals(1, group(story(long, id = "a", category = Category.OTHER, kind = FeedKind.RSS)).size)
    }
}
