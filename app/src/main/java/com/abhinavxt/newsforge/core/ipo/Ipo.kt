package com.abhinavxt.newsforge.core.ipo

import java.time.LocalDate

/** Where an issue is in its life. */
enum class IpoStatus(val label: String) {
    UPCOMING("Upcoming"),
    OPEN("Open"),
    CLOSING_TODAY("Closes today"),
    CLOSED("Closed"),
    LISTED("Listed"),
}

/** Main board or the SME platforms, which have bigger lots and thinner trading. */
enum class IpoBoard(val label: String) {
    MAINBOARD("Mainboard"),
    SME("SME"),
}

/**
 * One row of the IPO board: an issue with its grey-market premium and dates.
 *
 * The premium ([gmp]) is the unofficial price dealers quote for the shares before they
 * list. It is hearsay, not an exchange price, and the screens say so.
 */
data class IpoListing(
    val id: Int,
    val name: String,
    val status: IpoStatus,
    val board: IpoBoard,
    /** The top of the price band, or the final price once fixed. */
    val price: Double?,
    val gmp: Double?,
    val gmpPercent: Double?,
    val sizeCrore: Double?,
    val lot: Int?,
    val pe: Double?,
    /** Times subscribed overall; null before bidding opens. */
    val subscribed: Double?,
    val open: LocalDate?,
    val close: LocalDate?,
    val allotment: LocalDate?,
    val listing: LocalDate?,
    /** For a listed issue: whether it listed above its price. */
    val listedAbove: Boolean? = null,
    val anchorDone: Boolean? = null,
    /** The highest premium the issue has been quoted at. */
    val peakGmp: Double? = null,
    /** The site's own 0–5 heat rating, from grey-market demand. */
    val rating: Int? = null,
    val symbol: String? = null,
    /** Where the row came from, for the footnote. */
    val source: String,
) {
    val estimatedListing: Double? get() = if (price != null && gmp != null) price + gmp else null
    val minInvestment: Double? get() = if (price != null && lot != null) price * lot else null
    val gainPerLot: Double? get() = if (gmp != null && lot != null) gmp * lot else null
}

data class IpoDates(
    val anchor: LocalDate? = null,
    val open: LocalDate? = null,
    val close: LocalDate? = null,
    val allotment: LocalDate? = null,
    val refund: LocalDate? = null,
    val demat: LocalDate? = null,
    val listing: LocalDate? = null,
    val anchorLockIn30: LocalDate? = null,
    val anchorLockIn90: LocalDate? = null,
) {
    /** Milestones in order, for a timeline. */
    fun milestones(): List<Pair<String, LocalDate>> = listOfNotNull(
        anchor?.let { "Anchor bids" to it },
        open?.let { "Opens" to it },
        close?.let { "Closes" to it },
        allotment?.let { "Allotment" to it },
        refund?.let { "Refunds" to it },
        demat?.let { "Shares in demat" to it },
        listing?.let { "Listing" to it },
        anchorLockIn30?.let { "Anchor lock-in ends (half)" to it },
        anchorLockIn90?.let { "Anchor lock-in ends (rest)" to it },
    )
}

/** A table lifted from the site's HTML: headers, then rows of cell text. */
data class TextTable(val headers: List<String>, val rows: List<List<String>>) {
    fun isEmpty() = rows.isEmpty()
}

/** Restated financials in ₹ crore, newest period first. */
data class Financials(
    val periods: List<String>,
    val rows: List<Pair<String, List<Double?>>>,
    /** The site's one-line read of the growth. */
    val note: String?,
) {
    fun row(vararg labels: String): List<Double?>? =
        rows.firstOrNull { (label, _) -> labels.any { label.equals(it, ignoreCase = true) } }?.second
}

data class IssueObject(val text: String, val amountCrore: Double?)

data class Reservation(val category: String, val shares: Long)

data class Review(val reviewer: String, val recommendation: String, val link: String?)

data class GmpPoint(
    val date: LocalDate,
    val gmp: Double,
    val estimatedListing: Double?,
    /** "Subject to sauda": the price of a whole application before allotment. */
    val subjectToSauda: String?,
    val subscribed: Double?,
)

/** One snapshot of bids against shares on offer, by category, in times subscribed. */
data class SubscriptionDay(
    val at: String,
    val qib: Double?,
    val nii: Double?,
    val bigNii: Double?,
    val smallNii: Double?,
    val retail: Double?,
    val employee: Double?,
    val shareholder: Double?,
    val total: Double?,
    val bidAmountCrore: Double?,
)

data class Kpis(
    val asOf: LocalDate?,
    val roe: Double?,
    val roce: Double?,
    val debtEquity: Double?,
    val ronw: Double?,
    val patMargin: Double?,
    val ebitdaMargin: Double?,
    val priceToBook: Double?,
    val epsPre: Double?,
    val epsPost: Double?,
    val navPerShare: Double?,
)

/** Everything the detail page knows about one issue. */
data class IpoDetail(
    val id: Int,
    val name: String,
    val legalName: String,
    val statusText: String?,
    val board: IpoBoard,
    val sector: String?,
    val city: String?,
    val state: String?,
    val incorporated: String?,
    val about: String,
    val description: String,
    val summary: String,
    val priceLow: Double?,
    val priceHigh: Double?,
    val finalPrice: Double?,
    val faceValue: Double?,
    val lotSize: Int?,
    val minAmount: Double?,
    val retailMax: String?,
    val smallHniMin: String?,
    val bigHniMin: String?,
    val smallHniMinAmount: Double?,
    val bigHniMinAmount: Double?,
    val sizeCrore: Double?,
    val freshCrore: Double?,
    val ofsCrore: Double?,
    val sharesOffered: Long?,
    val method: String?,
    val listingAt: String?,
    val symbol: String?,
    val bseCode: String?,
    val isin: String?,
    val listingPrice: Double?,
    val dates: IpoDates,
    val reservation: List<Reservation>,
    val promoterPre: Double?,
    val promoterPost: Double?,
    val promoters: List<String>,
    val marketCapCrore: Double?,
    val pePre: Double?,
    val pePost: Double?,
    val kpis: Kpis,
    val financials: Financials?,
    val objects: List<IssueObject>,
    val peers: TextTable?,
    val anchors: TextTable?,
    val anchorNote: String?,
    val leadManagers: List<String>,
    val registrar: String?,
    val registrarEmail: String?,
    val reviews: List<Review>,
    /** Oldest first. */
    val gmpHistory: List<GmpPoint>,
    val gmpTrendNote: String?,
    /** Oldest first. */
    val subscription: List<SubscriptionDay>,
    val drhp: String?,
    val rhp: String?,
    val anchorList: String?,
    val website: String?,
    val email: String?,
    val phone: String?,
    val address: String?,
    val pageUrl: String,
    val updated: String?,
) {
    val price: Double? get() = finalPrice ?: priceHigh
    val latestGmp: GmpPoint? get() = gmpHistory.lastOrNull()
    val gmpPercent: Double? get() {
        val p = price ?: return null
        val g = latestGmp?.gmp ?: return null
        return if (p > 0) g / p * 100 else null
    }
    val latestSubscription: SubscriptionDay? get() = subscription.lastOrNull()
    val listingGainPercent: Double? get() {
        val p = price ?: return null
        val l = listingPrice ?: return null
        return if (p > 0) (l - p) / p * 100 else null
    }
}

/** One category of NSE's own bid book. */
data class BidBookRow(
    val serial: String,
    val category: String,
    val offered: Long?,
    val bid: Long?,
    val times: Double?,
) {
    /** 0 for a main category (1, 2, 3), 1 for a band (2.1), 2 for a breakdown (1(a), 2.1(b)). */
    val depth: Int get() = when {
        serial.contains('(') -> 2
        serial.contains('.') -> 1
        else -> 0
    }
}
