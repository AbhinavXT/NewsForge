package com.abhinavxt.newsforge.core.research

import org.json.JSONObject
import java.time.YearMonth
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

/** What the reader changed for one stock, as typed; null is not changed, so it follows the accounts. */
data class ForecastDraft(
    val symbol: String,
    val growth: String? = null,
    val margin: String? = null,
    val pe: String? = null,
    val years: Int? = null,
    val at: Long = 0,
) {
    val isEmpty: Boolean get() = growth == null && margin == null && pe == null && years == null

    fun encode(): String = JSONObject().put("s", symbol).putOpt("g", growth).putOpt("m", margin).putOpt("p", pe)
        .putOpt("y", years).put("at", at).toString()

    companion object {
        fun decode(line: String): ForecastDraft? = runCatching {
            val o = JSONObject(line)
            fun text(k: String) = if (o.has(k)) o.getString(k) else null
            ForecastDraft(o.getString("s").also { require(it.isNotBlank()) }, text("g"), text("m"), text("p"), if (o.has("y")) o.getInt("y") else null, o.optLong("at"))
        }.getOrNull()
    }
}

/** One assumption as the card shows it. [past] says which years the past value is from; null when not known. */
data class ForecastField(val text: String, val value: Double?, val yours: Boolean, val pastText: String?, val past: String?, val min: Int, val max: Int) {
    /** Something is written and it cannot be used; an empty field is only unfinished. */
    val bad: Boolean get() = value == null && text.isNotBlank()
}

/** Earnings a share and price after [Forecast.years] years; [yearly] is a fraction. */
data class ForecastResult(val eps: Double, val price: Double, val yearly: Double, val lowPe: Double, val lowPrice: Double, val highPe: Double, val highPrice: Double)

data class Forecast(
    val lender: Boolean,
    val price: Double?,
    /** The period earnings, profit and sales are all taken from. */
    val period: String?,
    val years: Int,
    /** Sales growth a year, %, or profit growth for a lender. */
    val growth: ForecastField,
    /** Net margin, %; null for a lender. */
    val margin: ForecastField?,
    val pe: ForecastField,
    val result: ForecastResult?,
    /** Why no figures of the reader's could give a result for this company. */
    val blocked: String?,
    val warning: String?,
)

/** The reader's own assumptions taken forward from today's earnings a share, which keeps the number of shares as it is. */
object Forecasts {
    val YEARS = listOf(3, 5, 10)
    private const val DEFAULT_YEARS = 5

    private val NUMBER = Regex("""-?(\d+([.,]\d{0,2})?|[.,]\d{1,2})""")

    /** A comma or a point for decimals; "1,000" is refused rather than read as 1. */
    fun number(text: String): Double? = text.trim().removeSuffix("%").trim().replace('−', '-')
        .takeIf(NUMBER::matches)?.replace(',', '.')?.toDoubleOrNull()

    private data class Basis(val eps: Double, val profit: Double, val sales: Double?, val period: String)

    /** The last 12 months, else the newest column when it is a full year. */
    private fun basis(f: Fundamentals): Basis? {
        fun at(label: String, period: String): Basis? {
            val sales = f.statements["Sales"]?.get(label) ?: f.statements["Revenue"]?.get(label)
            if (!f.isLender && (sales == null || sales <= 0)) return null
            return Basis(f.statements["EPS in Rs"]?.get(label) ?: return null, f.statements["Net Profit"]?.get(label) ?: return null, sales, period)
        }
        at("TTM", "last 12 months")?.let { return it }
        val label = f.statements["Net Profit"]?.keys?.lastOrNull { it != "TTM" } ?: return null
        val month = Valuations.byYear(f, f.yearly("Net Profit")).keys.maxOrNull() ?: return null
        if (!label.startsWith(Periods.label(month))) return null
        return at(label, "year to ${Periods.label(month)}")
    }

    private fun growthPast(f: Fundamentals): Pair<Double, String>? =
        Valuations.pastGrowth(f, if (f.isLender) "profit" else "sales")?.let { r ->
            val months = (r.months % 12).let { if (it == 0) "" else " and $it months" }
            r.rate * 100 to "last ${r.months / 12} years$months, to ${Periods.label(r.to)}"
        }

    /** The middle net margin of the full years in the five to the newest one; three at least. */
    private fun marginPast(f: Fundamentals): Pair<Double, String>? {
        val sales = Valuations.byYear(f, f.yearly("Sales", "Revenue"))
        val profit = Valuations.byYear(f, f.yearly("Net Profit"))
        val newest: YearMonth = profit.keys.maxOrNull() ?: return null
        val margins = profit.filterKeys { it > newest.minusYears(5) }.mapNotNull { (m, p) -> sales[m]?.takeIf { it > 0 }?.let { p / it * 100 } }.sorted()
        if (margins.size < 3) return null
        val middle = (margins[(margins.size - 1) / 2] + margins[margins.size / 2]) / 2
        return middle to "middle of ${margins.size} years, to ${Periods.label(newest)}"
    }

    private fun field(typed: String?, past: Pair<Double, String>?, min: Int, max: Int): ForecastField {
        // What the field shows is what is worked with, so a default is rounded before it is used.
        val pastText = past?.let { "%.1f".format(Locale.US, it.first) }
        val text = typed ?: pastText.orEmpty()
        return ForecastField(text, number(text)?.takeIf { it >= min && it <= max }, typed != null, pastText, past?.second, min, max)
    }

    fun of(f: Fundamentals, peRange: PeRange?, draft: ForecastDraft): Forecast {
        val price = f.price?.takeIf { it > 0 }
        val basis = basis(f)
        val years = draft.years?.takeIf { it in YEARS } ?: DEFAULT_YEARS
        val growth = field(draft.growth, growthPast(f), -50, 100)
        val margin = if (f.isLender) null else field(draft.margin, marginPast(f), 0, 100)
        val pe = field(draft.pe, peRange?.let { it.median to "usual over ${it.years} years" }, 1, 200)
        val blocked = when {
            basis != null && (basis.eps <= 0 || basis.profit <= 0) -> "Not possible from a loss (${basis.period})."
            price == null -> "The price is not known, so there is no sum."
            basis == null -> "Earnings a share are not known, so there is no sum."
            else -> null
        }
        val result = if (blocked != null) null else run {
            val then = (1 + (growth.value ?: return@run null) / 100).pow(years)
            val eps = if (margin == null) basis!!.eps * then
            else basis!!.eps * (basis.sales!! * then * (margin.value ?: return@run null) / 100) / basis.profit
            val times = pe.value ?: return@run null
            ForecastResult(eps, eps * times, (eps * times / price!!).pow(1.0 / years) - 1, times * 0.8, eps * times * 0.8, times * 1.2, eps * times * 1.2)
        }
        // The page's own P/E is its price over its earnings; far apart, a bonus or split may be in one only.
        val warning = if (blocked == null && basis!!.period == "last 12 months" && f.pe != null && f.pe > 0 && abs(price!! / basis.eps / f.pe - 1) > 0.25) {
            "The price and the earnings a share on this page do not fit its P/E of ${"%.1f".format(Locale.US, f.pe)}. " +
                "A bonus or split may be in one and not the other. Check before relying on this."
        } else null
        return Forecast(f.isLender, price, basis?.period, years, growth, margin, pe, result, blocked, warning)
    }
}
