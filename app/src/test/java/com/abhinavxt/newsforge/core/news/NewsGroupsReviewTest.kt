package com.abhinavxt.newsforge.core.news

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pairs that differ in one fact alone, each kind beside one event told in two ways. All names and figures are made up. */
class NewsGroupsReviewTest {

    private fun pairs(expected: Int, symbol: String, vararg titles: Pair<String, String>, later: Long = HOUR) {
        val wrong = titles.filter { (a, b) ->
            // Whichever comes first.
            listOf(a to b, b to a).any { (x, y) -> group(story(x, NOON, id = "a"), story(y, NOON + later, id = "b"), symbol = symbol).size != expected }
        }
        assertEquals("", wrong.joinToString("\n") { "${it.first} | ${it.second}" })
    }

    private fun apart(symbol: String, vararg titles: Pair<String, String>, later: Long = HOUR) = pairs(2, symbol, *titles, later = later)

    private fun one(symbol: String, vararg titles: Pair<String, String>, later: Long = HOUR) = pairs(1, symbol, *titles, later = later)

    private fun kept(stored: String, web: String, webLink: String = "https://a.in/2") = group(
        story(stored, NOON, id = "s", cluster = "s", source = "Mint", link = "https://a.in/1"),
        story(web, NOON + HOUR, id = "w", source = "Mint", link = webLink),
    ).sumOf { it.versions.size }

    @Test
    fun aStoryIsDroppedOnlyForTheSameLinkOrTitle() {
        for ((stored, web) in listOf(
            "BEL shares rise 3%" to "BEL shares rise 2%",
            "BEL bags Rs 1.5 crore order" to "BEL bags Rs 15 crore order",
            "BEL to cut jobs" to "BEL not to cut jobs",
            "BEL sues HAL" to "HAL sues BEL",
            "BEL to buy HAL unit" to "BEL to buy HAL unit?",
            "BEL up 3%" to "BEL up 3",
            "BEL chief on life at the Mint" to "BEL chief on life at the",
        )) {
            assertEquals("$stored | $web", 2, kept(stored, web))
        }
        for (web in listOf("BEL to cut  jobs.", "bel to cut jobs", "“BEL to cut jobs”", "BEL to cut jobs - Mint", "BEL to cut jobs | mint")) {
            assertEquals(web, 1, kept("BEL to cut jobs", web))
        }
        assertEquals(1, kept("BEL to cut jobs", "Job cuts at BEL", webLink = "https://www.a.in/1?utm_source=x"))
        for (link in listOf("", "https://a.in", "https://www.a.in/", "https://a.in/?utm_source=x")) {
            val events = group(
                story("BEL to cut jobs", NOON, id = "s", cluster = "s", link = link),
                story("BEL opens Pune plant", NOON + HOUR, id = "w", link = link),
            )
            assertEquals(link, 2, events.sumOf { it.versions.size })
        }
    }

    @Test
    fun aDenialIsNotTheThingDenied() {
        apart("BEL", "BEL to cut jobs at Pune plant" to "BEL not to cut jobs at Pune plant", "BEL will raise radar prices" to "BEL won't raise radar prices")
        one("BEL", "BEL not to cut jobs at Pune plant" to "BEL says it will not cut jobs at Pune plant")
    }

    @Test
    fun oppositeSidesOfADealStayApart() {
        apart(
            "ITC",
            "ITC buys 26% stake in Sresta" to "ITC sells 26% stake in Sresta",
            "ITC bought 26% in Sresta" to "ITC sold 26% in Sresta",
            "ITC acquiring 26% stake in Sresta" to "ITC divesting 26% stake in Sresta",
            "ITC raises stake in Sresta to 26%" to "ITC cuts stake in Sresta to 26%",
            "ITC buys organic food maker Sresta Natural" to "ITC sells organic food maker Sresta Natural",
        )
        one(
            "ITC",
            "ITC buys 26% stake in Sresta" to "ITC acquires 26% stake in Sresta",
            "ITC sells 26% stake in Sresta" to "ITC offloads 26% stake in Sresta",
        )
    }

    @Test
    fun stagesOfADealStayApartInAnyVerbForm() {
        apart(
            "ITC",
            "ITC considering raising stake in Sresta" to "ITC agrees to raise stake in Sresta",
            "ITC mulls raising stake in Sresta to 26%" to "ITC raises stake in Sresta to 26%",
            "ITC considering buying Sresta" to "ITC buys Sresta",
            "ITC in talks for selling 26% stake in Sresta" to "ITC completes selling 26% stake in Sresta",
        )
        one(
            "ITC",
            "ITC considering raising stake in Sresta" to "ITC mulls hiking stake in Sresta",
            "ITC agrees to raise stake in Sresta" to "ITC to raise stake in Sresta",
        )
    }

    @Test
    fun anotherNamedPartyIsAnotherDeal() {
        apart(
            "BEL",
            "KKR buys 1% stake in BEL" to "ADIA buys 1% stake in BEL",
            "US fund KKR buys 1% stake in BEL" to "US fund Carlyle buys 1% stake in BEL",
            "BEL sells 1% stake in Astra to KKR" to "BEL sells 1% stake in Astra to Carlyle",
            "1% stake in BEL bought by KKR" to "ADIA picks up 1% stake in BEL",
            "Qatar Investment Authority buys 1% stake in BEL" to "Abu Dhabi Investment Authority buys 1% stake in BEL",
            "KKR invests Rs 5,000 crore in BEL, picks 1% stake" to "ADIA invests Rs 5,000 crore in BEL, picks 1% stake",
            "KKR to invest Rs 5,000 crore in BEL" to "ADIA to invest Rs 5,000 crore in BEL",
            "Promoters sell 1% stake in BEL" to "KKR sells 1% stake in BEL",
            "KKR Buys 1% Stake In BEL For Rs 500 Crore" to "ADIA Buys 1% Stake In BEL For Rs 500 Crore",
            "BEL wins Rs 500 crore Navy contract for 20 radars" to "BEL wins Rs 500 crore Army contract for 20 radars",
            "BEL wins Rs 500 crore NTPC contract for 20 boilers" to "BEL wins Rs 500 crore contract for 20 boilers from NHPC",
            "Navy picks BEL for 20 radars in Rs 500 crore order" to "Army picks BEL for 20 radars in Rs 500 crore order",
        )
        one(
            "BEL",
            "KKR buys 1% stake in BEL" to "US fund KKR picks up 1% stake in BEL",
            "1% stake in BEL bought by KKR" to "KKR buys 1% stake in BEL",
            "KKR invests Rs 5,000 crore in BEL, picks 1% stake" to "KKR to invest Rs 5,000 crore in BEL for 1% stake",
            "Abu Dhabi Investment Authority buys 1% stake in BEL" to "ADIA picks up 1% stake in BEL",
            "BEL wins Rs 500 crore Navy contract for 20 radars" to "Indian Navy picks BEL for 20 radars in Rs 500 crore order",
        )
    }

    @Test
    fun anotherHappeningOrStageIsAnotherEvent() {
        apart(
            "BEL",
            "BEL gets Rs 500 crore order for Pune radar plant" to "BEL gets Rs 500 crore loan for Pune radar plant",
            "BEL gets Rs 500 crore Navy order" to "BEL gets Rs 500 crore loan to execute Navy order",
            "BEL bags order for 20 coastal radars from Navy" to "BEL delivers 20 coastal radars ordered by Navy",
            "BEL bags Navy order for 20 coastal radars" to "BEL hands over 20 coastal radars to Navy",
            "BEL wins Navy order for coastal radars" to "BEL ships coastal radars under Navy order",
            "BEL gets Rs 500 crore loan from Canara for Pune plant" to "BEL repays Rs 500 crore loan from Canara for Pune plant",
        )
        one(
            "BEL",
            "BEL gets Rs 500 crore loan for Pune radar plant" to "BEL secures Rs 500 crore loan for Pune radar plant",
            "BEL delivers 20 coastal radars to Navy" to "BEL delivers 20 coastal radars to Indian Navy",
        )
    }

    @Test
    fun twoIncidentsStayApart() {
        apart(
            "TATASTEEL",
            "Fire at Tata Steel coke oven unit in Jamshedpur" to "Fire at Tata Steel hospital in Jamshedpur",
            "Fire at Tata Steel plant in Jamshedpur kills two" to "Fire at Tata Steel plant in Jamshedpur kills five",
            "Fire at Tata Steel plant in Jamshedpur, three workers killed" to "Five labourers killed in fire at Tata Steel plant in Jamshedpur",
            "Fire at Tata Steel plant in Jamshedpur, no casualties" to "Fire at Tata Steel plant in Jamshedpur kills two",
            "Fire at Tata Steel plant in Jamshedpur" to "Another fire at Tata Steel plant in Jamshedpur",
            "Fire at Tata Steel plant in Jamshedpur" to "Fresh fire at Tata Steel plant in Jamshedpur",
            "Fire at Tata Steel plant in Jamshedpur" to "Second fire at Tata Steel plant in Jamshedpur",
            "Second fire at Tata Steel plant in Jamshedpur" to "Third fire at Tata Steel plant in Jamshedpur",
            "Fire at Tata Steel office in Andheri, Mumbai" to "Fire at Tata Steel office in Bandra, Mumbai",
            "Tata Steel UK hit by cyber attack" to "Tata Steel Netherlands hit by cyber attack",
            "Cyber attack hits Tata Steel" to "Cyber attack hits Tata Steel again",
            "Tata Steel hit by cyber attack" to "Tata Steel hit by new cyber attack",
            "Cyber attack on Tata Steel's logistics arm" to "Cyber attack on Tata Steel's mining arm",
            "Cyber attack on Tata Steel's website" to "Cyber attack on Tata Steel's payroll app",
            "Cyber attack hits Tata Steel's treasury system" to "Cyber attack hits Tata Steel's payroll system",
        )
        one(
            "TATASTEEL",
            "Fire at Tata Steel plant in Jamshedpur kills two" to "Two workers dead in blaze at Tata Steel factory in Jamshedpur",
            "Fire at Tata Steel plant in Jamshedpur" to "Jamshedpur: blaze at Tata Steel unit doused",
            "Tata Steel hit by cyber attack" to "Tata Steel reports cybersecurity incident, operations normal",
            "Cyber attack on Tata Steel's logistics arm" to "Tata Steel's logistics arm reports data breach",
        )
    }

    @Test
    fun interimAndPermanentFirstAndFinalStayApart() {
        apart(
            "TITAN",
            "Titan appoints Ajoy Chawla as interim CEO" to "Titan appoints Ajoy Chawla as CEO",
            "Ajoy Chawla named acting CEO of Titan" to "Ajoy Chawla named permanent CEO of Titan",
            "Ajoy Chawla gets additional charge as Titan CFO" to "Ajoy Chawla appointed Titan CFO",
            "Titan receives first tranche of Rs 500 crore from Carlyle" to "Titan receives final tranche of Rs 500 crore from Carlyle",
            "Titan raises Rs 500 crore in first tranche of bonds" to "Titan raises Rs 500 crore in last tranche of bonds",
            "Titan opens phase 1 of Hosur watch plant" to "Titan opens phase 2 of Hosur watch plant",
        )
        one(
            "TITAN",
            "Titan appoints Ajoy Chawla as interim CEO" to "Ajoy Chawla named Titan's acting CEO",
            "Titan receives first tranche of Rs 500 crore from Carlyle" to "Titan gets Rs 500 crore first tranche from Carlyle",
        )
    }

    @Test
    fun aPriceMoveIsOfOneDayAndOneDirection() {
        apart(
            "ITC",
            "ITC shares slump after cigarette tax hike" to "ITC shares recover after cigarette tax hike",
            "ITC shares sink after cigarette tax proposal" to "ITC shares rebound after cigarette tax proposal",
            "ITC falls 2% on cigarette tax worries" to "ITC gains 2% on cigarette tax worries",
            "ITC shares in red after cigarette tax hike" to "ITC shares in green after cigarette tax hike",
        )
        val nextDay = arrayOf(
            "ITC shares fall 2% after cigarette tax hike" to "ITC shares fall 3% after cigarette tax hike",
            "ITC falls 2% on cigarette tax worries" to "ITC falls 2% on cigarette tax worries",
            "ITC stock jumps 4% as Q3 profit beats" to "ITC stock jumps 3% as Q3 profit beats",
        )
        apart("ITC", *nextDay, later = 3 * DAY)
        one("ITC", *nextDay)
        one("ITC", "ITC shares up nearly 5% in early trade" to "ITC shares up 4.8% in early trade")
        apart("ITC", "ITC shares up nearly 5% in early trade" to "ITC shares up 2% in early trade")
    }

    /** Before the open, a move is still that of the day before. */
    @Test
    fun theTradingDayEndsAtTheNextOpen() {
        val a = story("ITC shares fall 2% after cigarette tax hike", NOON)
        fun next(hours: Long) = group(a, story("ITC shares fall 3% after cigarette tax hike", NOON + hours * HOUR), symbol = "ITC").size
        assertEquals(1, next(20))
        assertEquals(2, next(22))
    }

    @Test
    fun aPriceStoryAfterResultsIsNotTheResults() {
        apart(
            "INFY",
            "Infosys stock jumps 4% as Q3 profit beats" to "Infosys Q3 net profit rises 8% to Rs 7,100 crore",
            "Infosys shares slide after Q3 results" to "Infosys Q3 results: net profit up 8%",
            "Infosys Q3 results: stock jumps 4%" to "Infosys Q3 results: net profit up 8%",
            "Infosys shares jump 4% as Q3 profit beats" to "Infosys shares fall 4% as Q3 profit misses",
        )
        one(
            "INFY",
            "Infosys stock jumps 4% as Q3 profit beats" to "Infosys shares surge nearly 4% after Q3 results",
            "Infosys Q3 net profit rises 8%, shares jump 4%" to "Infosys Q3 results: net profit up 8%",
        )
    }

    private companion object {
        /** Tuesday, 15 December 2026, 12:00 in India: a trading day, as are the three after it. */
        const val NOON = 1_797_316_200_000L
    }
}
