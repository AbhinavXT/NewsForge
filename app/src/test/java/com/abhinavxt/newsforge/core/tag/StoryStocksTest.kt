package com.abhinavxt.newsforge.core.tag

import com.abhinavxt.newsforge.core.feed.FeedKind
import org.junit.Assert.assertEquals
import org.junit.Test

class StoryStocksTest {

    private val lexicon = SymbolLexicon(
        SeedSymbols.ENTRIES + listOf(
            "ZENTRIX" to "Zentrix Mills Limited",
            "QUORVA" to "Quorva Foods Limited",
            "IRCON" to "Ircon International Limited",
            "BASF" to "BASF India Limited",
            "MFSL" to "Max Financial Services Limited",
            "ARE&M" to "Amara Raja Energy & Mobility Limited",
            "MOTILALOFS" to "Motilal Oswal Financial Services Limited",
            "YESBANK" to "Yes Bank Limited",
        ).map { (symbol, name) ->
            val short = name.removeSuffix(" Limited")
            SymbolEntry(symbol, name, listOf(short, short.removeSuffix(" Financial Services")), generated = true)
        },
    )

    private fun stocks(title: String, summary: String? = null) = StoryStocks.of(title, summary, FeedKind.RSS, lexicon)

    private fun assertStocks(title: String, summary: String?, vararg expected: String) =
        assertEquals(title, expected.toList(), stocks(title, summary))

    @Test
    fun `a filing carries its own ticker, however short or odd`() {
        for (ticker in listOf("IRCON", "BASF", "MFSL", "ARE&M", "ZENTRIX")) {
            for (kind in FeedKind.entries.filter { it.isNse }) {
                assertEquals(listOf(ticker), StoryStocks.of("$ticker — Acquisition", "Stake in Infosys", kind, lexicon))
            }
        }
    }

    @Test
    fun `a filing of a ticker the company list does not know carries none`() {
        assertEquals(emptyList<String>(), StoryStocks.of("NOSUCH — Acquisition of Infosys", null, FeedKind.NSE_ANNOUNCEMENT, lexicon))
        // The same words from the web are a headline, read for its companies.
        assertStocks("NOSUCH — Acquisition of Infosys", null, "INFY")
    }

    @Test
    fun `the headline's companies count and the summary's do not`() {
        assertStocks("Infosys wins a large order", "Zentrix Mills and Quorva Foods also gained.", "INFY")
    }

    @Test
    fun `a broker is not the subject`() {
        assertStocks("Motilal Oswal recommends buying Zentrix Mills", null, "ZENTRIX")
        assertStocks("Motilal Oswal profit rises", null, "MOTILALOFS")
    }

    @Test
    fun `a lender is not the subject`() {
        assertStocks("Zentrix Mills seeks Rs 900 crore loan from SBI", null, "ZENTRIX")
        assertStocks("SBI loan book grows", null, "SBIN")
    }

    @Test
    fun `the holder of a pledge is not the subject`() {
        assertStocks("Zentrix Mills promoter pledges shares with Yes Bank", null, "ZENTRIX")
        assertStocks("Zentrix Mills partners with Yes Bank", null, "ZENTRIX", "YESBANK")
    }

    @Test
    fun `the host of a meeting is not the subject`() {
        assertStocks("Zentrix Mills to attend Motilal Oswal investor conference", null, "ZENTRIX")
        assertStocks("Zentrix Mills and Motilal Oswal sign a pact", null, "ZENTRIX", "MOTILALOFS")
    }

    @Test
    fun `a customer stays beside the company that won the order`() {
        assertStocks("Zentrix Mills wins order from Tata Power", "Quorva Foods is a peer.", "ZENTRIX", "TATAPOWER")
    }

    @Test
    fun `a short name in the headline takes the summary's fuller one`() {
        assertStocks("Reliance to buy a startup", "Reliance Industries will pay in cash.", "RELIANCE")
        assertStocks("ZENTRIX: what to expect", "Zentrix Mills reports on Friday.", "ZENTRIX")
        assertStocks("A reliance on imports grows", "Reliance Industries imports crude.")
    }

    @Test
    fun `a word many houses share brings nobody from the summary`() {
        assertStocks("Tata group plans a new plant", "Tata Steel will run it.")
        assertStocks("Zentrix group plans a new plant", "Zentrix Mills will run it.", "ZENTRIX")
    }

    @Test
    fun `a headline that counts stocks takes every name`() {
        val summary = "Infosys, Zentrix Mills and Quorva Foods trade ex-date."
        assertStocks("6 stocks to turn ex-date on Friday", summary, "INFY", "ZENTRIX", "QUORVA")
        assertStocks("These EMS stocks are rallying", summary, "INFY", "ZENTRIX", "QUORVA")
        assertStocks("Promoter sells 5 lakh shares of Infosys", summary, "INFY")
    }

    @Test
    fun `an open list takes the names near the start`() {
        val late = "Infosys reports today. " + "Nothing else happened. ".repeat(13) + "Zentrix Mills too."
        assertStocks("Quorva Foods and more: what to track", late, "QUORVA", "INFY")
        assertStocks("Stocks to watch today", late, "INFY")
        assertStocks("Quorva Foods: what to track", late, "QUORVA")
    }

    @Test
    fun `a headline of no company over a summary that lists three takes them`() {
        val three = "Infosys, Zentrix Mills and Quorva Foods reported today."
        assertStocks("Results season: who beat the street", three, "INFY", "ZENTRIX", "QUORVA")
        assertStocks("Results season: who beat the street", "Infosys and Zentrix Mills reported today.")
        assertStocks("Tata Power beats the street", three, "TATAPOWER")
        assertStocks("Nifty in results season", three)
        // The broker is no subject, and is still a company the headline names.
        assertStocks("Yes Bank recommends buying on dips", three)
    }

    @Test
    fun `one unnamed company is the first the summary names`() {
        val summary = "Zentrix Mills said on Monday it beat Quorva Foods to it."
        assertStocks("This smallcap company bags a big order", summary, "ZENTRIX")
        assertStocks("This order book keeps growing", summary)
        assertStocks("Board to consider bonus issue on Friday", summary, "ZENTRIX")
        assertStocks("School board approves new syllabus", summary)
    }

    @Test
    fun `beside a customer the unnamed company is another one`() {
        val summary = "Tata Power has placed it with Zentrix Mills."
        assertStocks("Smallcap company bags order from Tata Power", summary, "TATAPOWER", "ZENTRIX")
        assertStocks("Infosys shares gain on order from Tata Power", summary, "INFY", "TATAPOWER")
    }

    @Test
    fun `a bystander is not taken for the unnamed company`() {
        val summary = "Yes Bank holds the shares of Zentrix Mills."
        assertStocks("Promoter pledges shares with Yes Bank", summary, "ZENTRIX")
    }

    @Test
    fun `a market wrap takes no summary names`() {
        val summary = "Infosys and Zentrix Mills led the fall."
        assertStocks("Sensex drops 400 points as IT shares slide", summary)
        assertStocks("IT shares slide", summary, "INFY")
    }

    @Test
    fun `only the stored part of the summary is read`() {
        val far = "x".repeat(StoryStocks.SUMMARY_CHARS) + " Zentrix Mills"
        assertStocks("This smallcap company bags a big order", far)
        assertStocks("This smallcap company bags a big order", far.takeLast(100), "ZENTRIX")
    }

    @Test
    fun `an authority acting on a bank's loans makes the bank the subject`() {
        assertStocks("RBI orders Rs 100 crore fine on loans from Yes Bank", null, "YESBANK")
        assertStocks("SEBI launches probe into loans from Yes Bank", null, "YESBANK")
        assertStocks("CBI probes fraud in home loans from Yes Bank", null, "YESBANK")
        assertStocks("SEBI fines Zentrix Mills over loans from Yes Bank", null, "ZENTRIX")
        assertStocks("Zentrix Mills faces fine on loans from Yes Bank", null, "ZENTRIX")
        assertStocks("RBI eases rules as firms seek loans from Yes Bank", null)
    }

    @Test
    fun `the headline's own stocks take short names from the summary and no asides`() {
        fun inHeadline(title: String, summary: String?) = StoryStocks.inHeadline(title, summary, lexicon)
        val summary = "Reliance Industries said its servers were hit. Infosys is its vendor."
        assertEquals(listOf("RELIANCE"), inHeadline("Reliance hit by ransomware attack", summary))
        assertEquals(emptyList<String>(), inHeadline("Reliance hit by ransomware attack", null))
        assertEquals(emptyList<String>(), inHeadline("Retailer hit by ransomware attack", summary))
        assertEquals(listOf("QUORVA"), inHeadline("Quorva Foods hit by ransomware attack", summary))
    }
}
