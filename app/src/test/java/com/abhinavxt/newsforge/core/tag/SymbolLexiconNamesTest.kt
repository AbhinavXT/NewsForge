package com.abhinavxt.newsforge.core.tag

import org.junit.Assert.assertEquals
import org.junit.Test

/** Family names, names that are nobody's, tickers that are words. A few rows in the shape of NSE's list. */
class SymbolLexiconNamesTest {

    private fun listed(symbol: String, name: String) =
        SymbolEntry(symbol, "$name Limited", listOf(name), generated = true)

    private val lexicon = SymbolLexicon(
        SeedSymbols.ENTRIES + listOf(
            listed("VAML", "Vedanta Aluminium Metal"),
            listed("VOGL", "Vedanta Oil and Gas"),
            listed("LICHSGFIN", "LIC Housing Finance"),
            listed("NTPCGREEN", "NTPC Green Energy"),
            listed("SBIFUNDS", "SBI Funds Management"),
            listed("BANKINDIA", "Bank of India"),
            listed("RETAIL", "JHS Svendgaard Retail Ventures"),
            listed("GERMAN", "German Green Steel and Power"),
            listed("PREMIER", "Premier Energies"),
            listed("ELEVATE", "Elevate Campuses"),
            listed("TRENTIUM", "Trentium"),
        ),
    )

    private fun tags(expected: String, text: String, inSummary: Boolean = false) {
        val symbols = expected.split(",").filter { it.isNotEmpty() }
        assertEquals(text, symbols, lexicon.match(text, inSummary))
    }

    @Test
    fun `a longer listed name owns its longer starts`() {
        tags("VAML", "Vedanta Aluminium shares list at a premium")
        tags("VEDL", "Vedanta shares fall on aluminium prices")
        tags("VOGL", "Vedanta Oil output rises")
        tags("LICHSGFIN", "LIC Housing raises lending rate")
        tags("LICI", "LIC raises stake in housing lender")
        tags("NTPCGREEN", "NTPC Green commissions solar park")
        tags("NTPC", "NTPC commissions green hydrogen plant")
        tags("SBIFUNDS", "SBI Funds files for listing")
        tags("SBIN", "SBI raises funds")
    }

    @Test
    fun `an unlisted namesake is nobody`() {
        for (name in CompanyNames.NOBODYS) tags("", "$name picks five stocks")
        tags("SBIN", "SBI shares gain")
        tags("SBILIFE", "SBI Life premium rises")
        tags("", "Reserve Bank of India holds rates")
        tags("BANKINDIA", "Bank of India cuts rates")
        tags("", "Japan's SBI to invest in the venture")
        tags("SBIN", "Japan's lender ties up with SBI")
        tags("BANKINDIA", "BOI cuts lending rate")
        tags("", "The boi said nothing")
    }

    @Test
    fun `a ticker that is a word needs its capitals`() {
        tags("", "IPO retail portion subscribed 3 times")
        tags("", "Retail investors pile in")
        tags("RETAIL", "RETAIL shares hit upper circuit")
        tags("RETAIL", "JHS Svendgaard shares rise")
        tags("GERMAN", "German Green Steel IPO opens")
        tags("", "German economy shrinks")
        tags("", "Orders worth a trentium")
        tags("TRENTIUM", "Trentium wins order")
        tags("SBIN", "Sbi shares gain")
    }

    @Test
    fun `a ticker inside another capitalised name is refused in a summary`() {
        tags("", "Sponsors of the Indian Premier League met.", inSummary = true)
        tags("", "The airline launched Akasa Elevate for staff.", inSummary = true)
        tags("PREMIER", "Indian Premier League sponsors")
        tags("PREMIER", "Shares of Premier rose.", inSummary = true)
        tags("PREMIER", "Shares of Premier Energies rose.", inSummary = true)
        tags("ELEVATE", "ELEVATE Hostels opened.", inSummary = true)
        tags("TRENTIUM", "Retailer Trentium Stores opened.", inSummary = true)
    }

    @Test
    fun `LTM in finance text is the last twelve months`() {
        for (text in listOf(
            "Stock trades at 20 times LTM EPS",
            "LTM revenue of $2 billion",
            "Margins on an LTM basis",
            "Revenue (LTM) stood at Rs 500 crore",
        )) {
            tags("", text)
        }
        for (text in listOf(
            "LTM — Financial Results",
            "LTM wins multi-year deal",
            "LTM profit rises 8%",
            "Brokerages on LTM: earnings preview",
        )) {
            tags("LTM", text)
        }
    }
}
