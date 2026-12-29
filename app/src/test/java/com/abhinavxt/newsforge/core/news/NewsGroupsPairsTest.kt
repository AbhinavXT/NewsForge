package com.abhinavxt.newsforge.core.news

import org.junit.Assert.assertEquals
import org.junit.Test

/** Made-up pairs whose answers were settled before the rule was run on them: page, one headline, another an hour later. */
class NewsGroupsPairsTest {

    private fun count(symbol: String, a: String, b: String) = group(story(a), story(b, START + HOUR), symbol = symbol).size

    /** One event told in other words, by other sites. */
    private val same = listOf(
        Triple("BEL", "BEL wins Rs 1,240 crore order from Indian Army for 60 radars", "Army picks Bharat Electronics to supply 60 radars in Rs 1,240-crore deal"),
        Triple("RVNL", "RVNL bags Rs 430 crore contract from Western Railway for signalling", "Rail Vikas Nigam secures ₹430 crore signalling work from Western Railway"),
        Triple("SBIN", "RBI fines State Bank of India Rs 1.72 crore for KYC lapses", "SBI slapped with ₹1.72 crore RBI penalty over KYC norms"),
        Triple("TATAMOTORS", "Tata Motors to hike commercial vehicle prices by up to 2% from January", "Commercial vehicles to cost up to 2% more from January, says Tata Motors"),
        Triple("SBIN", "SBI ATM van looted in Bhopal, Rs 45 lakh stolen", "Robbers flee with Rs 45 lakh from SBI cash van in Bhopal"),
        Triple("SBIN", "Fire breaks out at SBI branch in Patna, no casualties", "Patna: SBI branch gutted in fire"),
        Triple("INFY", "Infosys Q3 profit climbs 8% to Rs 7,100 crore", "Infosys Q3 results: Net profit up 8%, revenue guidance raised"),
        Triple("COALINDIA", "Coal India board approves Rs 5.50 interim dividend", "Coal India declares interim dividend of Rs 5.50 per share"),
    )

    /** Two events that share an amount, a customer, a day or a phrase; the second is often a later step of the first. */
    private val different = listOf(
        Triple("BEL", "BEL wins Rs 1,240 crore order from Indian Army for 60 radars", "BEL gets Rs 1,240 crore order from Indian Army for electronic fuzes"),
        Triple("RVNL", "RVNL bags Rs 430 crore contract from Western Railway for signalling", "RVNL wins ₹430 crore electrification contract from South Western Railway"),
        Triple("LT", "L&T wins Rs 2,700 crore Gujarat desalination order", "L&T bags Rs 2,700 crore order in Tamil Nadu for water supply"),
        Triple("TATASTEEL", "Tata Steel raises Rs 2,000 crore via bonds at 7.65%", "CARE assigns AA+ rating to Tata Steel's Rs 2,000 crore bonds"),
        Triple("SBIN", "RBI fines SBI Rs 1.72 crore over KYC lapses", "SBI to challenge Rs 1.72 crore RBI penalty in court"),
        Triple("INFY", "Infosys signs \$500 million deal with Siemens", "Infosys loses \$500 million deal with Siemens"),
        Triple("INFY", "Infosys signs \$500 million AI deal with Siemens", "Infosys signs \$500 million cloud deal with Daimler"),
        Triple("SBIN", "SBI ATM looted in Bhopal, Rs 20 lakh stolen", "SBI ATM looted in Indore, Rs 20 lakh stolen"),
        Triple("SBIN", "Fire breaks out at SBI branch in Patna", "Fire at SBI branch in Lucknow destroys records"),
        Triple("ADANIENT", "Adani Enterprises to acquire 26% stake in Cococart for Rs 200 crore", "Adani Enterprises completes acquisition of 26% stake in Cococart for Rs 200 crore"),
        Triple("INFY", "Infosys Q3 profit climbs 8% to Rs 7,100 crore", "Wipro, Infosys, TCS, HCL Tech Q3 results: whose profit rose the most"),
        Triple("SUNPHARMA", "USFDA approves Sun Pharma's generic version of Revlimid", "USFDA issues warning letter to Sun Pharma's Halol plant"),
        Triple("HAL", "HAL delivers first Tejas Mk1A to Indian Air Force", "HAL delivers second Tejas Mk1A to Indian Air Force"),
        Triple("TATAMOTORS", "Tata Motors to hike commercial vehicle prices by 2% from January", "Tata Motors to hike passenger vehicle prices by 2% from January"),
        Triple("WIPRO", "Wipro names Aparna Iyer as CFO", "Wipro CFO Jatin Dalal resigns"),
        Triple("SBIN", "SBI cuts home loan rates by 25 bps", "SBI cuts FD rates by 25 bps"),
        Triple("BHEL", "BHEL secures Rs 6,650 crore thermal plant order from NTPC", "BHEL, L&T, Thermax, Siemens vie for NTPC's Rs 6,650 crore order"),
        Triple("COALINDIA", "Coal India declares interim dividend of Rs 5.50 per share", "Coal India shares to trade ex-dividend on Friday, Rs 5.50 per share"),
        Triple("RELIANCE", "Reliance to invest Rs 75,000 crore in Andhra Pradesh biogas plants", "Reliance to invest Rs 75,000 crore in Assam data centres"),
        Triple("TCS", "TCS to lay off 12,000 employees this year", "TCS to hire 12,000 freshers this year"),
        Triple("BEL", "BEL wins Rs 500 crore order from Indian Navy for 20 radars", "BEL wins Rs 500 crore order from Indian Navy for 20 sonars"),
        Triple("LT", "L&T bags Rs 3,000 crore order for Kakinada port", "L&T bags Rs 3,000 crore order for Ennore port"),
        Triple("RVNL", "RVNL bags Rs 300 crore order from NHAI for road widening", "RVNL emerges lowest bidder for Rs 300 crore NHAI road widening order"),
        Triple("BEL", "BEL bags Rs 500 crore order from Navy", "BEL begins deliveries of Rs 500 crore order from Navy"),
        Triple("SBIN", "SBI raises Rs 5,000 crore via tier-2 bonds at 7.4% coupon", "SBI raises Rs 5,000 crore via AT1 bonds at 7.9% coupon"),
        Triple("SBIN", "SBI raises Rs 5,000 crore via tier-2 bonds", "SBI repays Rs 5,000 crore tier-2 bonds"),
        Triple("ADANIENT", "Adani Enterprises to acquire 51% stake in Cococart for Rs 100 crore", "Adani Enterprises to acquire 51% stake in Aviserve for Rs 100 crore"),
        Triple("SBIN", "SBI reports cyber incident, services hit", "SBI gets RBI notice over cyber incident"),
        Triple("SBIN", "SBI reports cyber incident, services hit", "SBI restores services after cyber incident"),
        Triple("SBIN", "SBI reports cyber incident", "SBI hires auditor for forensic probe of cyber incident"),
        Triple("SBIN", "SBI reports cyber incident", "SBI Card reports cyber incident"),
        Triple("SBIN", "SBI reports cyber incident", "How to protect your money after SBI cyber incident: 5 tips"),
        Triple("SBIN", "SBI reports cyber incident", "SBI and PNB report cyber incidents"),
        Triple("SBIN", "SBI hit by cyber attack", "CERT-In issues guidelines for banks after cyber attack"),
        Triple("INFY", "Infosys to buy back shares worth Rs 18,000 crore", "Infosys buyback of Rs 18,000 crore subscribed 8 times"),
        Triple("SBIN", "CRISIL assigns AAA rating to SBI's Rs 5,000 crore bonds", "CRISIL withdraws rating on SBI's Rs 5,000 crore bonds"),
        Triple("SBIN", "RBI fines SBI Rs 1 crore", "Consumer court fines SBI Rs 1 crore"),
        Triple("TCS", "TCS wins 10-year deal worth \$1 billion from BSNL", "TCS wins \$1 billion 10-year deal from Aviva"),
        Triple("BHEL", "BHEL bags 800 MW power plant order in Raichur", "BHEL bags 800 MW power plant order in Singrauli"),
        Triple("HAL", "HAL to supply 12 helicopters to Army", "HAL to supply 12 helicopters to Coast Guard"),
        Triple("HAL", "HAL wins order for 97 Tejas jets worth Rs 62,000 crore", "HAL signs engine deal for 97 Tejas jets with GE"),
        Triple("MARUTI", "Maruti recalls 5,000 Swift cars over steering fault", "Maruti recalls 9,000 Baleno cars over steering fault"),
        Triple("SBIN", "SBI hikes MCLR rates by 10 bps", "SBI hikes home loan rates by 10 bps"),
        Triple("WIPRO", "Wipro appoints Sanjeev Jain as COO", "Wipro appoints Hari Shetty as CTO"),
        Triple("RELIANCE", "Reliance to sell 10% stake in Jio to investors at Rs 1,200", "Reliance to sell 10% stake in retail arm to investors at Rs 1,200"),
        Triple("COALINDIA", "Coal India wage hike of 19% approved for workers", "Coal India wage hike of 19% challenged in court"),
        Triple("TATASTEEL", "Fire at Tata Steel plant in Jamshedpur injures three", "Gas leak at Tata Steel plant in Jamshedpur injures three"),
        Triple("SBIN", "Govt to sell 5% stake in SBI via offer for sale at Rs 900", "Govt's 5% SBI stake sale subscribed twice on day one"),
        Triple("SUNPHARMA", "Sun Pharma to acquire Organon for \$10 billion", "Sun Pharma shareholders approve \$10 billion Organon acquisition"),
        Triple("LT", "L&T bags Rs 5,000 crore order from Saudi Aramco for gas pipeline", "L&T bags Rs 5,000 crore order from Saudi Electricity for substations"),
    )

    @Test
    fun otherWordsForOneEventJoin() = same.forEach { (symbol, a, b) -> assertEquals("$a | $b", 1, count(symbol, a, b)) }

    @Test
    fun sharedFiguresAndPhrasesDoNotJoinTwoEvents() =
        different.forEach { (symbol, a, b) -> assertEquals("$a | $b", 2, count(symbol, a, b)) }

    @Test
    fun aStoryMustAgreeWithTheFirstOfItsGroup() {
        val events = group(
            story("BEL bags Rs 500 crore order for 60 radars from Indian Navy"),
            story("BEL bags Rs 500 crore order from Indian Navy, shares up 4%", START + HOUR),
            story("BEL shares up 4% as Sensex rises", START + 2 * HOUR),
        )
        assertEquals(listOf(1, 2), events.map { it.versions.size }.sorted())
    }

    @Test
    fun aRoundUpJoinsOnlyItsOwnCopies() {
        val list = "Stocks to watch: BEL, HAL, BHEL, RVNL"
        assertEquals(1, group(story(list, id = "a"), story(list, START + HOUR, id = "b")).size)
        assertEquals(2, count("BEL", "BEL and 6 others report cyber incidents", "BEL reports cyber incident"))
        assertEquals(2, count("BEL", "BEL and HAL report cyber incidents", "BEL reports cyber incident"))
    }

    @Test
    fun aPriceMoveJoinsOnlyTheEventItNames() {
        val event = "BEL bags Rs 500 crore order from Indian Navy"
        assertEquals(1, count("BEL", event, "BEL shares jump 5% after Rs 500 crore Navy order"))
        assertEquals(2, count("BEL", event, "BEL shares jump 5% in early trade"))
    }
}
