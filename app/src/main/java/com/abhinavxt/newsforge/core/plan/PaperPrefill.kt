package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.desk.deskNumber
import java.math.BigDecimal
import kotlin.math.roundToLong

/** A plan carried from the trade planner to the New paper trade dialog, for [symbol]. */
data class PaperPrefill(
    val symbol: String,
    val long: Boolean,
    val entry: Double,
    val stop: Double,
    val target: Double?,
    val quantity: Int,
    val setup: String = "",
) {
    /** Shares cannot be sold short overnight, so a short is for the day. */
    val intraday: Boolean get() = !long

    /** True when the plan's entry is not the live price to the paisa, so it has to wait as a limit order. */
    fun needsLimit(live: Double): Boolean = (live * 100).roundToLong() != (entry * 100).roundToLong()

    /**
     * How to ask for the entry when the first price arrives: true for a limit order, and what
     * the limit field then holds. A choice the reader [tapped] and a limit they [typed] stand.
     */
    fun onFirstPrice(live: Double, tapped: Boolean, limitOrder: Boolean, typed: String): Pair<Boolean, String> =
        (if (tapped) limitOrder else needsLimit(live)) to typed.ifBlank { field(entry) }

    /** For saved navigation state. The setup is free text, so it goes last. */
    fun encode(): String = listOf(symbol, if (long) "1" else "0", entry, stop, target ?: "", quantity, setup).joinToString("|")

    companion object {
        fun from(symbol: String, plan: TradePlan, target: Double?, setup: String) = PaperPrefill(
            symbol, plan.long, plan.entry, plan.stop, target?.takeIf { it > 0 && it.isFinite() }, plan.quantity, setup,
        )

        fun decode(raw: String): PaperPrefill? {
            val p = raw.split('|', limit = 7)
            if (p.size < 7) return null
            return PaperPrefill(
                p[0], p[1] == "1", p[2].toDoubleOrNull() ?: return null, p[3].toDoubleOrNull() ?: return null,
                p[4].toDoubleOrNull(), p[5].toIntOrNull() ?: return null, p[6],
            )
        }

        /** A figure above 0 as a reader types one, thousands separators and all; null otherwise. */
        fun figure(typed: String): Double? = deskNumber(typed.trim())?.takeIf { it > 0 }

        /** Typed, but not a figure: to be said, not treated as blank. */
        fun unreadable(typed: String): Boolean = typed.isNotBlank() && figure(typed) == null

        const val UNREADABLE = "Cannot be read as a figure above 0."

        /** What a saved paper screen holds: a plan, or only a symbol as before plans were carried, or nothing. */
        fun route(symbol: String?, plan: PaperPrefill?): String = plan?.encode() ?: symbol.orEmpty()

        fun fromRoute(saved: String): Pair<String?, PaperPrefill?> {
            val plan = decode(saved)
            return (plan?.symbol ?: saved.ifBlank { null }) to plan
        }

        /** A price as a field holds it: at least two decimals, never rounded, never in the locale's digits. */
        fun field(v: Double): String = BigDecimal.valueOf(v).let { if (it.scale() < 2) it.setScale(2) else it }.toPlainString()

        /**
         * What to say when a limit is already on the far side of [live], so the book would fill
         * it straight away; null when it would wait. See [PaperBook]'s fill rule.
         */
        fun atOnce(long: Boolean, limit: Double, live: Double, marketOpen: Boolean): String? {
            if (!(if (long) live < limit else live > limit)) return null
            val side = if (long) "below" else "above"
            return if (marketOpen) {
                "The price is already $side your limit, so this fills at the next price check, at ${exactRupees(limit)} and not at the market price."
            } else {
                "The last price is already $side your limit. If it still is at the next open, this fills then, at the open or your limit, whichever is better."
            }
        }
    }
}
