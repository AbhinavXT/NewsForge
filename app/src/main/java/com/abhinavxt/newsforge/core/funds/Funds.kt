package com.abhinavxt.newsforge.core.funds

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.pow

/** A scheme from a name search: enough to open its record. */
data class FundMatch(val code: Int, val name: String) {
    /** Direct plans skip the distributor's commission; growth plans do not pay out. */
    val direct: Boolean get() = name.contains("direct", ignoreCase = true)
    val growth: Boolean get() = name.contains("growth", ignoreCase = true)
}

/** Trailing return over one window. Annualised past a year, as fund factsheets show it. */
data class FundReturn(val label: String, val percent: Double, val annualised: Boolean)

data class FundRecord(
    val code: Int,
    val name: String,
    val house: String,
    val category: String,
    val nav: Double,
    val navDate: LocalDate,
    val returns: List<FundReturn>,
    /** Oldest first: what the chart draws. */
    val history: List<Pair<LocalDate, Double>>,
    /** Worst fall from a high over the history held, per cent, negative. */
    val maxDrawdownPercent: Double?,
)

/** An exchange-traded fund's price against its last published NAV. */
data class EtfQuote(
    val symbol: String,
    /** What it tracks, as NSE describes it. */
    val underlying: String,
    val price: Double,
    val nav: Double?,
    val changePercent: Double?,
    /** Rupees traded today: a premium on a fund nobody trades is not a signal. */
    val tradedValue: Double?,
) {
    /** Above zero the ETF costs more than what it holds. */
    val premiumPercent: Double?
        get() = nav?.takeIf { it > 0 }?.let { (price - it) / it * 100.0 }
}

object Funds {

    private val NAV_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.US)

    val WINDOWS: List<Pair<String, Long>> = listOf(
        "1M" to 30L, "3M" to 91L, "6M" to 182L, "1Y" to 365L, "3Y" to 3 * 365L, "5Y" to 5 * 365L,
    )

    fun search(rows: List<Map<String, String?>>): List<FundMatch> = rows.mapNotNull { row ->
        val code = row["schemeCode"]?.trim()?.toIntOrNull() ?: return@mapNotNull null
        val name = row["schemeName"]?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        FundMatch(code, name)
    }
        // Direct growth plans first: the version almost anyone researching a fund means.
        .sortedWith(compareByDescending<FundMatch> { it.direct && it.growth }.thenBy { it.name })

    /**
     * @param navRows mfapi.in's `data`, newest first, `date` as dd-MM-yyyy and `nav`.
     */
    fun record(meta: Map<String, String?>, navRows: List<Map<String, String?>>): FundRecord? {
        val code = meta["scheme_code"]?.trim()?.toIntOrNull() ?: return null
        val history = navRows.mapNotNull { row ->
            val date = row["date"]?.trim()?.let { runCatching { LocalDate.parse(it, NAV_DATE) }.getOrNull() }
                ?: return@mapNotNull null
            val nav = row["nav"]?.trim()?.toDoubleOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            date to nav
        }.sortedBy { it.first }
        val (lastDate, lastNav) = history.lastOrNull() ?: return null
        return FundRecord(
            code = code,
            name = meta["scheme_name"].orEmpty().trim(),
            house = meta["fund_house"].orEmpty().trim(),
            category = meta["scheme_category"].orEmpty().trim(),
            nav = lastNav,
            navDate = lastDate,
            returns = returns(history),
            history = history,
            maxDrawdownPercent = drawdown(history),
        )
    }

    fun returns(history: List<Pair<LocalDate, Double>>): List<FundReturn> {
        val (lastDate, lastNav) = history.lastOrNull() ?: return emptyList()
        val first = history.first().first
        return WINDOWS.mapNotNull { (label, days) ->
            val target = lastDate.minusDays(days)
            // A window older than the fund is not a return, it is a guess.
            if (target.isBefore(first.minusDays(5))) return@mapNotNull null
            val base = history.lastOrNull { !it.first.isAfter(target) } ?: history.first()
            val years = ChronoUnit.DAYS.between(base.first, lastDate) / 365.0
            if (years <= 0) return@mapNotNull null
            val growth = lastNav / base.second
            if (days > 365) FundReturn(label, (growth.pow(1 / years) - 1) * 100, annualised = true)
            else FundReturn(label, (growth - 1) * 100, annualised = false)
        }
    }

    fun drawdown(history: List<Pair<LocalDate, Double>>): Double? {
        if (history.size < 2) return null
        var peak = history.first().second
        var worst = 0.0
        for ((_, nav) in history) {
            peak = maxOf(peak, nav)
            worst = minOf(worst, (nav - peak) / peak * 100)
        }
        return worst
    }

    /** NSE's `api/etf` rows: `symbol`, `assets`, `ltP`, `nav`, `per`, `trdVal`. */
    fun etfs(rows: List<Map<String, String?>>): List<EtfQuote> = rows.mapNotNull { row ->
        val symbol = row["symbol"]?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val price = num(row["ltP"])?.takeIf { it > 0 } ?: return@mapNotNull null
        EtfQuote(
            symbol = symbol,
            underlying = row["assets"].orEmpty().trim(),
            price = price,
            nav = num(row["nav"])?.takeIf { it > 0 },
            changePercent = num(row["per"]),
            tradedValue = num(row["trdVal"]),
        )
    }

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}
