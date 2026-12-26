package com.abhinavxt.newsforge.core.filings

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/** One insider-trading disclosure as NSE lists it, before its detail is fetched. */
data class InsiderFiling(
    val symbol: String,
    val company: String,
    val regulation: String,
    val filedAtMillis: Long?,
    /** The XBRL instance: the machine-readable detail. */
    val xmlUrl: String?,
    /** The same disclosure rendered for people. */
    val htmlUrl: String?,
)

/** One person's trade inside a disclosure. */
data class InsiderTrade(
    val symbol: String,
    val company: String,
    val person: String,
    /** "Promoter", "Promoter Group", "Director", "Designated Person"… */
    val category: String,
    /** Null for pledges, gifts and other transfers that are neither. */
    val buy: Boolean?,
    val transaction: String,
    val shares: Long?,
    val valueRupees: Double?,
    val holdingAfterPercent: Double?,
    val mode: String,
    val tradeDate: LocalDate?,
    val filedAtMillis: Long?,
    val link: String?,
) {
    /** Insiders who are close to the company and spend their own money. */
    val promoter: Boolean get() = category.contains("promoter", ignoreCase = true)
}

/** A substantial acquisition or sale under SEBI's takeover code, Regulation 29. */
data class SastDeal(
    val symbol: String,
    val company: String,
    val acquirer: String,
    val acquisition: Boolean,
    val shares: Long?,
    /** Share of the company the acquirer holds after, per cent. */
    val afterPercent: Double?,
    val changePercent: Double?,
    val mode: String,
    val promoter: Boolean,
    val filedAtMillis: Long?,
    val link: String?,
)

/** How much of the promoters' stake is pledged: a forced-selling risk if the price falls. */
data class PledgeReading(
    val company: String,
    val promoterHoldingPercent: Double?,
    /** Pledged shares as a share of the promoters' own, per cent. */
    val pledgedPercent: Double?,
    val asOf: String?,
)

object Insiders {

    private val NSE_TIME: DateTimeFormatter = DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("dd-MMM-yyyy HH:mm[:ss]")
        .toFormatter(Locale.US)

    private val ZONE = java.time.ZoneId.of("Asia/Kolkata")

    /** Bought less sold, in rupees; null when no trade carries both a side and a value. */
    fun net(trades: List<InsiderTrade>): Double? =
        trades.mapNotNull { t -> t.valueRupees?.let { v -> t.buy?.let { if (it) v else -v } } }.takeIf { it.isNotEmpty() }?.sum()

    /** `api/corporates-pit-gg` rows. */
    fun filings(rows: List<Map<String, String?>>): List<InsiderFiling> = rows.mapNotNull { row ->
        val symbol = row["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        InsiderFiling(
            symbol = symbol,
            company = row["companyName"].orEmpty().trim(),
            regulation = row["regulation"].orEmpty().trim(),
            filedAtMillis = time(row["broadcastDateTime"]),
            xmlUrl = row["xmlFileName"]?.trim()?.takeIf { it.startsWith("http") },
            htmlUrl = row["ixbrl"]?.trim()?.takeIf { it.startsWith("http") },
        )
    }.sortedByDescending { it.filedAtMillis ?: 0L }

    /** False for the HTML page NSE's archive can answer with in place of a disclosure. */
    fun isXbrl(text: String): Boolean = "<xbrli:xbrl" in text || "<xbrl" in text

    /**
     * The trades in one PIT disclosure's XBRL instance.
     *
     * Each trade sits in its own context (`Disclosure1`, `Disclosure2`…); the company's own
     * facts are in `MainI`. Read with a pattern rather than an XML parser: the instance is
     * flat, small, and the only structure needed is which context each fact belongs to.
     */
    fun disclosure(xml: String, filing: InsiderFiling): List<InsiderTrade> {
        val facts = HashMap<String, HashMap<String, String>>()
        for (m in FACT.findAll(xml)) {
            facts.getOrPut(m.groupValues[2]) { HashMap() }[m.groupValues[1]] = unescape(m.groupValues[3].trim())
        }
        val main = facts["MainI"].orEmpty()
        return facts.filterKeys { it != "MainI" }
            .filterValues { "NameOfThePerson" in it }
            .toSortedMap()
            .values
            .map { f ->
                val type = f["SecuritiesAcquiredOrDisposedTransactionType"].orEmpty()
                InsiderTrade(
                    symbol = main["Symbol"]?.uppercase(Locale.US) ?: filing.symbol,
                    company = main["NameOfTheCompany"] ?: filing.company,
                    person = f["NameOfThePerson"].orEmpty(),
                    category = f["CategoryOfPerson"].orEmpty(),
                    buy = when {
                        type.equals("Buy", true) || type.contains("acqui", true) -> true
                        type.equals("Sell", true) || type.contains("dispos", true) -> false
                        else -> null
                    },
                    transaction = type,
                    shares = f["SecuritiesAcquiredOrDisposedNumberOfSecurity"]?.toDoubleOrNull()?.toLong(),
                    valueRupees = f["SecuritiesAcquiredOrDisposedValueOfSecurity"]?.toDoubleOrNull(),
                    // XBRL "pure" is a fraction: 0.0086 is 0.86%.
                    holdingAfterPercent = f["SecuritiesHeldPostAcquistionOrDisposalPercentageOfShareholding"]
                        ?.toDoubleOrNull()?.let { it * 100 },
                    mode = f["ModeOfAcquisitionOrDisposal"].orEmpty(),
                    tradeDate = (f["DateOfAllotmentAdviceOrAcquisitionOfSharesOrSaleOfSharesSpecifyToDate"]
                        ?: f["DateOfAllotmentAdviceOrAcquisitionOfSharesOrSaleOfSharesSpecifyFromDate"])
                        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                    filedAtMillis = filing.filedAtMillis,
                    link = filing.htmlUrl,
                )
            }
    }

    /** `api/corporate-sast-reg29` rows. */
    fun sast(rows: List<Map<String, String?>>): List<SastDeal> = rows.mapNotNull { row ->
        val symbol = row["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val acquisition = !row["acqSaleType"].orEmpty().contains("sale", ignoreCase = true)
        val acquirer = row["acquirerName"].orEmpty().trim()
        SastDeal(
            symbol = symbol,
            company = row["company"].orEmpty().trim(),
            acquirer = acquirer,
            acquisition = acquisition,
            shares = num(if (acquisition) row["noOfShareAcq"] else row["noOfShareSale"])?.toLong(),
            afterPercent = num(row["totAftShare"]),
            changePercent = num(if (acquisition) row["totAcqShare"] else row["totSaleShare"]),
            mode = row["acquisitionMode"].orEmpty().trim(),
            // NSE's flag has been wrong (MARUTI, Dec 2026: "Y" where the filing says no); SEBI does not count a mutual fund as a promoter.
            promoter = row["promoterType"]?.trim().equals("Y", ignoreCase = true) && !isMutualFund(acquirer),
            filedAtMillis = time(row["timestamp"] ?: row["sysTime"]),
            link = row["attachement"]?.trim()?.takeIf { it.startsWith("http") },
        )
    }.sortedByDescending { it.filedAtMillis ?: 0L }

    /** A trustee's name can carry the fund's and still be a promoter's, so those keep NSE's flag. */
    private fun isMutualFund(name: String): Boolean = FUND.containsMatchIn(name) && !name.contains("trustee", ignoreCase = true)

    private val FUND = Regex("""\b(mutual\s+fund|mf)\b""", RegexOption.IGNORE_CASE)

    /** `api/corporate-pledgedata` rows; the newest shareholding pattern first. */
    fun pledge(rows: List<Map<String, String?>>): PledgeReading? = rows.firstOrNull()?.let { row ->
        PledgeReading(
            company = row["comName"].orEmpty().trim(),
            promoterHoldingPercent = num(row["percPromoterHolding"]),
            pledgedPercent = num(row["percSharesPledged"]),
            asOf = row["shp"]?.trim(),
        )
    }

    private val FACT = Regex("""<in-bse-co:(\w+)\s+contextRef="([^"]+)"[^>]*>([^<]*)</in-bse-co:\1>""")

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")

    internal fun time(raw: String?): Long? = raw?.trim()?.takeIf(String::isNotEmpty)?.let {
        runCatching { LocalDateTime.parse(it, NSE_TIME).atZone(ZONE).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}
