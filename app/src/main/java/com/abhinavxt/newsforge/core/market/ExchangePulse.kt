package com.abhinavxt.newsforge.core.market

import java.util.Locale

/**
 * The exchange's own read on the whole market, from the calls NSE's home page makes.
 *
 * Everything here is parsed from the string maps `NseJson` produces, so the judgement
 * stays testable without Android's `org.json`. Nested objects arrive flattened with
 * dotted keys (`data.snapshotCapitalMarket.advances`).
 */
data class ExchangePulse(
    val stats: MarketStats? = null,
    val indices: List<HeadlineIndex> = emptyList(),
    val activeOptions: ActiveOptions? = null,
    val turnover: List<SegmentTurnover> = emptyList(),
    val ipo: IpoTally? = null,
    /** The exchange's ranked lists, only those that came back with rows. */
    val movers: Map<SnapshotList, List<SnapshotMover>> = emptyMap(),
    val moversStampedAt: String? = null,
    val atMillis: Long = 0L,
)

/** Breadth across every listed stock, not only an index. */
data class MarketStats(
    val advances: Int,
    val declines: Int,
    val unchanged: Int,
    val total: Int,
    val yearHighs: Int?,
    val yearLows: Int?,
    val upperCircuits: Int?,
    val lowerCircuits: Int?,
    /** Total market value, lakh crore rupees. */
    val marketCapLakhCrore: Double?,
    /** Total market value, trillion US dollars. */
    val marketCapTrillionUsd: Double?,
    val asOf: String?,
)

/** One of the headline indices, with the exchange's indicative close where it has one. */
data class HeadlineIndex(
    val name: String,
    val last: Double,
    val changePercent: Double?,
    val open: Double?,
    val high: Double?,
    val low: Double?,
    val yearHigh: Double?,
    val yearLow: Double?,
    val stampedAt: String?,
) {
    /** How far below the 52-week high, in per cent; null without one. */
    val offYearHighPercent: Double?
        get() = yearHigh?.takeIf { it > 0 }?.let { (it - last) / it * 100.0 }
}

data class ActiveOption(
    val contract: String,
    val symbol: String,
    val lastPrice: Double,
    val changePercent: Double?,
)

/** The most traded option contracts: where the day's bets are being placed. */
data class ActiveOptions(
    val calls: List<ActiveOption>,
    val puts: List<ActiveOption>,
    val byOpenInterest: List<ActiveOption>,
    val asOf: String?,
)

data class SegmentTurnover(
    val segment: String,
    val valueRupees: Double,
    val volume: Long,
    val openInterest: Double?,
    val trades: Long?,
    val updatedOn: String?,
)

data class IpoTally(
    val total: Int,
    val tradingAboveIssue: Int,
    val tradingBelowIssue: Int,
    val listedAtPremium: Int,
    val listedAtDiscount: Int,
)

/** The exchange's ranked lists; [code] is the `type` NSE's snapshot call takes. */
enum class SnapshotList(val code: String, val key: String, val label: String) {
    GAINERS("G", "topGainers", "Gainers"),
    LOSERS("L", "topLoosers", "Losers"),
    MOST_VALUE("MAVA", "mostActiveValue", "Most traded"),
    VOLUME_SPURTS("VS", "volumeSpurtsValue", "Volume spurts"),
}

data class SnapshotMover(
    val symbol: String,
    val last: Double,
    val changePercent: Double?,
    val valueRupees: Double?,
    val volume: Long?,
    /** An upcoming or recent corporate action, e.g. "BONUS 1:1 (ex 30-Nov-2026)". */
    val corporateAction: String?,
)

/** What the quote page knows about a listing beyond its price. */
data class SymbolMeta(
    val symbol: String,
    val companyName: String?,
    val isin: String?,
    val inFno: Boolean,
    val lendable: Boolean,
    val suspended: Boolean,
    val delisted: Boolean,
    val etf: Boolean,
)

object ExchangePulseParser {

    /** `getMarketStatistics`, flattened. */
    fun stats(flat: Map<String, String?>): MarketStats? {
        val advances = flat.int("data.snapshotCapitalMarket.advances") ?: return null
        val declines = flat.int("data.snapshotCapitalMarket.declines") ?: return null
        val unchanged = flat.int("data.snapshotCapitalMarket.unchange") ?: 0
        return MarketStats(
            advances = advances,
            declines = declines,
            unchanged = unchanged,
            total = flat.int("data.snapshotCapitalMarket.total") ?: (advances + declines + unchanged),
            yearHighs = flat.int("data.fiftyTwoWeek.high"),
            yearLows = flat.int("data.fiftyTwoWeek.low"),
            upperCircuits = flat.int("data.circuit.upper"),
            lowerCircuits = flat.int("data.circuit.lower"),
            marketCapLakhCrore = flat.num("data.tlMKtCapLacCr"),
            marketCapTrillionUsd = flat.num("data.tlMKtCapTri"),
            asOf = flat["data.asOnDate"]?.takeIf { it.isNotBlank() } ?: flat["data.timestamp"],
        )
    }

    /** `getIndexData&type=All` rows. */
    fun indices(rows: List<Map<String, String?>>): List<HeadlineIndex> = rows.mapNotNull { row ->
        val name = row["indexName"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val last = row.num("last") ?: return@mapNotNull null
        HeadlineIndex(
            name = name,
            last = last,
            changePercent = row.num("percChange"),
            open = row.num("open"),
            high = row.num("high"),
            low = row.num("low"),
            yearHigh = row.num("yearHigh")?.takeIf { it > 0 },
            yearLow = row.num("yearLow")?.takeIf { it > 0 },
            stampedAt = row["timeVal"],
        )
    }

    /** `getActiveContracts`: three arrays and a stamp. */
    fun activeOptions(lists: Map<String, List<Map<String, String?>>>, asOf: String?): ActiveOptions? {
        fun parse(key: String) = lists[key].orEmpty().mapNotNull { row ->
            val contract = row["contract"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val price = row.num("lastPrice") ?: return@mapNotNull null
            ActiveOption(contract, row["symbol"].orEmpty(), price, row.num("perChange"))
        }
        val out = ActiveOptions(parse("mostActiveCall"), parse("mostActivePut"), parse("mostActiveContractbyOI"), asOf)
        return out.takeIf { it.calls.isNotEmpty() || it.puts.isNotEmpty() || it.byOpenInterest.isNotEmpty() }
    }

    /** `getMarketTurnover` rows. */
    fun turnover(rows: List<Map<String, String?>>): List<SegmentTurnover> = rows.mapNotNull { row ->
        val segment = row["segment"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        SegmentTurnover(
            segment = segment,
            valueRupees = row.num("totalValue") ?: return@mapNotNull null,
            volume = row.num("totalVolume")?.toLong() ?: 0L,
            openInterest = row.num("totalOI")?.takeIf { it > 0 },
            trades = row.num("totalTrade")?.toLong(),
            updatedOn = row["updatedOn"],
        )
    }

    /** `getIpoTracker`'s one row; main-board issues only. */
    fun ipo(row: Map<String, String?>?): IpoTally? {
        row ?: return null
        val total = row.int("total_IPO") ?: return null
        return IpoTally(
            total = total,
            tradingAboveIssue = row.int("gainer_IPO") ?: 0,
            tradingBelowIssue = row.int("loser_IPO") ?: 0,
            listedAtPremium = row.int("gainer_IPO_LISTING") ?: 0,
            listedAtDiscount = row.int("loser_IPO_LISTING") ?: 0,
        )
    }

    /** One `getMarketSnapshot` list. */
    fun movers(rows: List<Map<String, String?>>): List<SnapshotMover> = rows.mapNotNull { row ->
        val symbol = row["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val last = row.num("lastPrice") ?: return@mapNotNull null
        val change = row.num("pchange") ?: row.num("pChange") ?: row.num("previousClose")?.takeIf { it > 0 }?.let {
            (last - it) / it * 100.0
        }
        val action = row["caPurpose"]?.trim()?.takeIf { it.isNotEmpty() && it != "null" && it != "-" }?.let { purpose ->
            val ex = row["caExDt"]?.trim()?.takeIf { it.isNotEmpty() && it != "null" && it != "-" }
            if (ex != null) "$purpose (ex $ex)" else purpose
        }
        SnapshotMover(
            symbol = symbol,
            last = last,
            changePercent = change,
            valueRupees = row.num("totalTradedValue"),
            volume = row.num("totalTradedVolume")?.toLong(),
            corporateAction = action,
        )
    }

    /** `GetQuoteApi getMetaData`'s top-level scalars. */
    fun symbolMeta(meta: Map<String, String?>): SymbolMeta? {
        val symbol = meta["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        fun flag(key: String) = meta[key]?.trim()?.equals("true", ignoreCase = true) == true
        return SymbolMeta(
            symbol = symbol,
            companyName = meta["companyName"]?.trim()?.takeIf { it.isNotEmpty() },
            isin = meta["isin"]?.trim()?.takeIf { it.isNotEmpty() },
            inFno = flag("isFNOSec"),
            lendable = flag("isSLBSec"),
            suspended = flag("isSuspended"),
            delisted = flag("isDelisted"),
            etf = flag("isETFSec"),
        )
    }

    private fun Map<String, String?>.num(key: String): Double? =
        this[key]?.replace(",", "")?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun Map<String, String?>.int(key: String): Int? = num(key)?.toInt()
}
