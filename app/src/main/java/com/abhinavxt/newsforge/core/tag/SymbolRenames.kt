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

    fun isOld(symbol: String): Boolean = symbol in OLD_TO_NEW

    /**
     * [rows] read from storage, each with whether it was stored under an old symbol. Where the
     * share's new name already has a row for the same [key], the old one is left out; everything
     * else stays, in its order.
     */
    fun <T> unshadowed(rows: List<Pair<Boolean, T>>, key: (T) -> Any?): List<T> {
        val stored = rows.filterNot { it.first }.mapTo(HashSet()) { key(it.second) }
        return rows.filterNot { it.first && key(it.second) in stored }.map { it.second }
    }

    /** A map stored by symbol; where both names are there, the new one's value wins. */
    fun <V> current(bySymbol: Map<String, V>): Map<String, V> =
        unshadowed(bySymbol.entries.map { isOld(it.key) to (current(it.key) to it.value) }) { it.first }.toMap()

    /** A list that held both names of a share holds it once afterwards. */
    fun current(symbols: List<String>): List<String> = symbols.map(::current).distinct()
}
