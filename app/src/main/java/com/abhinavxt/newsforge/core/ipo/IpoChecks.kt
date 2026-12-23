package com.abhinavxt.newsforge.core.ipo

import java.util.Locale
import kotlin.math.pow

/** One thing worth noticing about an issue, and which way it leans. */
data class IpoCheck(
    val label: String,
    val note: String,
    /** +1 in its favour, -1 against, 0 worth knowing. */
    val tone: Int,
)

/**
 * A short checklist read off the detail record: demand, pricing, what the money is for,
 * and the business underneath.
 *
 * Plain rules on public numbers, not a recommendation. The thresholds are the ones IPO
 * commentary commonly uses; each check says what it saw so the reader can judge it.
 */
object IpoChecks {

    fun of(d: IpoDetail): List<IpoCheck> = buildList {
        demand(d)?.let(::add)
        gmpTrend(d)?.let(::add)
        institutions(d)?.let(::add)
        sale(d)?.let(::add)
        valuation(d)?.let(::add)
        growth(d)?.let(::add)
        returns(d)?.let(::add)
        leverage(d)?.let(::add)
        dilution(d)?.let(::add)
        if (d.board == IpoBoard.SME) {
            add(
                IpoCheck(
                    "SME platform",
                    "Lots are large, trading after listing is thin and a market maker sets much of the price. " +
                        "Losses on SME listings can be steep.",
                    0,
                ),
            )
        }
    }

    private fun demand(d: IpoDetail): IpoCheck? {
        val pct = d.gmpPercent ?: return null
        val gmp = d.latestGmp?.gmp ?: return null
        val text = "Grey market quotes ₹%s over the price, %s.".format(Locale.US, fmt(gmp), pctText(pct))
        return when {
            pct >= 25 -> IpoCheck("Strong grey-market premium", text, 1)
            pct <= 0 -> IpoCheck("No grey-market premium", "$text Dealers expect it to list at or below the price.", -1)
            pct < 5 -> IpoCheck("Thin grey-market premium", text, -1)
            else -> IpoCheck("Grey-market premium", text, 0)
        }
    }

    private fun gmpTrend(d: IpoDetail): IpoCheck? {
        val recent = d.gmpHistory.takeLast(7)
        if (recent.size < 3) return null
        val peak = recent.maxOf { it.gmp }
        val last = recent.last().gmp
        val first = recent.first().gmp
        return when {
            peak > 0 && last <= peak * 0.6 ->
                IpoCheck("Premium fading", "Down to ₹${fmt(last)} from ₹${fmt(peak)} in the last ${recent.size} readings.", -1)
            last > first && last >= peak ->
                IpoCheck("Premium rising", "Up to ₹${fmt(last)} from ₹${fmt(first)} over ${recent.size} readings.", 1)
            else -> null
        }
    }

    private fun institutions(d: IpoDetail): IpoCheck? {
        val s = d.latestSubscription ?: return null
        val total = s.total ?: return null
        val qib = s.qib
        val parts = listOfNotNull(
            qib?.let { "QIB ${times(it)}" },
            s.nii?.let { "NII ${times(it)}" },
            s.retail?.let { "retail ${times(it)}" },
        ).joinToString(", ")
        val text = "Subscribed ${times(total)} overall" + if (parts.isNotEmpty()) " ($parts)." else "."
        return when {
            qib != null && qib >= 10 -> IpoCheck("Institutions piled in", text, 1)
            total >= 20 -> IpoCheck("Heavily subscribed", text, 1)
            total < 1 -> IpoCheck("Undersubscribed so far", text, -1)
            qib != null && qib < 1 -> IpoCheck("Institutions lukewarm", text, -1)
            else -> IpoCheck("Subscription", text, 0)
        }
    }

    private fun sale(d: IpoDetail): IpoCheck? {
        val size = d.sizeCrore ?: return null
        val ofs = d.ofsCrore ?: 0.0
        if (size <= 0) return null
        val share = ofs / size * 100
        return when {
            ofs <= 0 -> IpoCheck("All fresh money", "The whole ₹${crore(size)} goes to the company.", 1)
            share >= 75 -> IpoCheck(
                "Mostly existing holders selling",
                "%.0f%% of the issue is an offer for sale; that money goes to the sellers, not the company.".format(Locale.US, share),
                -1,
            )
            else -> IpoCheck(
                "Part sale by holders",
                "₹${crore(ofs)} of ₹${crore(size)} (%.0f%%) is an offer for sale.".format(Locale.US, share),
                0,
            )
        }
    }

    private fun valuation(d: IpoDetail): IpoCheck? {
        val pe = d.pePost ?: d.pePre ?: return null
        val peers = peerPes(d)
        if (peers.size >= 2) {
            val median = peers.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
            val text = "P/E %.1f against a peer median of %.1f.".format(Locale.US, pe, median)
            return when {
                pe <= median * 0.8 -> IpoCheck("Priced below peers", text, 1)
                pe >= median * 1.25 -> IpoCheck("Priced above peers", text, -1)
                else -> IpoCheck("Priced in line with peers", text, 0)
            }
        }
        return if (pe >= 60) IpoCheck("Rich valuation", "P/E %.1f on the issue price.".format(Locale.US, pe), -1) else null
    }

    /** Listed peers' P/E from the peer table, the issuer's own row (blank P/E) left out. */
    internal fun peerPes(d: IpoDetail): List<Double> {
        val table = d.peers ?: return emptyList()
        val col = table.headers.indexOfFirst { it.contains("P/E", ignoreCase = true) }
        if (col < 0) return emptyList()
        return table.rows.mapNotNull { r -> IpoParser.number(r.getOrNull(col)) }.filter { it > 0 }
    }

    private fun growth(d: IpoDetail): IpoCheck? {
        val f = d.financials ?: return null
        val annual = f.periods.withIndex().filter { it.value.contains("Mar", ignoreCase = true) }.map { it.index }
        if (annual.size < 2) return null
        val revenue = f.row("Revenue", "Total Income") ?: return null
        val profit = f.row("Profit After Tax", "PAT")
        val newest = annual.first()
        val oldest = annual.last()
        val years = (annual.size - 1).toDouble()
        val rev = cagr(revenue.getOrNull(oldest), revenue.getOrNull(newest), years) ?: return null
        val pat = profit?.let { cagr(it.getOrNull(oldest), it.getOrNull(newest), years) }
        val latestPat = profit?.getOrNull(newest)
        val text = "Revenue %s a year".format(Locale.US, signed(rev)) +
            (pat?.let { ", profit %s a year".format(Locale.US, signed(it)) } ?: "") +
            " over ${years.toInt()} year${if (years > 1) "s" else ""}."
        return when {
            latestPat != null && latestPat < 0 -> IpoCheck("Loss-making", "$text The latest year was a loss.", -1)
            rev >= 20 && (pat == null || pat >= 20) -> IpoCheck("Growing fast", text, 1)
            rev < 5 -> IpoCheck("Slow growth", text, -1)
            else -> IpoCheck("Growth", text, 0)
        }
    }

    private fun returns(d: IpoDetail): IpoCheck? {
        val roe = d.kpis.roe ?: d.kpis.ronw ?: return null
        val text = "Return on equity %.1f%%".format(Locale.US, roe) +
            (d.kpis.roce?.let { ", on capital %.1f%%".format(Locale.US, it) } ?: "") + "."
        return when {
            roe >= 20 -> IpoCheck("High returns", text, 1)
            roe < 10 -> IpoCheck("Low returns", text, -1)
            else -> null
        }
    }

    private fun leverage(d: IpoDetail): IpoCheck? {
        val de = d.kpis.debtEquity ?: return null
        return when {
            de >= 1.5 -> IpoCheck("Heavily borrowed", "Debt is %.2f× equity.".format(Locale.US, de), -1)
            de <= 0.3 -> IpoCheck("Little debt", "Debt is %.2f× equity.".format(Locale.US, de), 1)
            else -> null
        }
    }

    private fun dilution(d: IpoDetail): IpoCheck? {
        val pre = d.promoterPre ?: return null
        val post = d.promoterPost ?: return null
        return if (post < 50) {
            IpoCheck(
                "Promoters below half",
                "Promoter holding goes from %.1f%% to %.1f%% after the issue.".format(Locale.US, pre, post),
                0,
            )
        } else {
            null
        }
    }

    private fun cagr(from: Double?, to: Double?, years: Double): Double? {
        if (from == null || to == null || from <= 0 || to <= 0 || years <= 0) return null
        return ((to / from).pow(1 / years) - 1) * 100
    }

    private fun fmt(v: Double) = if (v == Math.floor(v)) "%.0f".format(Locale.US, v) else "%.1f".format(Locale.US, v)
    private fun pctText(v: Double) = "%+.1f%%".format(Locale.US, v)
    private fun signed(v: Double) = "%+.0f%%".format(Locale.US, v)
    private fun times(v: Double) = "%.2f×".format(Locale.US, v)
    private fun crore(v: Double) = "%,.0f Cr".format(Locale.US, v)
}
