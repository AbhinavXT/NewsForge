package com.abhinavxt.newsforge.core.quote

/** One strike of an option chain, calls and puts side by side. */
data class OptionStrike(
    val strike: Double,
    val callOi: Double,
    val callOiChange: Double,
    val putOi: Double,
    val putOiChange: Double,
)

/**
 * What the index option chain says about positioning, for the nearest expiry.
 *
 * The derivatives half of OpenBB's coverage, reduced to the numbers an Indian index trader
 * reads off a chain: the put/call ratio of open interest, max pain (the strike where
 * option buyers as a whole lose the most at expiry), and the strikes carrying the most
 * call and put open interest — the levels writers have the most money on not being
 * crossed.
 */
data class OptionChainSummary(
    val symbol: String,
    val expiry: String,
    val underlying: Double?,
    val putCallRatio: Double?,
    val maxPain: Double?,
    /** Highest call OI first: resistance as option writers see it. */
    val callWalls: List<OptionStrike>,
    /** Highest put OI first: support. */
    val putWalls: List<OptionStrike>,
    val fetchedAtMillis: Long,
)

object OptionChains {

    const val WALLS = 3

    /**
     * Flattened rows: `strikePrice`, `expiryDate`, and `CE.openInterest`,
     * `CE.changeinOpenInterest`, `PE.openInterest`, `PE.changeinOpenInterest` as NSE names
     * them, with the leg prefixed.
     *
     * @param expiry the expiry to summarise; the nearest one present when null.
     */
    fun summarise(
        symbol: String,
        rows: List<Map<String, String?>>,
        underlying: Double?,
        fetchedAtMillis: Long,
        expiry: String? = null,
    ): OptionChainSummary? {
        val wanted = expiry ?: rows.mapNotNull { it["expiryDate"]?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
            .minByOrNull { parseExpiry(it) ?: Long.MAX_VALUE }
        val strikes = rows
            .filter { wanted == null || it["expiryDate"]?.trim() == wanted }
            .mapNotNull { row ->
                val strike = num(row["strikePrice"]) ?: return@mapNotNull null
                OptionStrike(
                    strike = strike,
                    callOi = num(row["CE.openInterest"]) ?: 0.0,
                    callOiChange = num(row["CE.changeinOpenInterest"]) ?: 0.0,
                    putOi = num(row["PE.openInterest"]) ?: 0.0,
                    putOiChange = num(row["PE.changeinOpenInterest"]) ?: 0.0,
                )
            }
            .groupBy { it.strike }
            .map { (strike, legs) ->
                OptionStrike(
                    strike,
                    legs.sumOf { it.callOi },
                    legs.sumOf { it.callOiChange },
                    legs.sumOf { it.putOi },
                    legs.sumOf { it.putOiChange },
                )
            }
            .sortedBy { it.strike }
        if (strikes.isEmpty()) return null

        val calls = strikes.sumOf { it.callOi }
        val puts = strikes.sumOf { it.putOi }
        return OptionChainSummary(
            symbol = symbol,
            expiry = wanted.orEmpty(),
            underlying = underlying,
            putCallRatio = if (calls > 0.0) puts / calls else null,
            maxPain = maxPain(strikes),
            callWalls = strikes.filter { it.callOi > 0 }.sortedByDescending { it.callOi }.take(WALLS),
            putWalls = strikes.filter { it.putOi > 0 }.sortedByDescending { it.putOi }.take(WALLS),
            fetchedAtMillis = fetchedAtMillis,
        )
    }

    /** The settlement price that leaves the least intrinsic value across all open options. */
    fun maxPain(strikes: List<OptionStrike>): Double? {
        if (strikes.isEmpty()) return null
        return strikes.minByOrNull { settle ->
            strikes.sumOf { s ->
                val callValue = maxOf(0.0, settle.strike - s.strike) * s.callOi
                val putValue = maxOf(0.0, s.strike - settle.strike) * s.putOi
                callValue + putValue
            }
        }?.strike
    }

    private val EXPIRY_FORMAT = java.time.format.DateTimeFormatter.ofPattern("dd-MMM-yyyy", java.util.Locale.US)

    /** NSE writes "30-Dec-2026", sometimes with the month in capitals. */
    internal fun parseExpiry(text: String): Long? {
        val parts = text.trim().split('-')
        if (parts.size != 3) return null
        val normal = "${parts[0]}-${parts[1].lowercase().replaceFirstChar(Char::uppercase)}-${parts[2]}"
        return runCatching { java.time.LocalDate.parse(normal, EXPIRY_FORMAT).toEpochDay() }.getOrNull()
    }

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}
