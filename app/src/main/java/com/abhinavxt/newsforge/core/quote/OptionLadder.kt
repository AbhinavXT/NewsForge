package com.abhinavxt.newsforge.core.quote

import kotlin.math.abs

/** One side of one strike: what a call or a put is trading at. */
data class OptionSide(
    val lastPrice: Double?,
    /** Per cent, as NSE quotes it. Zero from NSE means "not computed", and is read as null. */
    val iv: Double?,
    val oi: Double,
    val oiChange: Double,
    val volume: Double,
)

/** One strike of the ladder, calls on the left and puts on the right as a chain is read. */
data class LadderRow(
    val strike: Double,
    val call: OptionSide,
    val put: OptionSide,
)

/**
 * A full option chain for one expiry, strike by strike.
 *
 * [OptionChainSummary] boils a chain down to a few numbers for the scans screen; this keeps
 * every strike, with prices and IV, because the payoff builder has to price legs off it.
 */
data class OptionLadder(
    val symbol: String,
    val expiry: String,
    /** Every expiry the contract has, nearest first. */
    val expiries: List<String>,
    val underlying: Double?,
    val rows: List<LadderRow>,
    val summary: OptionChainSummary?,
    /** Inferred from order-book quantities; null when the book is empty. */
    val lotSize: Int?,
    val fetchedAtMillis: Long,
) {
    /** The strike nearest the underlying. */
    val atmStrike: Double?
        get() {
            val spot = underlying ?: return null
            return rows.minByOrNull { abs(it.strike - spot) }?.strike
        }

    /** [count] strikes either side of the money, the part of a chain anyone reads. */
    fun window(count: Int): List<LadderRow> {
        val atm = atmStrike ?: return rows
        val index = rows.indexOfFirst { it.strike == atm }
        if (index < 0) return rows
        return rows.subList(maxOf(0, index - count), minOf(rows.size, index + count + 1))
    }
}

object OptionLadders {

    /** Indices take `type=Indices` on NSE's chain call; everything else is a stock. */
    val INDICES = setOf("NIFTY", "BANKNIFTY", "FINNIFTY", "MIDCPNIFTY", "NIFTYNXT50")

    /**
     * @param rows flattened as [com.abhinavxt.newsforge.data.net.NseJson.optionChain] gives
     *   them: `strikePrice`, `expiryDate`, then each leg's fields prefixed `CE.` or `PE.`.
     * @param expiry the expiry to keep; the nearest one in [rows] when null.
     */
    fun from(
        symbol: String,
        rows: List<Map<String, String?>>,
        underlying: Double?,
        expiries: List<String>,
        fetchedAtMillis: Long,
        expiry: String? = null,
    ): OptionLadder? {
        val present = rows.mapNotNull { it["expiryDate"]?.trim()?.takeIf(String::isNotEmpty) }.distinct()
        val wanted = expiry?.takeIf { e -> present.isEmpty() || present.any { it == e } }
            ?: present.minByOrNull { OptionChains.parseExpiry(it) ?: Long.MAX_VALUE }
        val kept = rows.filter { wanted == null || it["expiryDate"]?.trim() == wanted }
        val ladder = kept.mapNotNull { row ->
            val strike = num(row["strikePrice"]) ?: return@mapNotNull null
            LadderRow(strike, side(row, "CE"), side(row, "PE"))
        }
            .groupBy { it.strike }
            .map { (_, same) -> same.first() }
            .sortedBy { it.strike }
        if (ladder.isEmpty()) return null
        val allExpiries = (expiries.ifEmpty { present })
            .distinct()
            .sortedBy { OptionChains.parseExpiry(it) ?: Long.MAX_VALUE }
        return OptionLadder(
            symbol = symbol,
            expiry = wanted.orEmpty(),
            expiries = allExpiries,
            underlying = underlying,
            rows = ladder,
            summary = OptionChains.summarise(symbol, kept, underlying, fetchedAtMillis, wanted),
            lotSize = inferLot(kept),
            fetchedAtMillis = fetchedAtMillis,
        )
    }

    /**
     * The lot size, as the greatest common divisor of every order-book quantity.
     *
     * NSE's chain does not carry the lot, but every quantity on the book is a whole number
     * of lots, so their common divisor is the lot unless every order happens to be for an
     * even number of them — on a full chain, that does not happen.
     */
    fun inferLot(rows: List<Map<String, String?>>): Int? {
        var g = 0L
        for (row in rows) for (leg in LEGS) for (key in QUANTITY_KEYS) {
            val q = num(row["$leg.$key"])?.toLong() ?: continue
            if (q > 0) g = gcd(g, q)
        }
        return g.takeIf { it in 1..100_000 }?.toInt()
    }

    private fun side(row: Map<String, String?>, leg: String) = OptionSide(
        lastPrice = num(row["$leg.lastPrice"])?.takeIf { it > 0 },
        iv = num(row["$leg.impliedVolatility"])?.takeIf { it > 0 },
        oi = num(row["$leg.openInterest"]) ?: 0.0,
        oiChange = num(row["$leg.changeinOpenInterest"]) ?: 0.0,
        volume = num(row["$leg.totalTradedVolume"]) ?: 0.0,
    )

    private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private val LEGS = listOf("CE", "PE")
    private val QUANTITY_KEYS = listOf("buyQuantity1", "sellQuantity1", "totalBuyQuantity", "totalSellQuantity")
}
