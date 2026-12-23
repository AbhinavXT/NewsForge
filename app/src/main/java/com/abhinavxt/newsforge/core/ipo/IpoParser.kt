package com.abhinavxt.newsforge.core.ipo

import com.abhinavxt.newsforge.core.feed.Html
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A detail response, already walked out of JSON: the main record and its side lists. */
data class IpoRaw(
    val main: Map<String, String?>,
    val lists: Map<String, List<Map<String, String?>>>,
)

/**
 * Reads investorgain's IPO board and detail records, and NSE's issue lists.
 *
 * Pure: the JSON is walked into string maps in the data layer, so everything here runs in
 * plain unit tests against saved responses. Investorgain mixes HTML into its values (the
 * rupee sign as `&#8377;`, tables for financials), which is read here too.
 */
object IpoParser {

    const val SOURCE_INVESTORGAIN = "investorgain.com"
    const val SOURCE_NSE = "NSE"

    // ---- the board --------------------------------------------------------------------

    /** The GMP board's rows. Rows without an id or a name are dropped. */
    fun board(rows: List<Map<String, String?>>, today: LocalDate): List<IpoListing> = rows.mapNotNull { row ->
        val id = row["~id"]?.trim()?.toIntOrNull() ?: return@mapNotNull null
        val name = row["~ipo_name"]?.let(Html::toPlainText)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val open = iso(row["~Srt_Open"])
        val close = iso(row["~Srt_Close"])
        val listing = iso(row["~Str_Listing"])
        val code = row["~ipo_status1"]?.trim()?.uppercase()
        val price = number(row.entries.firstOrNull { it.key.startsWith("Price") }?.value)
        // `~max_gmp1` is the highest premium the issue has had, not today's; today's is the
        // percentage column applied to the price, rounded to the half-rupee dealers quote in.
        val percent = number(row["~gmp_percent_calc"])
        val peak = number(row["~max_gmp1"])
        val gmp = if (percent != null && price != null) Math.round(percent * price / 100 * 2) / 2.0 else peak
        IpoListing(
            id = id,
            name = name,
            status = statusOf(code, open, close, listing, today),
            board = if (row["~IPO_Category"].equals("SME", ignoreCase = true) ||
                row["~ipo_category1"].equals("SME", ignoreCase = true)
            ) IpoBoard.SME else IpoBoard.MAINBOARD,
            price = price,
            gmp = gmp,
            gmpPercent = percent ?: if (price != null && gmp != null && price > 0) gmp / price * 100 else null,
            peakGmp = peak,
            sizeCrore = number(row["IPO Size"]),
            lot = number(row["Lot"])?.toInt(),
            pe = number(row["~P/E"]),
            subscribed = number(row["Sub"]),
            open = open,
            close = close,
            allotment = iso(row["~Srt_BoA_Dt"]),
            listing = listing,
            listedAbove = when (code) {
                "LP" -> true
                "LN" -> false
                else -> null
            },
            anchorDone = row["Anchor"]?.let { a ->
                when {
                    a.contains('✅') -> true
                    a.contains('❌') -> false
                    else -> null
                }
            },
            rating = row.entries.firstOrNull { it.key.contains("Rating") }?.value
                ?.let { Regex("&#128293;|\uD83D\uDD25").findAll(it).count() },
            source = SOURCE_INVESTORGAIN,
        )
    }

    /**
     * The site's status code, checked against the dates: the board can lag a day, and an
     * issue whose last day is today is closing whatever the code says.
     */
    internal fun statusOf(
        code: String?,
        open: LocalDate?,
        close: LocalDate?,
        listing: LocalDate?,
        today: LocalDate,
    ): IpoStatus {
        val byCode = when (code) {
            "U" -> IpoStatus.UPCOMING
            "O" -> IpoStatus.OPEN
            "CT" -> IpoStatus.CLOSING_TODAY
            "C" -> IpoStatus.CLOSED
            "LP", "LN", "L" -> IpoStatus.LISTED
            else -> null
        }
        val byDate = when {
            listing != null && !today.isBefore(listing) -> IpoStatus.LISTED
            close != null && today.isAfter(close) -> IpoStatus.CLOSED
            close != null && today == close -> IpoStatus.CLOSING_TODAY
            open != null && !today.isBefore(open) -> IpoStatus.OPEN
            open != null -> IpoStatus.UPCOMING
            else -> null
        }
        // Dates move forward with time; a code that is behind them is stale.
        return when {
            byCode == null -> byDate ?: IpoStatus.UPCOMING
            byDate == null -> byCode
            byDate.ordinal > byCode.ordinal -> byDate
            else -> byCode
        }
    }

    // ---- NSE --------------------------------------------------------------------------

    /**
     * NSE's current or upcoming issues, as board rows without a grey-market price.
     *
     * Used when investorgain cannot be reached. NSE rows have no id of their own; a
     * stable negative one from the symbol keeps them apart from investorgain's.
     */
    fun nseIssues(rows: List<Map<String, String?>>, today: LocalDate): List<IpoListing> = rows.mapNotNull { row ->
        val name = row["companyName"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val symbol = row["symbol"]?.trim()?.takeIf { it.isNotEmpty() }
        val open = nseDate(row["issueStartDate"])
        val close = nseDate(row["issueEndDate"])
        val sme = row["series"].equals("SME", ignoreCase = true) || row["segment"].equals("SME", ignoreCase = true)
        val band = row["issuePrice"].orEmpty()
        val prices = NUMBER.findAll(band.replace(",", "")).mapNotNull { it.value.toDoubleOrNull() }.toList()
        IpoListing(
            id = -((symbol ?: name).hashCode() and 0x7fffffff) - 1,
            name = shortName(name),
            status = statusOf(null, open, close, null, today),
            board = if (sme) IpoBoard.SME else IpoBoard.MAINBOARD,
            price = prices.maxOrNull(),
            gmp = null,
            gmpPercent = null,
            sizeCrore = null,
            lot = null,
            pe = null,
            subscribed = number(row["noOfTime"]),
            open = open,
            close = close,
            allotment = null,
            listing = null,
            symbol = symbol,
            source = SOURCE_NSE,
        )
    }

    /** NSE's bid book for one issue. Its first row repeats the column names and is dropped. */
    fun bidBook(rows: List<Map<String, String?>>): List<BidBookRow> = rows.mapNotNull { row ->
        val serial = row["srNo"]?.trim().orEmpty()
        val category = row["category"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        if (serial.isEmpty() || !serial.first().isDigit()) return@mapNotNull null
        BidBookRow(
            serial = serial,
            category = category,
            offered = number(row["noOfShareOffered"])?.toLong(),
            bid = number(row["noOfSharesBid"])?.toLong(),
            times = number(row["noOfTotalMeant"]),
        )
    }

    // ---- the detail record ------------------------------------------------------------

    fun detail(raw: IpoRaw): IpoDetail? {
        val m = raw.main
        val id = m["id"]?.toIntOrNull() ?: m["ig_ipo_id"]?.toIntOrNull() ?: return null
        val name = text(m["company_short_name"]) ?: text(m["gmp_company_name"]) ?: return null
        val financialHtml = m["financial"].orEmpty()
        val gmp = raw.lists["gmpData"].orEmpty()
        val slug = m["urlrewrite_folder_name"]?.trim()?.takeIf { it.isNotEmpty() }
        return IpoDetail(
            id = id,
            name = name,
            legalName = text(m["company_name"]) ?: name,
            statusText = text(m["ipo_status"]),
            board = if (m["ipo_category_desc"].orEmpty().contains("SME", ignoreCase = true) ||
                m["ipo_listing_at"].orEmpty().contains("SME", ignoreCase = true)
            ) IpoBoard.SME else IpoBoard.MAINBOARD,
            sector = text(m["company_sector"]) ?: text(m["sector"]),
            city = text(m["city_name"]) ?: text(m["city"]),
            state = text(m["state"]),
            incorporated = text(m["company_incorporation"]),
            about = paragraphs(m["about_company"]),
            description = paragraphs(m["company_desc"]),
            summary = paragraphs(m["ipo_detail"]),
            priceLow = number(m["issue_price_lower"]),
            priceHigh = number(m["issue_price_upper"]) ?: number(m["max_price_to_display"]),
            finalPrice = number(m["issue_price_final"]),
            faceValue = number(m["face_value"]),
            lotSize = number(m["market_lot_size"])?.toInt() ?: number(m["minimum_order_quantity"])?.toInt(),
            minAmount = number(m["min_order_amount"]),
            retailMax = text(m["max_retail_qty"]),
            smallHniMin = text(m["min_hni_qty"]),
            bigHniMin = text(m["min_bhni_qty"]),
            smallHniMinAmount = number(m["min_hni_amt"]),
            bigHniMinAmount = number(m["min_bhni_amt"]),
            sizeCrore = crore(m["ttl_issue_size_in_amt"]) ?: crore(m["issue_size_in_amt"]) ?: number(m["issue_size"]),
            freshCrore = crore(m["ttl_issue_size_fresh_in_amt"]) ?: crore(m["issue_size_fresh_in_amt"]),
            ofsCrore = crore(m["ttl_issue_size_ofs_in_amt"]) ?: crore(m["issue_size_ofs_in_amt"]),
            sharesOffered = number(m["ttl_issue_size_in_shares"])?.toLong() ?: number(m["issue_size_in_shares"])?.toLong(),
            method = text(m["issue_process_type_desc"]),
            listingAt = text(m["ipo_listing_at"]),
            symbol = (text(m["nse_script_symbol"]) ?: text(m["nse_symbol"]))?.uppercase(),
            bseCode = text(m["bse_script_code"]) ?: text(m["bse_scripcode"]),
            isin = text(m["isin"]),
            listingPrice = number(m["listing_price"]),
            dates = IpoDates(
                anchor = iso(m["timetable_anchor_bid_dt"]),
                open = iso(m["issue_open_date"]) ?: iso(m["issue_open_dt_json"]),
                close = iso(m["issue_extend_close_date"]) ?: iso(m["issue_close_date"]) ?: iso(m["issue_end_dt_json"]),
                allotment = iso(m["timetable_boa_dt"]),
                refund = iso(m["timetable_refunds_dt"]),
                demat = iso(m["timetable_share_credit_dt"]),
                listing = iso(m["ipo_listing_date"]) ?: ordinalDate(m["timetable_listing_dt"]) ?: iso(m["timetable_listing_dt"]),
                anchorLockIn30 = iso(m["timetable_anchor_lockin_end_dt_1"]),
                anchorLockIn90 = iso(m["timetable_anchor_lockin_end_dt_2"]),
            ),
            reservation = reservation(m),
            promoterPre = number(m["promoter_shareholding_pre_issue"]),
            promoterPost = number(m["promoter_shareholding_post_issue"]),
            promoters = Html.toPlainText(m["promoters"]).split(Regex(""",\s*|\s+and\s+"""))
                .map { it.trim().trimEnd('.') }.filter { it.length > 1 },
            marketCapCrore = number(m["market_cap"]),
            pePre = number(m["pe_ratio"]),
            pePost = number(m["post_pe_ratio"]),
            kpis = Kpis(
                asOf = iso(m["kpi_as_of_date"]),
                roe = number(m["kpi_roe"]),
                roce = number(m["kpi_roce"]),
                debtEquity = number(m["kpi_debt_equity"]),
                ronw = number(m["kpi_ronw"]),
                patMargin = number(m["kpi_pat_margin"]),
                ebitdaMargin = number(m["kpi_ebitda"]),
                priceToBook = number(m["price_to_book_value"]),
                epsPre = number(m["kpi_eps"]),
                epsPost = number(m["kpi_eps_post"]),
                navPerShare = number(m["nav"]),
            ),
            financials = financials(financialHtml),
            objects = objects(m["issue_objects"].orEmpty()),
            peers = HtmlTables.byId(m["peer_analysis"].orEmpty(), "analysisTable")
                ?.let { t -> t.copy(rows = t.rows.filter { r -> r.firstOrNull()?.isNotBlank() == true }) }
                ?.takeUnless { it.isEmpty() },
            anchors = HtmlTables.byId(m["anchor_investor_detail"].orEmpty(), "AnchorTable")?.takeUnless { it.isEmpty() },
            anchorNote = Regex("<p>(.*?)</p>", RegexOption.DOT_MATCHES_ALL).find(m["anchor_investor_detail"].orEmpty())
                ?.groupValues?.get(1)?.let(Html::toPlainText)?.takeIf { it.isNotBlank() },
            leadManagers = raw.lists["ipoLeadManagersList"].orEmpty().mapNotNull { text(it["comp_name"]) },
            registrar = raw.lists["registrarInfo"].orEmpty().firstNotNullOfOrNull { text(it["registrar_name"]) },
            registrarEmail = text(m["registrar_email"]),
            reviews = raw.lists["ipoRecommendationData"].orEmpty().mapNotNull { r ->
                val who = text(r["reviewer_name"]) ?: return@mapNotNull null
                val what = text(r["recommendation"]) ?: return@mapNotNull null
                Review(who, what, link(r["reviewer_link"]))
            },
            gmpHistory = gmp.mapNotNull { r ->
                val date = dmy(r["gmp_date"]) ?: return@mapNotNull null
                val value = number(r["gmp"]) ?: return@mapNotNull null
                GmpPoint(date, value, number(r["estimated_listing_price"]), text(r["sub2"]), number(r["total"]))
            }.distinctBy { it.date }.sortedBy { it.date },
            gmpTrendNote = gmp.firstOrNull()?.get("gmp_compare_desc")?.let(Html::toPlainText)?.takeIf { it.isNotBlank() },
            // Seq 1 is the first snapshot of the issue.
            subscription = raw.lists["ipoBiddingData"].orEmpty()
                .sortedBy { it["Seq"]?.toIntOrNull() ?: Int.MAX_VALUE }
                .map { r ->
                fun cat(key: String, offered: String): Double? =
                    number(r[key]).takeUnless { (number(r[offered]) ?: 1.0) == 0.0 }
                SubscriptionDay(
                    at = text(r["bid_date"]).orEmpty(),
                    qib = cat("qib", "qib_offered"),
                    nii = cat("nii", "nii_offered"),
                    bigNii = cat("nii_big", "nii_offered_big"),
                    smallNii = cat("nii_small", "nii_offered_small"),
                    retail = cat("rii", "rii_offered"),
                    employee = cat("emp", "emp_offered"),
                    shareholder = cat("shareholder", "shareholder_offered"),
                    total = number(r["total"]),
                    bidAmountCrore = number(r["total_bid_amt"]),
                )
            },
            drhp = link(m["prospectus_drhp"]),
            rhp = link(m["prospectus_rhp"]) ?: link(m["final_prospectus"]),
            anchorList = link(m["anchor_investor_url"]),
            website = link(m["website"]),
            email = text(m["email"]),
            phone = text(m["phone"]),
            address = listOfNotNull(
                text(m["address_1"]), text(m["address_2"]), text(m["address_3"]),
                text(m["city_name"]), text(m["state"]), text(m["pin_code"]),
            ).joinToString(", ").takeIf { it.isNotEmpty() },
            pageUrl = "https://www.investorgain.com/ipo/" + (slug ?: "ipo") + "/$id/",
            updated = text(m["last_updated"]),
        )
    }

    private fun reservation(m: Map<String, String?>): List<Reservation> = listOf(
        "Anchor investors" to "shares_offered_anchor_investor",
        "QIB (ex. anchor)" to "shares_offered_qib_ex_anchor",
        "NII (HNI)" to "shares_offered_nii",
        "  bNII (above ₹10 L)" to "shares_offered_big_nii",
        "  sNII (₹2–10 L)" to "shares_offered_small_nii",
        "Retail" to "shares_offered_rii",
        "Employees" to "shares_offered_emp",
        "Shareholders" to "shares_offered_shareholders",
        "Market maker" to "shares_offered_market_maker",
        "Others" to "shares_offered_others",
    ).mapNotNull { (label, key) ->
        number(m[key])?.toLong()?.takeIf { it > 0 }?.let { Reservation(label, it) }
    }

    internal fun financials(html: String): Financials? {
        val table = HtmlTables.first(html) ?: return null
        if (table.headers.size < 2) return null
        val periods = table.headers.drop(1)
        val rows = table.rows.mapNotNull { cells ->
            val label = cells.firstOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            label to cells.drop(1).map(::number)
        }.filter { (_, values) -> values.any { it != null } }
        if (rows.isEmpty()) return null
        val note = Regex("<p>(.*?)</p>", RegexOption.DOT_MATCHES_ALL).find(html)
            ?.groupValues?.get(1)?.let(Html::toPlainText)?.takeIf { it.isNotBlank() }
        return Financials(periods, rows, note)
    }

    internal fun objects(html: String): List<IssueObject> {
        val table = HtmlTables.first(html) ?: return emptyList()
        return table.rows.mapNotNull { cells ->
            if (cells.size < 2) return@mapNotNull null
            // # | object | amount; the total row has an empty number cell.
            val text = cells[1].takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (cells[0].isBlank() && text.equals("Total", ignoreCase = true)) return@mapNotNull null
            IssueObject(text, cells.getOrNull(2)?.let(::number))
        }
    }

    // ---- small readers ----------------------------------------------------------------

    private val NUMBER = Regex("""-?\d+(?:\.\d+)?""")
    private val ISO = Regex("""^(\d{4})-(\d{2})-(\d{2})""")
    private val ORDINAL = Regex("""(\d{1,2})(?:st|nd|rd|th)?\s+([A-Za-z]{3})[a-z]*\s+(\d{4})""")
    private val DMY = Regex("""^(\d{1,2})-(\d{1,2})-(\d{4})$""")
    private val NSE_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH)

    /** The first number in a value, after entities, commas and units are dropped. */
    internal fun number(value: String?): Double? {
        if (value.isNullOrBlank()) return null
        val plain = Html.toPlainText(value).replace(",", "")
        return NUMBER.find(plain)?.value?.toDoubleOrNull()
    }

    /** Rupees as sent ("3999999988.00") to crore. */
    private fun crore(value: String?): Double? = number(value)?.takeIf { it > 0 }?.let { it / 1e7 }

    private fun text(value: String?): String? =
        value?.let(Html::toPlainText)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    private fun link(value: String?): String? =
        value?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

    /** HTML prose to text that keeps its paragraph breaks. */
    internal fun paragraphs(html: String?): String {
        if (html.isNullOrBlank()) return ""
        val broken = html
            .replace(Regex("(?i)</p>|<br\\s*/?>|</li>|</h\\d>"), "\n")
            .replace(Regex("(?i)<li[^>]*>"), "\n• ")
        return broken.split('\n').map { Html.toPlainText(it) }.filter { it.isNotBlank() }.joinToString("\n")
    }

    internal fun iso(value: String?): LocalDate? {
        val m = value?.trim()?.let(ISO::find) ?: return null
        return runCatching {
            LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }.getOrNull()
    }

    /** "30th Dec 2026". */
    internal fun ordinalDate(value: String?): LocalDate? {
        val m = value?.let(ORDINAL::find) ?: return null
        return runCatching {
            LocalDate.parse("${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}", NSE_DATE)
        }.getOrNull()
    }

    /** "23-12-2026". */
    private fun dmy(value: String?): LocalDate? {
        val m = value?.trim()?.let(DMY::find) ?: return null
        return runCatching {
            LocalDate.of(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt())
        }.getOrNull()
    }

    /** "21-Dec-2026", any case. */
    private fun nseDate(value: String?): LocalDate? {
        val v = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val normal = v.split('-').mapIndexed { i, part ->
            if (i == 1) part.lowercase().replaceFirstChar { it.uppercase() } else part
        }.joinToString("-")
        return runCatching { LocalDate.parse(normal, NSE_DATE) }.getOrNull()
    }

    /** "Eco Fuel Systems (India) Limited" → "Eco Fuel Systems (India)". */
    internal fun shortName(name: String): String =
        name.replace(Regex("""(?i)\s+(ltd|limited)\.?\s*$"""), "").trim()
}

/** Just enough HTML table reading for the site's financial, object and peer tables. */
internal object HtmlTables {

    private val TABLE = Regex("""<table\b[^>]*>(.*?)</table>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val ROW = Regex("""<tr\b[^>]*>(.*?)</tr>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val CELL = Regex("""<(t[hd])\b[^>]*>(.*?)</t[hd]>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun first(html: String): TextTable? = TABLE.find(html)?.groupValues?.get(1)?.let(::read)

    fun byId(html: String, id: String): TextTable? {
        val open = Regex("""<table\b[^>]*\bid\s*=\s*['"]${Regex.escape(id)}['"][^>]*>""", RegexOption.IGNORE_CASE).find(html)
            ?: return null
        val end = html.indexOf("</table>", open.range.last, ignoreCase = true).takeIf { it > 0 } ?: return null
        return read(html.substring(open.range.last + 1, end))
    }

    private fun read(body: String): TextTable {
        var headers = emptyList<String>()
        val rows = ArrayList<List<String>>()
        for (row in ROW.findAll(body)) {
            val cells = CELL.findAll(row.groupValues[1]).toList()
            if (cells.isEmpty()) continue
            val texts = cells.map { Html.toPlainText(it.groupValues[2]) }
            if (headers.isEmpty() && rows.isEmpty() && cells.all { it.groupValues[1].equals("th", ignoreCase = true) }) {
                headers = texts
            } else {
                rows += texts
            }
        }
        return TextTable(headers, rows)
    }
}
