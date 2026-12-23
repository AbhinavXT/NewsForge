package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.learn.HeadlineNumbers
import com.abhinavxt.newsforge.core.model.Category
import java.util.Locale

/** How big a company is, for sizing what its filings announce. */
data class CompanySize(val marketCapCrore: Double?, val annualSalesCrore: Double?) {
    companion object {
        /** From Screener's page: market cap, and sales over the last four quarters. */
        fun of(f: Fundamentals): CompanySize? {
            val sales = f.quarters.takeLast(4).takeIf { q -> q.size == 4 && q.all { it.sales != null } }?.sumOf { it.sales!! }
            if (f.marketCapCrore == null && sales == null) return null
            return CompanySize(f.marketCapCrore?.takeIf { it > 0 }, sales?.takeIf { it > 0 })
        }
    }
}

/**
 * An announcement's amount set against the company that made it.
 *
 * "Bags ₹1,200 crore order" is noise for a ₹3 lakh crore company and a re-rating for a
 * ₹2,000 crore one; every app shows the headline, none say which. This says it: the amount
 * as a share of market value and of a year's sales.
 */
data class FilingImpact(
    val crore: Double,
    val ofMarketCap: Double?,
    val ofSales: Double?,
    val tier: Tier,
) {
    enum class Tier(val label: String) { MAJOR("Big for its size"), NOTABLE("Meaningful"), MINOR("Small for its size") }

    /** "₹1,200 cr · 14% of m-cap · 62% of a year's sales". */
    val summary: String
        get() = buildString {
            append("₹").append(amount(crore)).append(" cr")
            ofMarketCap?.let { append(" · ").append(pct(it)).append(" of m-cap") }
            ofSales?.let { append(" · ").append(pct(it)).append(" of a year's sales") }
        }

    companion object {
        /** Kinds of announcement whose amount is the news. */
        val SIZED: Set<Category> = setOf(Category.ORDER_WIN, Category.MERGER, Category.BLOCK_DEAL, Category.FUNDRAISE)

        fun of(title: String, category: Category, size: CompanySize?): FilingImpact? {
            if (category !in SIZED || size == null) return null
            val crore = HeadlineNumbers.croreIn(title)?.takeIf { it > 0 } ?: return null
            val ofCap = size.marketCapCrore?.let { crore / it * 100 }
            val ofSales = size.annualSalesCrore?.let { crore / it * 100 }
            if (ofCap == null && ofSales == null) return null
            // An amount bigger than the company is a misread (an industry figure, a
            // parent's number), not a 300 % order.
            if ((ofCap ?: 0.0) > 150 || (ofSales ?: 0.0) > 500) return null
            val tier = when {
                (ofCap ?: 0.0) >= 5 || (ofSales ?: 0.0) >= 25 -> Tier.MAJOR
                (ofCap ?: 0.0) >= 1 || (ofSales ?: 0.0) >= 5 -> Tier.NOTABLE
                else -> Tier.MINOR
            }
            return FilingImpact(crore, ofCap, ofSales, tier)
        }

        private fun pct(v: Double) = when {
            v >= 10 -> String.format(Locale.US, "%.0f%%", v)
            v >= 1 -> String.format(Locale.US, "%.1f%%", v)
            else -> String.format(Locale.US, "%.2f%%", v)
        }

        private fun amount(v: Double) = if (v >= 100) String.format(Locale.US, "%,.0f", v) else String.format(Locale.US, "%,.1f", v)
    }
}
