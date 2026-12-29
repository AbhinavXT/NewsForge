package com.abhinavxt.newsforge.core.tag

/**
 * Shares NSE has renamed. Old symbol to the one that trades now, for whatever decodes a symbol
 * stored before the change. No new symbol is also an old one, so mapping twice changes nothing.
 */
object SymbolRenames {

    val OLD_TO_NEW: Map<String, String> = mapOf(
        "ZOMATO" to "ETERNAL",
        "LTIM" to "LTM",
        // Tata Motors split. The old share goes on as the passenger company (same listing and
        // ISIN); the commercial one, TMCV, is a new listing and is nobody's rename.
        "TATAMOTORS" to "TMPV",
    )

    fun current(symbol: String): String = OLD_TO_NEW[symbol] ?: symbol

    /** A list that held both names of a share holds it once afterwards. */
    fun current(symbols: List<String>): List<String> = symbols.map(::current).distinct()
}
