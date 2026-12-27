package com.abhinavxt.newsforge.core.quote

import java.util.Locale

/** The NSE indices a stock belongs to, as its quote page lists them: ordered and worded for reading. */
object IndexNames {

    private const val SHOWN = 3

    /** Broad indices first, then sectors; anything else follows by name. */
    private val WELL_KNOWN = listOf(
        "NIFTY 50", "NIFTY NEXT 50", "NIFTY 100", "NIFTY 200", "NIFTY 500", "NIFTY MIDCAP 150", "NIFTY SMALLCAP 250",
        "NIFTY BANK", "NIFTY IT", "NIFTY AUTO", "NIFTY FINANCIAL SERVICES", "NIFTY PHARMA", "NIFTY HEALTHCARE INDEX",
        "NIFTY FMCG", "NIFTY METAL", "NIFTY ENERGY", "NIFTY OIL & GAS", "NIFTY REALTY", "NIFTY MEDIA",
        "NIFTY CONSUMER DURABLES", "NIFTY PSU BANK", "NIFTY PRIVATE BANK",
    ).withIndex().associate { it.value to it.index }

    /** Words NSE's capitals would otherwise be lowered out of. */
    private val WRITTEN = listOf(
        "IT", "FMCG", "PSU", "PSE", "CPSE", "MNC", "ESG", "FPI", "IPO", "EV", "SME", "MQVLV", "REITs", "InvITs",
        "LargeMidcap", "LargeMidSmall", "MidSmallcap",
    ).associateBy { it.uppercase(Locale.US) }

    private val WORD = Regex("[A-Z]+")

    /** NSE's names in reading order, without repeats. */
    fun ordered(names: List<String>): List<String> = names
        .map { it.trim().replace(Regex("\\s+"), " ").uppercase(Locale.US) }
        .filter { it.isNotEmpty() }
        .distinct()
        .sortedWith(compareBy<String> { WELL_KNOWN[it] ?: WELL_KNOWN.size }.thenBy { it })
        .map(::written)

    private fun written(name: String): String = WORD.replace(name) { m ->
        WRITTEN[m.value] ?: m.value.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
    }

    /** True when [line] leaves names out, so there is something to open. */
    fun hasMore(names: List<String>?): Boolean = names != null && ordered(names).size > SHOWN

    /**
     * What the page says. Null [names] is NSE giving no list, which is not the same as an empty one.
     */
    fun line(names: List<String>?, all: Boolean = false): String {
        if (names == null) return "Nifty indices: not known"
        val list = ordered(names)
        return when {
            list.isEmpty() -> "In no Nifty index"
            !all && list.size > SHOWN -> "In ${list.take(SHOWN).joinToString()} and ${list.size - SHOWN} more"
            list.size == 1 -> "In ${list[0]}"
            else -> "In ${list.dropLast(1).joinToString()} and ${list.last()}"
        }
    }
}
