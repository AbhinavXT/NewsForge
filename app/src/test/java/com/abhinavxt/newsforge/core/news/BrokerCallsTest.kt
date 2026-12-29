package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.quote.BrokerTarget
import com.abhinavxt.newsforge.core.quote.TargetPrices
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolEntry
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** Headlines here are made up. */
class BrokerCallsTest {

    private val now = START

    private fun told(title: String, daysAgo: Long = 0, source: String = "Wire") =
        story(title, now - daysAgo * DAY, source = source)

    private val lexicon = SymbolLexicon(
        SeedSymbols.ENTRIES + SymbolEntry("SBICARD", "SBI Cards and Payment Services", listOf("SBI Card")) +
            SymbolEntry("NUVAMA", "Nuvama Wealth Management", listOf("Nuvama")),
    )

    private fun view(vararg versions: NewsVersion, symbol: String = "SBIN", price: Double? = 1000.0, exDates: List<LocalDate> = emptyList()) =
        BrokerCalls.of(versions.toList(), symbol, now, lexicon = lexicon, lastPrice = price, exDates = exDates)

    private fun BrokerCall.line() = "$broker/${rating ?: "-"}/${target?.toInt() ?: "-"}"

    private fun read(title: String, symbol: String = "SBIN") = view(told(title), symbol = symbol).calls.map { it.line() }.sorted()

    private fun expect(vararg cases: Pair<String, String>) = cases.forEach { (title, want) ->
        assertEquals(title, if (want.isEmpty()) emptyList() else want.split(";"), read(title))
    }

    @Test
    fun `a name two companies share is the page's stock on both pages`() {
        for (symbol in listOf("TMPV", "TMCV")) {
            assertEquals(symbol, listOf("Citi/BUY/900"), read("Citi keeps Buy on Tata Motors, target price Rs 900", symbol))
        }
    }

    @Test
    fun `reads broker, stance and target`() = expect(
        "Citi keeps Buy on SBI, target price Rs 1,300" to "Citi/BUY/1300",
        "SBI: MOFSL maintains Neutral with a target of ₹1,050" to "Motilal Oswal/HOLD/1050",
        "Jefferies downgrades SBI to Underperform; ₹900 price target" to "Jefferies/SELL/900",
        "Nomura upgrades SBI to Buy from Hold" to "Nomura/BUY/-",
        "CLSA raises SBI target from Rs 900 to Rs 1,100" to "CLSA/-/1100",
        "CLSA raises SBI target to Rs 1,100 from Rs 900" to "CLSA/-/1100",
        "Investec sets Rs 700 price target on SBI, rates it Sell" to "Investec/SELL/700",
    )

    @Test
    fun `a figure without the words of a target is not one`() = expect(
        "SBI bags Rs 900 crore order, brokerage says" to "",
        "Jefferies sees SBI at Rs 900 crore target for fee income" to "",
        "SBI shares at Rs 900 as Nomura stays bullish" to "Nomura/-/-",
        "SBI upside of 20% seen by Nomura" to "Nomura/-/-",
        "SBI share price target 2030: will it cross Rs 2,000?" to "",
        "Buy SBI with stop loss of Rs 850, says analyst" to "null/BUY/-",
        "SBI: brokerage drops old target of Rs 700" to "",
        "Brokerage sees SBI sales target of Rs 500 as tough" to "",
        "SBI target Rs 900-950, says analyst" to "",
    )

    @Test
    fun `another company's target is not this stock's`() = expect(
        "Nomura sets target of Rs 400 on Acme; SBI flat" to "",
        "SBI steady as Acme target of Rs 400 is raised by Nomura" to "",
        "Buy SBI, target Rs 900; Buy ICICI Bank, target Rs 1,400" to "null/BUY/900",
        "Citi: Sell ICICI Bank with target Rs 1,000, Buy SBI" to "Citi/BUY/-",
        "SBI and ICICI Bank: Citi sees target of Rs 900" to "",
        "Nomura says Buy on Acme, SBI may follow" to "",
    )

    @Test
    fun `brokers pair with targets only when the wording is plain`() {
        expect(
            "SBI target: Citi at Rs 1,000, Jefferies at Rs 1,200" to "Citi/-/1000;Jefferies/-/1200",
            "Citi, Jefferies see SBI target price of Rs 1,100" to "${BrokerCalls.SEVERAL}/-/1100",
            "Citi and Jefferies differ as SBI targets span Rs 1,000 and price target Rs 1,200" to "",
        )
    }

    @Test
    fun `not a call`() = expect(
        "SBI Securities says subscribe to Acme IPO" to "",
        "SBI Securities picks Acme for 2027" to "",
        "Jefferies report on banks names SBI" to "",
        "Nomura initiates coverage on Acme with Buy; SBI steady" to "",
        "SBI, ICICI Bank, HDFC Bank, Axis Bank: Citi says Buy" to "",
        "SBI shares: should you buy, sell or hold?" to "",
        "Japan lender to buy stake in SBI arm, brokerage notes" to "",
    )

    @Test
    fun `a brokerage company is the subject on its own page and as a share`() {
        assertEquals(emptyList<String>(), read("Motilal Oswal shares in focus, analysts see target price of Rs 900 for SBI", "MOTILALOFS"))
        assertEquals(emptyList<String>(), read("Jefferies says buy Nuvama shares; SBI flat"))
    }

    @Test
    fun `the outlet is not the broker`() {
        val call = view(told("SBI target price Rs 900 - Sharekhan", source = "Sharekhan")).calls.single()
        assertNull(call.broker)
    }

    @Test
    fun `repeats make one call`() {
        val view = view(
            told("Citi keeps Buy on SBI, target Rs 1,000", 0),
            told("Citi retains Buy on SBI", 2),
            told("SBI: Citi sets target of Rs 1,000", 6),
            told("SBI target price Rs 1,000, says brokerage", 4),
        )
        assertEquals(listOf("Citi/BUY/1000"), view.calls.map { it.line() })
        assertEquals(4, view.calls.single().versions.size)
    }

    @Test
    fun `a newer call replaces the broker's earlier one`() {
        val view = view(
            told("Citi cuts SBI target to Rs 900", 1),
            told("Citi sets SBI target of Rs 1,200", 30),
            told("Nomura sets SBI target of Rs 1,100", 10),
        )
        assertEquals(listOf("Citi/-/900", "Nomura/-/1100"), view.calls.map { it.line() })
        assertEquals(listOf("Citi/-/1200"), view.earlier.map { it.line() })
        assertEquals(900.0, view.consensus!!.low, 0.0)
        assertEquals(1100.0, view.consensus!!.high, 0.0)
    }

    @Test
    fun `calls past 120 days or undated are never counted`() {
        val view = view(
            told("Citi sets SBI target of Rs 900", 121),
            story("Nomura sets SBI target of Rs 800", at = null),
            told("CLSA sets SBI target of Rs 1,000", 120),
        )
        assertEquals(listOf("CLSA/-/1000"), view.calls.map { it.line() })
        assertEquals(2, view.older.size)
        assertNull(view.consensus)
    }

    @Test
    fun `the range is that of TargetPrices on the same input`() {
        val titles = listOf(
            "Citi sets SBI price target of Rs 1,000" to 1L,
            "Nomura sets SBI price target of Rs 1,200" to 20L,
            "CLSA sets SBI price target of Rs 1,100" to 40L,
            "Jefferies sets SBI price target of Rs 800" to 150L,
        )
        val notes = titles.map { (t, d) -> BrokerTarget(TargetPrices.parse(t)!!, now - d * DAY, "Wire", t) }
        val old = TargetPrices.consensus(notes, now)!!
        val mine = view(*titles.map { told(it.first, it.second) }.toTypedArray()).consensus!!
        val found = BrokerCalls.of(emptyList(), "SBIN", now, notes, LEXICON, 1000.0).consensus!!
        for (c in listOf(mine, found)) {
            assertEquals(listOf(old.low, old.high, old.median), listOf(c.low, c.high, c.median))
            assertEquals(old.count, c.count)
        }
    }

    @Test
    fun `an amount of change is not a target`() = expect(
        "Citi raises SBI target by Rs 100" to "Citi/-/-",
        "Citi raises SBI target by Rs 100 to Rs 900" to "Citi/-/900",
    )

    @Test
    fun `the stock must be the figure's subject`() = expect(
        "Acme rallies on SBI loan; Citi sets target price of Rs 500" to "",
        "SBI arm: Citi sets target price of Rs 500" to "",
        "Acme wins order from SBI, Citi says Buy" to "",
        "Acme shares gain as Citi says Buy; SBI flat" to "",
        "SBI loan book grows as Acme gets Rs 500 target price" to "",
        "SBI results: Citi sets target price of Rs 900" to "Citi/-/900",
        "Citi sets target price of Rs 900 after SBI results" to "Citi/-/900",
    )

    @Test
    fun `a withdrawn stance is none`() = expect(
        "Citi no longer has a Buy on SBI" to "Citi/-/-",
        "Citi removes Buy rating on SBI" to "Citi/-/-",
        "Citi withdraws Buy on SBI, drops target of Rs 900" to "Citi/-/-",
        "Citi still has a Buy rating on SBI" to "Citi/BUY/-",
    )

    @Test
    fun `a move to a stance is read and ends the old target`() {
        expect("Citi cuts SBI to Sell" to "Citi/SELL/-", "Citi moves SBI to Neutral" to "Citi/HOLD/-", "Citi raises SBI to Buy" to "Citi/BUY/-")
        for (newer in listOf("Citi cuts SBI to Sell", "Citi removes Buy on SBI", "Citi turns cautious on SBI", "Citi lowers SBI target")) {
            val view = view(told(newer, 1), told("Citi keeps Buy on SBI, target Rs 1,000", 2))
            assertEquals(newer, emptyList<BrokerTarget>(), view.notes)
            assertNull(newer, view.calls.single().target)
        }
        assertEquals(1000.0, view(told("Citi keeps Buy on SBI", 1), told("Citi keeps Buy on SBI, target Rs 1,000", 2)).calls.single().target!!, 0.0)
    }

    @Test
    fun `the same stance keeps the earlier target and its date, another drops it`() {
        val first = told("Citi keeps Buy on SBI, target Rs 1,000", 20)
        val same = view(told("Citi retains Buy on SBI", 1), first)
        assertEquals("Citi/BUY/1000", same.calls.single().line())
        assertEquals(now - 20 * DAY, same.notes.single().publishedAt)
        assertEquals("Citi/SELL/-", view(told("Citi says Sell on SBI", 1), first).calls.single().line())
        assertEquals("Citi/-/-", view(told("Citi remains bullish on SBI", 1), first).calls.single().line())
    }

    @Test
    fun `one figure a week on is a new call`() {
        val view = view(told("Citi sets SBI target of Rs 900", 0), told("SBI: Citi target Rs 900", 8))
        assertEquals(1, view.calls.single().versions.size)
        assertEquals(1, view.earlier.size)
        val unnamed = view(told("Citi sets SBI target of Rs 900", 0), told("SBI target price Rs 900, says brokerage", 8))
        assertEquals(2, unnamed.calls.size)
        assertEquals(1, view(told("Citi sets SBI target of Rs 900", 0), told("SBI target price Rs 900, says brokerage", 6)).calls.size)
    }

    @Test
    fun `a house named as something to buy is not the broker`() = expect(
        "Analyst says hold Emkay; SBI target price Rs 900" to "null/-/900",
        "Emkay says SBI target price Rs 900" to "Emkay/-/900",
    )

    @Test
    fun `no price, no range, and figures far from it are left out`() {
        val calls = arrayOf(told("Citi sets SBI target of Rs 100"), told("Nomura sets SBI target of Rs 1,000"), told("CLSA sets SBI target of Rs 10,000"), told("UBS sets SBI target of Rs 1,200"))
        val view = view(*calls)
        assertEquals(4, view.calls.size)
        assertEquals(listOf(1000.0, 1200.0), listOf(view.consensus!!.low, view.consensus!!.high))
        val blind = view(*calls, price = null)
        assertEquals(4, blind.calls.size)
        assertNull(blind.consensus)
        assertEquals(emptyList<BrokerTarget>(), blind.notes)
    }

    @Test
    fun `a target from before a split or bonus is not counted`() {
        val calls = arrayOf(told("Citi sets SBI target of Rs 1,100", 20), told("Nomura sets SBI target of Rs 1,000", 2))
        val today = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate()
        assertEquals(listOf(1000.0), view(*calls, exDates = listOf(today.minusDays(10))).notes.map { it.price })
        assertEquals(2, view(*calls, exDates = listOf(today.plusDays(10))).notes.size)
        assertEquals(2, view(*calls, exDates = listOf(today.minusDays(30))).notes.size)
    }

    @Test
    fun `only a present base target counts`() = expect(
        "SBI hits Citi target of Rs 900" to "",
        "Citi SBI target of Rs 1,000 achieved early" to "",
        "Citi lifts SBI target by 8% to Rs 1,180" to "Citi/-/1180",
        "SBI nears Citi target of Rs 900" to "",
        "Citi withdraws SBI target of Rs 900" to "Citi/-/-",
        "Citi: SBI bull case target Rs 1,400" to "",
        "Citi: SBI base case target Rs 1,100, bull case Rs 1,400" to "Citi/-/1100",
        "Citi SBI target Rs 900 earlier, now Rs 1,100" to "Citi/-/1100",
    )

    @Test
    fun `two figures are a spread unless the target moved`() = expect(
        "Citi sees SBI target of Rs 1,100 to 1,200" to "",
        "Citi SBI targets Rs 1,600 and Rs 1,700" to "",
        "Citi SBI target from Rs 1,100 to Rs 1,200" to "",
        "Citi raises SBI target from Rs 1,100 to Rs 1,200" to "Citi/-/1200",
    )

    @Test
    fun `a stop loss after a comma does not hide the target`() = expect(
        "SBI: brokerage sets target Rs 190, stop loss Rs 170" to "null/-/190",
        "SBI: brokerage says Rs 170 stop loss" to "",
    )

    @Test
    fun `dividend, profit and tonne targets are not prices`() = expect(
        "Brokerage sees SBI dividend target of Rs 15" to "",
        "Brokerage sees SBI target of Rs 900 per tonne" to "",
        "Brokerage sees SBI target of Rs 900 profit" to "",
        "Brokerage sees SBI target of Rs 900 per share" to "null/-/900",
    )

    @Test
    fun `a broker dealing in the shares is not the caller`() = expect(
        "Citi buys SBI shares; brokerage sets target price of Rs 900" to "",
        "Citi to manage SBI share sale, brokerage sets target price of Rs 900" to "",
        "Citi buys Acme; brokerage sets SBI target price of Rs 900" to "null/-/900",
        "Citi holds Buy on SBI, target price of Rs 900" to "Citi/BUY/900",
        "Brokerage cuts Citi exposure; hold SBI" to "null/HOLD/-",
    )

    @Test
    fun `several brokers yield to one of them speaking later`() {
        val view = view(told("Nomura says Sell on SBI", 1), told("Citi, Nomura see SBI target price of Rs 900", 10))
        assertEquals(listOf("Nomura/SELL/-"), view.calls.map { it.line() })
        assertEquals(1, view.earlier.size)
        assertEquals(2, view(told("UBS says Sell on SBI", 1), told("Citi, Nomura see SBI target price of Rs 900", 10)).calls.size)
    }

    @Test
    fun `a listed broker's own calls are not its target`() {
        assertEquals(emptyList<String>(), read("Nuvama sets target price of Rs 900 for SBI", "NUVAMA"))
        assertEquals(emptyList<String>(), read("Nuvama: Buy Acme, target price Rs 900", "NUVAMA"))
        assertEquals(listOf("Citi/-/900"), read("Nuvama shares: Citi sets target price of Rs 900", "NUVAMA"))
    }

    @Test
    fun `two brokers at one price are two`() {
        val view = view(told("Citi sets SBI target of Rs 900"), told("Nomura sets SBI target of Rs 900", 1))
        assertEquals(2, view.consensus!!.count)
    }

    @Test
    fun `spellings and long text`() {
        expect("J.P. Morgan sets SBI target of Rs 900" to "JPMorgan/-/900", "SBI antique gold loan, brokerage target price Rs 900" to "")
        assertEquals(emptyList<String>(), BrokerHouses.mentions("SBI antique gold loan").map { it.name })
        read("SBI " + "target price of the ".repeat(20_000))
    }

    @Test
    fun `input order does not matter`() {
        val all = listOf(told("Citi keeps Buy on SBI, target Rs 1,000"), told("SBI target price Rs 1,000, says brokerage"), told("Nomura says Sell on SBI"))
        fun of(v: List<NewsVersion>) = BrokerCalls.of(v, "SBIN", now, lexicon = LEXICON)
        assertEquals(of(all).calls.map { it.line() }, of(all.reversed()).calls.map { it.line() })
        assertEquals(1, of(all).count(Rating.SELL))
        assertEquals(3, of(all).versionIds.size)
    }

    // Each shape of a target, beside a headline that is nearly it.

    @Test
    fun `the broker, its stance on the stock, then the target`() = expect(
        "Citi keeps Buy on SBI, target price Rs 900" to "Citi/BUY/900",
        "Citi keeps Buy on SBI rival, target price Rs 900" to "",
        "Citi upgrades SBI to Buy from Hold; raises target to Rs 900" to "Citi/BUY/900",
        "Citi upgrades SBI to Buy; Rs 900 target no longer valid" to "Citi/-/-",
        "Citi initiates coverage on SBI with Buy, target Rs 900" to "Citi/BUY/900",
        "Citi: Buy SBI, target Rs 900" to "Citi/BUY/900",
        "Citi: Buy SBI bonds, target Rs 900" to "",
        "Citi on SBI: Maintain Buy, target price at Rs 900" to "Citi/BUY/900",
        "Citi on SBI: Maintain Buy, most optimistic target Rs 900" to "Citi/BUY/-",
    )

    @Test
    fun `the stock, then the broker's words`() = expect(
        "SBI: Citi keeps Buy, target Rs 900" to "Citi/BUY/900",
        "SBI shares gain 3% after Q2 results; Citi keeps Buy, target Rs 900" to "Citi/BUY/900",
        "SBI shares fall as Citi cuts target price to Rs 900" to "Citi/-/900",
        "SBI sells stake in lender; Citi sets target price of Rs 900" to "",
        "SBI invests in start-up, Citi target Rs 900" to "",
        "SBI hires Citi; Nomura target Rs 900" to "",
        "SBI: Citi sets Rs 900 target on Acme" to "",
    )

    @Test
    fun `the broker sets or moves the stock's target`() = expect(
        "Citi raises SBI target to Rs 900 on strong loan growth" to "Citi/-/900",
        "Citi raises SBI target to Rs 900 in 2030" to "Citi/-/-",
        "Citi cuts target price on SBI to Rs 900 from Rs 1,000" to "Citi/-/900",
        "Citi cuts SBI target from last year's Rs 900" to "Citi/-/-",
        "Citi has Rs 900 target on SBI" to "Citi/-/900",
        "Citi had Rs 900 target on SBI" to "",
        "Citi's SBI target of Rs 900 missed" to "",
        "Citi sees SBI target of Rs 1,100/1,200" to "",
        "Citi sees Rs 900 target for cost cut at SBI" to "",
        "Citi sees SBI target of Rs 900 a kg" to "",
    )

    @Test
    fun `the stock's target, then who gave it`() = expect(
        "SBI target price cut to Rs 900 by Citi, rating Neutral" to "Citi/HOLD/900",
        "SBI target price cut to Rs 900 by Citi client" to "",
        "SBI gets Buy from Citi with target of Rs 900" to "Citi/BUY/900",
        "SBI client gets Buy from Citi with target of Rs 900" to "",
        "Buy SBI; target of Rs 900: Motilal Oswal" to "Motilal Oswal/BUY/900",
        "Buy SBI; buyback price of Rs 900: Motilal Oswal" to "",
        "SBI raises target price to Rs 900: Citi" to "",
    )

    @Test
    fun `a capital after the stock's name makes another company`() = expect(
        "SBI Cards: Citi keeps Buy, target price Rs 800" to "",
        "SBI Fintech Shares Rise 3%; Citi Keeps Buy, Target Price Rs 800" to "",
        "SBI-backed lender: Citi keeps Buy, target price Rs 800" to "",
        "SBI Shares Rise 3%; Citi Keeps Buy, Target Price Rs 800" to "Citi/BUY/800",
        "SBI Ltd: Citi keeps Buy, target price Rs 800" to "Citi/BUY/800",
    ).also {
        assertEquals(emptyList<String>(), read("M&M Financial: Citi keeps Buy, target price Rs 800", "M&M"))
        assertEquals(emptyList<String>(), read("L&T Tech: Citi keeps Buy, target price Rs 800", "LT"))
        assertEquals(emptyList<String>(), read("Reliance Retail: Citi keeps Buy, target price Rs 800", "RELIANCE"))
        assertEquals(listOf("Citi/BUY/800"), read("M&M: Citi keeps Buy, target price Rs 800", "M&M"))
    }

    @Test
    fun `two brokers give two calls only when each has its own words`() = expect(
        "SBI: Citi neutral, Jefferies has Buy" to "Citi/HOLD/-;Jefferies/BUY/-",
        "Citi neutral on SBI, Jefferies has Buy" to "Citi/HOLD/-;Jefferies/BUY/-",
        "SBI: Citi keeps Buy, target Rs 1,000; Jefferies cuts to Sell" to "Citi/BUY/1000;Jefferies/SELL/-",
        "SBI: Citi, Jefferies split between Buy and Sell" to "",
        "Citi, Jefferies say Buy on SBI" to "${BrokerCalls.SEVERAL}/BUY/-",
    )

    @Test
    fun `a copy of a cut without its figure keeps it, a new cut ends it`() {
        val cut = told("Citi keeps Buy on SBI, target cut to Rs 900", 9)
        fun after(title: String, daysAgo: Long) = listOf(told(title, daysAgo), cut).let { v ->
            assertEquals(view(*v.toTypedArray()).notes, view(*v.reversed().toTypedArray()).notes)
            view(*v.toTypedArray())
        }
        val copy = after("Citi cuts SBI target", 2)
        assertEquals(listOf("Citi/BUY/900"), copy.calls.map { it.line() })
        assertEquals(now - 9 * DAY, copy.notes.single().publishedAt)
        assertEquals("Citi/-/-", after("Citi cuts SBI target", 1).calls.single().line())
        assertEquals("Citi/-/-", after("Citi raises SBI target", 8).calls.single().line())
        assertEquals("Citi/-/-", after("Citi withdraws SBI target", 8).calls.single().line())
        val between = view(told("Citi cuts SBI target", 2), told("Citi sets SBI target of Rs 1,000", 4), cut)
        assertEquals("Citi/-/-", between.calls.single().line())
    }

    @Test
    fun `a figure from before a split stays out when it is told again`() {
        val today = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate()
        val split = listOf(today.minusDays(5))
        fun prices(vararg v: NewsVersion) = view(*v, exDates = split).notes.map { it.price }
        val before = told("Citi sets SBI target of Rs 1,000", 7)
        assertEquals(emptyList<Double>(), prices(told("SBI: Citi target Rs 1,000", 2), before))
        assertEquals(emptyList<Double>(), prices(told("SBI: Citi target Rs 1,000", 2), told("Citi sets SBI target of Rs 1,000", 90)))
        assertEquals(listOf(1100.0), prices(told("SBI: Citi target Rs 1,100", 2), before))
        assertEquals(listOf(1000.0), prices(told("SBI: Nomura target Rs 1,000", 2), before))
    }

    @Test
    fun `an earlier target ends when a newer headline speaks of one that was not read`() {
        val set = told("Citi keeps Buy on SBI, target Rs 1,000", 6)
        for (newer in listOf(
            "Citi keeps Buy on SBI, cuts target",
            "Citi keeps Buy on SBI but cuts target price",
            "Citi keeps Buy on SBI, raises target price by 10%",
            "SBI opens a branch; Citi maintains Buy, target Rs 900",
            "Citi keeps Buy on SBI, now at Rs 850",
            "Citi keeps Buy on SBI, bull case Rs 1,400",
        )) {
            val view = view(told(newer, 1), set)
            assertEquals(newer, "Citi/BUY/-", view.calls.single().line())
            assertEquals(newer, emptyList<BrokerTarget>(), view.notes)
        }
        assertEquals("Citi/BUY/1000", view(told("Citi keeps Buy on SBI after Q3 results", 1), set).calls.single().line())
        val other = view(told("SBI: Citi keeps Buy, target Rs 900; Jefferies keeps Buy", 1), told("Jefferies keeps Buy on SBI, target Rs 1,100", 9))
        assertEquals(listOf("Citi/BUY/900", "Jefferies/BUY/1100"), other.calls.map { it.line() }.sorted())
    }

    @Test
    fun `a stance with only cuts target is a copy of a cut and of nothing else`() {
        val newer = "Citi keeps Buy on SBI, cuts target"
        fun line(newer: String, older: String, daysAgo: Long) = view(told(newer, 1), told(older, daysAgo)).calls.single().line()
        assertEquals("Citi/BUY/900", line(newer, "Citi keeps Buy on SBI, cuts target to Rs 900", 8))
        assertEquals("Citi/BUY/-", line(newer, "Citi keeps Buy on SBI, cuts target to Rs 900", 9))
        assertEquals("Citi/BUY/-", line(newer, "Citi keeps Buy on SBI, raises target to Rs 900", 3))
        assertEquals("Citi/BUY/-", line("$newer, Rs 800 now likely", "Citi keeps Buy on SBI, cuts target to Rs 900", 3))
    }

    @Test
    fun `a phrase of occasion may open or close a call`() = expect(
        "SBI shares slip after Q3 update; Citi maintains Buy, target Rs 900" to "Citi/BUY/900",
        "SBI shares slip after Acme update; Citi maintains Buy, target Rs 900" to "",
        "Post Q3 results, Citi raises SBI target to Rs 900" to "Citi/-/900",
        "Post Rs 800 bid, Citi raises SBI target to Rs 900" to "Citi/-/-",
        "SBI target price Rs 900 on strong Q3 results, says Citi" to "Citi/-/900",
        "SBI target price Rs 900 on strong Q3 fees, says Citi" to "",
        "Citi has SBI target of Rs 900 ahead of Q3 FY27 results" to "Citi/-/900",
        "Citi has SBI target of Rs 900 ahead of Q3 profit of Rs 500" to "",
    )

    @Test
    fun `a name around the stock's name makes another company`() = expect(
        "SBI India: Citi keeps Buy, target Rs 900" to "",
        "New SBI: Citi keeps Buy, target Rs 900" to "",
        "SBI: Citi keeps Buy, new target Rs 900" to "Citi/BUY/900",
    )

    @Test
    fun `a house's longer legal name is still the house`() {
        expect(
            "Buy SBI; target of Rs 1050: Emkay Global Financial" to "Emkay/BUY/1050",
            "Buy SBI; target of Rs 1050: Nirmal Bang Institutional Equities" to "Nirmal Bang/BUY/1050",
            "Emkay Global Financial Services Ltd keeps Buy on SBI, target Rs 1050" to "Emkay/BUY/1050",
            "SBI: Emkay Global Financial shares fund sets target Rs 1050" to "",
            "SBI: Citi India fund sets target Rs 1050" to "",
        )
        assertEquals(emptyList<String>(), read("Buy SBI; target of Rs 1050: Emkay Global Financial", "EMKAY"))
        assertEquals(listOf("Citi/BUY/1050"), read("Emkay Global Financial: Citi keeps Buy, target Rs 1050", "EMKAY"))
    }

    @Test
    fun `the stock's target, a colon, then the broker's stance`() = expect(
        "SBI Share Price Target at Rs 950: Axis Securities Maintains BUY Call for SBI" to "Axis Securities/BUY/950",
        "SBI share price target of Rs 950: Axis Securities maintains Buy" to "Axis Securities/BUY/950",
        "SBI Share Price Target at Rs 950: Axis Securities Maintains BUY Call for Acme" to "",
        "SBI share price target at Rs 950 missed: Axis Securities maintains Buy" to "",
        "SBI loan target at Rs 950: Axis Securities maintains Buy" to "Axis Securities/BUY/-",
    )

    @Test
    fun `an unnamed copy joins the named call of the same story`() {
        val named = told("Buy SBI; target of Rs 1050: Emkay Global Financial", 1)
        fun calls(title: String, daysAgo: Long = 0) = view(named, told(title, daysAgo)).calls.map { it.line() }
        assertEquals(listOf("Emkay/BUY/1050"), calls("Buy SBI; target of Rs 1050: Unheard House"))
        assertEquals(listOf("Emkay/BUY/1050"), calls("Buy SBI; target"))
        assertEquals(2, calls("Buy SBI; target of Rs 1200: Unheard House").size)
        assertEquals(2, calls("Buy SBI, says analyst").size)
        assertEquals(2, calls("Buy SBI; target of Rs 1050: Unheard House", 20).size)
    }

    @Test
    fun `a house's own page needs someone else named to give a call`() {
        assertEquals(emptyList<String>(), read("Motilal Oswal: Buy, target price Rs 900", "MOTILALOFS"))
        assertEquals(emptyList<String>(), read("Anand Rathi: Buy, target price Rs 900", "ANANDRATHI"))
        assertEquals(listOf("Citi/BUY/900"), read("Citi keeps Buy on Motilal Oswal, target Rs 900", "MOTILALOFS"))
        assertEquals(listOf("Citi/BUY/900"), read("Anand Rathi: Citi keeps Buy, target Rs 900", "ANANDRATHI"))
    }
}
