package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import java.util.Locale

/** A position the reader entered by hand. Quantity and cost are optional: a symbol alone still gets a score. */
data class Holding(
    val symbol: String,
    val quantity: Double? = null,
    val averagePrice: Double? = null,
    /** Why the reader owns it, and what would make them sell; both in their own words. */
    val thesis: String = "",
    val exitIf: String = "",
) {
    /** Both notes as shown beside news, or null when neither was written. */
    val reasonText: String?
        get() = listOfNotNull(
            thesis.takeIf { it.isNotBlank() }?.let { "Why you own it: $it" },
            exitIf.takeIf { it.isNotBlank() }?.let { "Sell if: $it" },
        ).joinToString("\n").ifEmpty { null }
}

/** A holding with today's price and buy strength. */
data class HoldingView(
    val holding: Holding,
    val last: Double?,
    val changePercent: Double?,
    val strength: BuyStrength?,
    /** True when the desk's position snapshot says it is held, rather than only typed in. */
    val fromDesk: Boolean = false,
) {
    val symbol: String get() = holding.symbol
    val value: Double? get() = holding.quantity?.let { q -> last?.let { q * it } }
    val cost: Double? get() = holding.quantity?.let { q -> holding.averagePrice?.let { q * it } }
    val pnl: Double? get() = value?.let { v -> cost?.let { v - it } }
    val pnlPercent: Double? get() = holding.averagePrice?.takeIf { it > 0 }?.let { a -> last?.let { (it - a) / a * 100 } }
    val dayPnl: Double?
        get() = value?.let { v -> changePercent?.let { c -> v - v / (1 + c / 100) } }

    /** Weak, avoid or red-flagged: the ones that need a look. */
    val needsLook: Boolean
        get() = strength != null && (
            strength.verdict == Verdict.WEAK || strength.verdict == Verdict.AVOID || strength.redFlags.isNotEmpty()
            )
}

data class PortfolioHealth(
    val value: Double?,
    val cost: Double?,
    val pnl: Double?,
    val dayPnl: Double?,
    /** Score weighted by position value where known, plain mean otherwise. */
    val strength: Int?,
    val verdicts: Map<Verdict, Int>,
    /** Weakest first: the ones to look at. */
    val weakest: List<HoldingView>,
) {
    val pnlPercent: Double? get() = cost?.takeIf { it > 0 }?.let { c -> pnl?.let { it / c * 100 } }
}

object Holdings {

    fun health(views: List<HoldingView>): PortfolioHealth {
        val valued = views.filter { it.value != null }
        val value = valued.takeIf { it.isNotEmpty() }?.sumOf { it.value!! }
        val costed = views.filter { it.cost != null && it.value != null }
        val cost = costed.takeIf { it.isNotEmpty() }?.sumOf { it.cost!! }
        val pnl = costed.takeIf { it.isNotEmpty() }?.sumOf { it.pnl!! }
        val day = views.mapNotNull { it.dayPnl }.takeIf { it.isNotEmpty() }?.sum()
        val judged = views.filter { it.strength != null && it.strength.verdict != Verdict.UNKNOWN }
        val weighted = judged.filter { it.value != null }
        val strength = when {
            weighted.size == judged.size && weighted.isNotEmpty() && weighted.sumOf { it.value!! } > 0 ->
                (weighted.sumOf { it.strength!!.score * it.value!! } / weighted.sumOf { it.value!! }).toInt()
            judged.isNotEmpty() -> judged.map { it.strength!!.score }.average().toInt()
            else -> null
        }
        return PortfolioHealth(
            value = value,
            cost = cost,
            pnl = pnl,
            dayPnl = day,
            strength = strength,
            verdicts = judged.groupingBy { it.strength!!.verdict }.eachCount(),
            weakest = views.filter { it.needsLook }.sortedBy { it.strength?.score ?: 100 },
        )
    }

    /** `SYMBOL|quantity|average|why|sell if` lines; blank fields for unknowns. */
    fun encode(holdings: List<Holding>): String = holdings.joinToString("\n") { h ->
        listOf(h.symbol, h.quantity?.let { fmt(it) }.orEmpty(), h.averagePrice?.let { fmt(it) }.orEmpty(), hide(h.thesis), hide(h.exitIf)).joinToString("|")
    }

    fun decode(raw: String?): List<Holding> = raw.orEmpty().lineSequence().mapNotNull { line ->
        val f = line.split('|')
        val symbol = f.getOrNull(0)?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        SymbolRenames.isOld(symbol) to Holding(
            SymbolRenames.current(symbol), f.getOrNull(1)?.toDoubleOrNull()?.takeIf { it > 0 }, f.getOrNull(2)?.toDoubleOrNull()?.takeIf { it > 0 },
            show(f.getOrNull(3).orEmpty()), show(f.getOrNull(4).orEmpty()),
        )
    }.toList().let(::oneEach)

    /**
     * One holding a stock. A share typed in under both its names keeps the new one's figures and both
     * sets of words; figures of the old name's that differ are written into the reason, not dropped.
     */
    private fun oneEach(rows: List<Pair<Boolean, Holding>>): List<Holding> = rows.groupBy { it.second.symbol }.values.map { same ->
        val (old, new) = same.partition { it.first }
        val first = new.firstOrNull()?.second ?: return@map old.first().second
        val other = old.firstOrNull() ?: return@map first
        merged(first, other.second)
    }

    private fun merged(new: Holding, old: Holding): Holding {
        val quantity = new.quantity ?: old.quantity
        val average = new.averagePrice ?: old.averagePrice
        val differs = old.quantity != null && old.quantity != quantity || old.averagePrice != null && old.averagePrice != average
        val figures = if (!differs) "" else "Also entered under the old symbol: " + listOfNotNull(
            old.quantity?.let { "quantity ${fmt(it)}" }, old.averagePrice?.let { "average ${fmt(it)}" },
        ).joinToString()
        return Holding(
            new.symbol, quantity, average,
            ResearchNotes.join(ResearchNotes.join(new.thesis, old.thesis), figures),
            ResearchNotes.join(new.exitIf, old.exitIf),
        )
    }

    /** Adds or replaces [h] by symbol. */
    fun upsert(list: List<Holding>, h: Holding): List<Holding> {
        val named = h.copy(symbol = h.symbol.trim().uppercase(Locale.US))
        return list.filterNot { it.symbol == named.symbol } + named
    }

    /** "Add a holding", which may name one already held: what is left empty stays, and no reason is replaced. */
    fun add(list: List<Holding>, h: Holding): List<Holding> {
        val old = list.firstOrNull { it.symbol == h.symbol.trim().uppercase(Locale.US) } ?: return upsert(list, h)
        return upsert(list, merge(h, old, ResearchNotes.join(old.thesis, h.thesis), ResearchNotes.join(old.exitIf, h.exitIf)))
    }

    /** Undo of a removal: what was entered for the stock since stays, with the old words added after it. */
    fun bringBack(list: List<Holding>, removed: Holding): List<Holding> {
        val now = list.firstOrNull { it.symbol == removed.symbol } ?: return upsert(list, removed)
        return upsert(list, merge(now, removed, ResearchNotes.join(now.thesis, removed.thesis), ResearchNotes.join(now.exitIf, removed.exitIf)))
    }

    private fun merge(first: Holding, other: Holding, thesis: String, exitIf: String) = first.copy(
        quantity = first.quantity ?: other.quantity, averagePrice = first.averagePrice ?: other.averagePrice,
        thesis = thesis, exitIf = exitIf,
    )

    // The two marks that would break a line are stood in for, by characters an older version still shows as
    // a bar and a line break.
    private const val BAR = "\u2060\u2758"
    private const val BREAK = "\u2028"

    private fun hide(text: String): String = text.replace("\r\n", "\n").replace("\r", "\n").replace("\n", BREAK).replace("|", BAR)

    private fun show(text: String): String = text.replace(BAR, "|").replace(BREAK, "\n")

    private fun fmt(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else String.format(Locale.US, "%.4f", v).trimEnd('0')
}
