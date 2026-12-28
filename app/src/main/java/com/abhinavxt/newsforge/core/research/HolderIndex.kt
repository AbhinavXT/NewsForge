package com.abhinavxt.newsforge.core.research

import java.time.LocalDate

/** One company a holder is named in, in its newest filing read. */
data class Stake(val symbol: String, val percent: Double, val quarter: LocalDate)

/** A name as filed, with every company it is named in, largest share first. */
data class FoundHolder(val name: String, val stakes: List<Stake>) {
    internal val words = Shareholders.nameWords(name)

    /** Tells two spellings apart, whatever their order or case. */
    val key: String = words.sorted().joinToString(" ")
}

/** Every holder named in the newest filing of each company read. Made once for a reading, then searched. */
class HolderIndex private constructor(
    private val holders: List<FoundHolder>,
    /** Companies read. */
    val companies: Int,
    /** The quarter most of them are read to; null when none is. */
    val quarter: LocalDate?,
    /** How many of them are read to another quarter. */
    val otherQuarter: Int,
) {
    /** Names with a word beginning with each word of [query], those in most companies first. */
    fun search(query: String): List<FoundHolder> {
        val typed = Shareholders.nameWords(query)
        if (typed.sumOf { it.length } < MIN_LETTERS) return emptyList()
        return holders.filter { holder -> typed.all { t -> holder.words.any { it.startsWith(t) } } }
    }

    companion object {
        private const val MIN_LETTERS = 2

        fun of(book: Map<String, List<QuarterHolders>>): HolderIndex {
            val latest = book.values.mapNotNull { quarters -> quarters.maxByOrNull { it.quarter } }
            val names = HashMap<Set<String>, String>()
            val stakes = HashMap<Set<String>, LinkedHashMap<String, Stake>>()
            for (company in latest) {
                for (holder in company.holders) {
                    val words = Shareholders.nameWords(holder.name)
                    if (words.isEmpty()) continue
                    names.putIfAbsent(words, holder.name)
                    // One name twice in a filing, as promoter and as public, is one share.
                    val at = stakes.getOrPut(words) { LinkedHashMap() }
                    at[company.symbol] = Stake(company.symbol, (at[company.symbol]?.percent ?: 0.0) + holder.percent, company.quarter)
                }
            }
            val holders = stakes.map { (words, at) -> FoundHolder(names.getValue(words), at.values.sortedByDescending { it.percent }) }
                .sortedWith(compareByDescending<FoundHolder> { it.stakes.size }.thenBy { it.name })
            val quarter = latest.groupingBy { it.quarter }.eachCount().entries.maxWithOrNull(compareBy({ it.value }, { it.key }))?.key
            return HolderIndex(holders, latest.size, quarter, latest.count { it.quarter != quarter })
        }
    }
}
