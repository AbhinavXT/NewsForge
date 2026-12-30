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
            listed("ALEMBICLTD", "Alembic"),
            listed("APLLTD", "Alembic Pharmaceuticals"),
            listed("QUORVALAB", "Quorva Laboratories"),
            listed("QUORVATEC", "Quorva Technologies"),
            listed("QUORVATE", "Quorva Technology"),
            listed("ZENPHARMA", "Zentrix Pharma"),
            listed("ZENTRIXPH", "Zentrix Pharmaceuticals"),
            listed("SUPREMEIND", "Supreme Industries"),
            listed("SUPREME", "Supreme Holdings & Hospitality (India)"),
            listed("RAYMOND", "Raymond"),
            listed("SCHNEIDER", "Schneider Electric Infrastructure"),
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
    fun `a name shortened as headlines do is the company's unless another owns it`() {
        tags("APLLTD", "Alembic Pharma gets US FDA nod")
        tags("ALEMBICLTD", "Alembic shares gain")
        tags("QUORVALAB", "Quorva Labs opens a plant")
        // Two companies come to the first, and the second is a company's own name.
        tags("", "Quorva Tech opens a plant")
        tags("ZENPHARMA", "Zentrix Pharma opens a plant")
        tags("ZENTRIXPH", "Zentrix Pharmaceuticals opens a plant")
    }

    @Test
    fun `the Supreme Court is no company`() {
        tags("", "Supreme Court stays the levy")
        tags("", "SUPREME COURT STAYS THE LEVY")
        tags("INFY", "Supreme Court rules for Infosys")
        tags("SUPREMEIND", "Supreme Industries moves court")
        tags("SUPREME", "Supreme shares gain after court order")
    }

    @Test
    fun `ITC beside tax words is the tax credit`() {
        for (text in listOf(
            "Cipla faces Rs 73 crore GST demand for FY23 ITC claims",
            "Exporters wait for ITC refund",
            "Cipla gets notice on ITC credit reversal",
            "Cipla told to pay back GST ITC",
            "Officers block ITC claims of 200 firms",
            "Govt clears ITC refunds Rs 200 crore to customers of exporters",
            "ITC refunds Rs 200 crore to exporters",
            "ITC refunds of Rs 200 crore stuck",
            "GST: officers allow GST ITC refunds to customers",
        )) {
            tags(if ("Cipla" in text) "CIPLA" else "", text)
        }
        for (text in listOf(
            "ITC claims a lead in snacks",
            "ITC shares fall on GST hike",
            "GST hike hits ITC",
            "GST on cigarettes: ITC shares tumble",
            "ITC credit rating reaffirmed",
            "ITC refunds Rs 200 crore to customers",
            "After recall, ITC refunds customers",
            "Recall: ITC refunds ₹20 crore to buyers",
            "ITC credits farmers for growth",
        )) {
            tags("ITC", text)
        }
    }

    @Test
    fun `foreign firms that share a first word are nobody`() {
        tags("", "Raymond James raises its target on the bank")
        tags("RAYMOND", "Raymond shares gain")
        tags("", "Schneider National buys a trucking firm")
        tags("SCHNEIDER", "Schneider Electric Infrastructure wins order")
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
