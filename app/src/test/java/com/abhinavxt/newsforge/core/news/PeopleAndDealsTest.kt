package com.abhinavxt.newsforge.core.news

import org.junit.Assert.assertEquals
import org.junit.Test

/** Events told without a figure: who takes or leaves a post, and deals with a named party. Page, a headline, another an hour later. */
class PeopleAndDealsTest {

    private fun count(symbol: String, a: String, b: String) = group(story(a), story(b, START + HOUR), symbol = symbol).size

    private val same = listOf(
        Triple("WIPRO", "Wipro names Aparna Iyer as chief financial officer", "Aparna Iyer to take charge as Wipro CFO"),
        Triple("INFY", "Infosys CFO Nilanjan Roy resigns", "Nilanjan Roy steps down as Infosys finance chief"),
        Triple("HDFCBANK", "HDFC Bank reappoints Sashidhar Jagdishan as MD and CEO for three years", "Sashidhar Jagdishan gets another three-year term as HDFC Bank CEO"),
        Triple("TATASTEEL", "Tata Steel appoints Meera Kulkarni as independent director", "Meera Kulkarni joins Tata Steel board as independent director"),
        Triple("SUNPHARMA", "Sun Pharma CEO quits after 12 years", "Sun Pharma chief executive officer Kirti Ganorkar resigns"),
        Triple("RELIANCE", "Reliance in talks to buy stake in Karkinos Healthcare", "Reliance mulls stake purchase in Karkinos Healthcare"),
        Triple("TATAMOTORS", "Tata Motors signs joint venture agreement with Stellantis for EV parts", "Stellantis, Tata Motors ink pact to form JV for EV components"),
        Triple("LT", "L&T partners with Safran for defence electronics", "Safran and Larsen & Toubro sign partnership on defence electronics"),
        Triple("HAL", "HAL shares rise 4% after Tejas engine deal with GE", "HAL stock gains on GE engine deal for Tejas"),
        Triple("COALINDIA", "Coal India declares interim dividend of Rs 5.50, record date January 16", "Coal India dividend: Rs 5.50 per share, record date fixed as Jan 16"),
        Triple("BHEL", "BHEL completes acquisition of Voltech Power", "BHEL concludes takeover of Voltech Power"),
        Triple("MARUTI", "Maruti Suzuki MD Hisashi Takeuchi to retire in March", "Hisashi Takeuchi to retire as Maruti Suzuki managing director"),
        Triple("TITAN", "Titan appoints Ajoy Chawla as managing director", "Ajoy Chawla named Titan MD"),
        Triple("TITAN", "Titan MD CK Venkataraman to retire in December", "CK Venkataraman retires as managing director of Titan"),
        Triple("LUPIN", "Lupin CFO Ramesh Swaminathan steps down", "Ramesh Swaminathan quits Lupin; search on for new finance chief"),
        Triple("AXISBANK", "RBI approves reappointment of Amitabh Chaudhry as Axis Bank MD & CEO", "Axis Bank gets RBI nod to reappoint Chaudhry as CEO"),
        Triple("LUPIN", "Lupin's chief financial officer resigns", "Lupin CFO Swaminathan resigns, shares slip 2%"),
        Triple("ITC", "ITC to acquire Sresta Natural Bioproducts", "ITC buys Sresta Natural, maker of organic foods"),
        Triple("ITC", "ITC in talks to acquire Sresta", "ITC mulls takeover of organic food maker Sresta"),
        Triple("BEL", "BEL signs MoU with Thales for night vision devices", "Thales, BEL ink pact on night vision"),
        Triple("TATAPOWER", "Tata Power, Gensol form joint venture for solar cells", "Tata Power to set up JV with Gensol to make solar cells"),
        Triple("BEL", "BEL wins tender for Akash missile project", "BEL bags Akash project tender"),
        Triple("ITC", "ITC shares gain 3% after hotel demerger record date set", "ITC stock up 3% on hotel demerger record date"),
        Triple("ITC", "ITC declares interim dividend of Rs 6.50 per share", "ITC interim dividend: Rs 6.50 a share to be paid to eligible holders, check record date"),
    )

    private val different = listOf(
        Triple("WIPRO", "Wipro names Aparna Iyer as chief financial officer", "Wipro names Sanjeev Jain as chief operating officer"),
        Triple("WIPRO", "Wipro CFO Jatin Dalal resigns", "Wipro appoints Aparna Iyer as CFO"),
        Triple("INFY", "Infosys appoints Rajesh Sharma as independent director", "Infosys appoints Sunil Verma as independent director"),
        Triple("INFY", "Infosys CFO resigns", "Infosys CTO resigns"),
        Triple("SBIN", "SBI appoints Ashwini Tewari as managing director", "SBI Card appoints Ashwini Tewari as managing director"),
        Triple("HDFCBANK", "RBI approves reappointment of Sashidhar Jagdishan as HDFC Bank CEO", "HDFC Bank board proposes reappointment of Sashidhar Jagdishan as CEO"),
        Triple("TATASTEEL", "Tata Steel independent director Meera Kulkarni resigns", "Tata Steel independent director Rohan Mehta resigns"),
        Triple("SUNPHARMA", "Sun Pharma CEO Kirti Ganorkar resigns", "Sun Pharma CEO Kirti Ganorkar denies resignation reports"),
        Triple("SUNPHARMA", "Sun Pharma CEO Kirti Ganorkar resigns", "Sun Pharma CEO Kirti Ganorkar sees strong growth in US"),
        Triple("LT", "L&T appoints Sharma as CFO of hydrocarbon arm", "L&T appoints Sharma as head of realty arm"),
        Triple("RELIANCE", "Reliance in talks to buy stake in Karkinos Healthcare", "Reliance completes purchase of stake in Karkinos Healthcare"),
        Triple("RELIANCE", "Reliance to acquire stake in Karkinos Healthcare", "Reliance to acquire stake in Purple Panda Healthcare"),
        Triple("RELIANCE", "Reliance signs pact with Karkinos to buy stake", "CCI approves Reliance stake purchase in Karkinos"),
        Triple("TATAMOTORS", "Tata Motors, Stellantis sign joint venture for EV parts", "Tata Motors, Stellantis call off joint venture for EV parts"),
        Triple("TATAMOTORS", "Tata Motors to form joint venture with Stellantis", "Tata Motors to sell stake in joint venture with Stellantis"),
        Triple("LT", "L&T partners with Safran for defence electronics", "L&T partners with Thales for defence electronics"),
        Triple("LT", "L&T partners with Safran for defence electronics", "L&T acquires stake in Safran unit"),
        Triple("ADANIENT", "Adani Enterprises to buy 26% stake in Cococart", "Adani Enterprises to buy 51% stake in Cococart"),
        Triple("ZEEL", "Zee board approves merger with Sony", "Zee shareholders approve merger with Sony"),
        Triple("ZEEL", "Zee, Sony sign merger agreement", "Zee, Sony mull extending merger deadline"),
        Triple("BHEL", "BHEL wins tender for Talcher project", "BHEL wins tender for Koradi project"),
        Triple("BHEL", "BHEL bids for Talcher project tender", "BHEL bags Talcher project tender"),
        Triple("HAL", "HAL shares rise 4% after Tejas engine deal with GE", "HAL shares rise 4% after Dhruv helicopter order"),
        Triple("HAL", "HAL shares rise 4% after Tejas engine deal with GE", "HAL shares fall 3% after Tejas engine deal with GE"),
        Triple("COALINDIA", "Coal India declares interim dividend of Rs 5.50", "Coal India declares final dividend of Rs 5.50"),
        Triple("COALINDIA", "Coal India declares interim dividend of Rs 5.50", "Coal India dividend of Rs 5.50 credited to shareholders"),
        Triple("COALINDIA", "Coal India sets record date of January 16 for dividend", "Coal India sets record date of January 16 for bonus issue"),
        Triple("BEL", "BEL chairman Manoj Jain retires", "BEL and HAL chairmen retire this month: who takes over"),
        Triple("LUPIN", "Lupin CFO Ramesh Swaminathan steps down", "Lupin names Rahul Bose CFO"),
        Triple("TITAN", "Titan appoints Ajoy Chawla as managing director", "Titan appoints Vandana Rao as independent director"),
        Triple("TITAN", "Titan independent director Vandana Rao resigns", "Titan director resigns citing personal reasons"),
        Triple("LUPIN", "Lupin likely to appoint Rahul Bose as CFO", "Lupin appoints Rahul Bose as CFO"),
        Triple("LUPIN", "Lupin appoints Rahul Bose as CFO", "Lupin appoints Rahul Bose as president"),
        Triple("ITC", "ITC in talks to acquire Sresta", "ITC signs agreement to acquire Sresta"),
        Triple("ITC", "ITC to acquire Sresta", "ITC to acquire Yogabar"),
        Triple("ITC", "ITC to acquire Sresta", "CCI clears ITC's acquisition of Sresta"),
        Triple("ITC", "ITC completes acquisition of Sresta", "ITC to acquire Sresta"),
        Triple("BEL", "BEL signs MoU with Thales for night vision devices", "BEL signs MoU with Thales for airport radars"),
        Triple("BEL", "BEL ties up with Thales", "BEL ties up with Elbit"),
        Triple("TATAPOWER", "Tata Power to buy Gensol stake", "Tata Power partners with Gensol"),
        Triple("BEL", "BEL wins tender for Akash missile project", "BEL wins tender for Kusha missile project"),
        Triple("ITC", "ITC shares gain 3% after hotel demerger record date set", "ITC shares gain 3% after cigarette tax cut"),
        Triple("ITC", "ITC declares interim dividend of Rs 6.50", "ITC shares turn ex-dividend for Rs 6.50 payout"),
        Triple("ITC", "ITC declares interim dividend of Rs 6.50 per share", "ITC special dividend of Rs 6.50 per share announced"),
        Triple("BEL", "BEL bags Rs 500 crore order", "BEL bags fresh Rs 500 crore order"),
    )

    @Test
    fun oneChangeOrDealJoinsInAnyWords() = same.forEach { (symbol, a, b) -> assertEquals("$a | $b", 1, count(symbol, a, b)) }

    @Test
    fun anotherPersonPostPartyOrStageStaysApart() =
        different.forEach { (symbol, a, b) -> assertEquals("$a | $b", 2, count(symbol, a, b)) }

    @Test
    fun aHeadlineTellingOfBothDoesNotBridgeAnExitAndItsSuccessor() {
        val both = "Wipro CFO Jatin Dalal resigns; Aparna Iyer named CFO"
        val exit = "Jatin Dalal steps down as Wipro finance chief"
        val successor = "Wipro appoints Aparna Iyer as CFO"
        for (order in listOf(listOf(both, exit, successor), listOf(exit, both, successor), listOf(exit, successor, both), listOf(successor, both, exit))) {
            val events = group(*order.mapIndexed { i, t -> story(t, START + i * HOUR) }.toTypedArray(), symbol = "WIPRO")
            assertEquals("$order", 0, events.count { e -> e.versions.map { it.title }.containsAll(listOf(exit, successor)) })
        }
    }

    @Test
    fun aDealWhoseStageIsNotSaidDoesNotJoinByItself() {
        assertEquals(null, PeopleAndDeals.deal("ITC and Sresta: what a merger means", emptyList(), "ITC")?.stage)
        assertEquals(2, count("ITC", "ITC to merge with Sresta", "ITC and Sresta: what a merger means"))
    }
}
