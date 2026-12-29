package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.quote.BrokerTarget
import com.abhinavxt.newsforge.core.quote.TargetPrices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Headlines here are made up. */
class BrokerCallsTest {

    private val now = START

    private fun told(title: String, daysAgo: Long = 0, source: String = "Wire") =
        story(title, now - daysAgo * DAY, source = source)

    private fun view(vararg versions: NewsVersion, symbol: String = "SBIN") =
        BrokerCalls.of(versions.toList(), symbol, now, lexicon = LEXICON)

    private fun BrokerCall.line() = "$broker/${rating ?: "-"}/${target?.toInt() ?: "-"}"

    private fun read(title: String, symbol: String = "SBIN") = view(told(title), symbol = symbol).calls.map { it.line() }.sorted()

    private fun expect(vararg cases: Pair<String, String>) = cases.forEach { (title, want) ->
        assertEquals(title, if (want.isEmpty()) emptyList() else want.split(";"), read(title))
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
    fun `old targets are not restated after a bonus, as before`() {
        val view = view(told("SBI bonus record date today", 0), told("Citi sets SBI target of Rs 2,000", 20))
        assertEquals(2000.0, view.notes.single().price, 0.0)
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
        val found = BrokerCalls.of(emptyList(), "SBIN", now, notes, LEXICON).consensus!!
        for (c in listOf(mine, found)) {
            assertEquals(listOf(old.low, old.high, old.median), listOf(c.low, c.high, c.median))
            assertEquals(old.count, c.count)
        }
    }

    @Test
    fun `input order does not matter`() {
        val all = listOf(told("Citi keeps Buy on SBI, target Rs 1,000"), told("SBI target price Rs 1,000, says brokerage"), told("Nomura says Sell on SBI"))
        fun of(v: List<NewsVersion>) = BrokerCalls.of(v, "SBIN", now, lexicon = LEXICON)
        assertEquals(of(all).calls.map { it.line() }, of(all.reversed()).calls.map { it.line() })
        assertEquals(1, of(all).count(Rating.SELL))
        assertEquals(3, of(all).versionIds.size)
    }
}
