package com.abhinavxt.newsforge.core.portfolio

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/** One fill from a broker's tradebook. */
data class Trade(val symbol: String, val date: LocalDate, val buy: Boolean, val quantity: Double, val price: Double)

/** Shares still held from one buy. */
data class Lot(val symbol: String, val bought: LocalDate, val quantity: Double, val price: Double)

/** A sale matched against the lots it closed, first in first out. */
data class Realised(val symbol: String, val bought: LocalDate, val sold: LocalDate, val quantity: Double, val buyPrice: Double, val sellPrice: Double) {
    val gain: Double get() = (sellPrice - buyPrice) * quantity
    /** Listed equity held more than twelve months is long-term. */
    val longTerm: Boolean get() = ChronoUnit.DAYS.between(bought, sold) > 365
}

data class TaxYear(
    val label: String,
    val shortTermGain: Double,
    val longTermGain: Double,
    val shortTermTax: Double,
    val longTermTax: Double,
    /** False when some of the year's sales fell under the rates before 23 July 2024. */
    val currentRates: Boolean = true,
) {
    val tax: Double get() = shortTermTax + longTermTax
}

/** An open lot whose sale would book a loss that offsets this year's gains. */
data class Harvest(val lot: Lot, val last: Double, val loss: Double, val longTerm: Boolean, val taxSaved: Double)

data class Weight(val name: String, val value: Double, val share: Double)

data class Risk(
    /** Against the Nifty, on daily returns over the last year. */
    val beta: Double?,
    val volatility: Double?,
    val niftyVolatility: Double?,
    /** Pairs of holdings that move together most, with their correlation. */
    val pairs: List<Triple<String, String, Double>>,
)

/**
 * The portfolio X-ray: returns, concentration, risk and tax from a tradebook.
 *
 * Tax follows the rules for listed equity since 23 July 2024: 20% on short-term gains,
 * 12.5% on long-term gains above ₹1.25 lakh a financial year, losses set off within the
 * year (short-term losses against either, long-term against long-term only). Surcharge,
 * cess, STT and grandfathering are left out; it is an estimate to plan with, not a return.
 */
object Portfolio {
    const val STCG_RATE = 0.20
    const val LTCG_RATE = 0.125
    const val LTCG_EXEMPT = 125_000.0
    private val RATES_FROM: LocalDate = LocalDate.of(2024, 7, 23)

    // ---- Import ----

    /**
     * Trades from a broker's tradebook CSV. Reads Zerodha's Console export and anything
     * with recognisable columns for symbol, date, buy/sell, quantity and price.
     */
    fun parseTradebook(csv: String): List<Trade> {
        val lines = csv.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val headerAt = lines.indexOfFirst { l -> val h = l.lowercase(Locale.US); ("symbol" in h || "scrip" in h || "stock" in h) && ("quantity" in h || "qty" in h) }
        if (headerAt < 0) return emptyList()
        val header = split(lines[headerAt]).map { it.lowercase(Locale.US).trim() }
        fun col(vararg names: String) = header.indexOfFirst { h -> names.any { h == it } }.takeIf { it >= 0 }
            ?: header.indexOfFirst { h -> names.any { h.contains(it) } }.takeIf { it >= 0 }
        val sym = col("symbol", "tradingsymbol", "scrip name", "stock name", "scrip", "stock") ?: return emptyList()
        val date = col("trade_date", "trade date", "date", "order_execution_time", "execution time") ?: return emptyList()
        val type = col("trade_type", "trade type", "type", "buy/sell", "side", "transaction type") ?: return emptyList()
        val qty = col("quantity", "qty") ?: return emptyList()
        val price = col("price", "rate", "avg. price", "trade price") ?: return emptyList()
        val segment = col("segment")
        return lines.drop(headerAt + 1).mapNotNull { line ->
            val f = split(line)
            fun at(i: Int) = f.getOrNull(i)?.trim()?.trim('"').orEmpty()
            if (segment != null && at(segment).isNotEmpty() && !at(segment).equals("EQ", true)) return@mapNotNull null
            val s = at(sym).uppercase(Locale.US).replace(SERIES_SUFFIX, "").trim().takeIf { it.isNotEmpty() }?.let(SymbolRenames::current) ?: return@mapNotNull null
            val d = parseDate(at(date)) ?: return@mapNotNull null
            val t = at(type).lowercase(Locale.US)
            val buy = when {
                t.startsWith("b") -> true
                t.startsWith("s") -> false
                else -> return@mapNotNull null
            }
            val q = at(qty).replace(",", "").toDoubleOrNull()?.let(::abs)?.takeIf { it > 0 } ?: return@mapNotNull null
            val p = at(price).replace(",", "").replace("₹", "").toDoubleOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            Trade(s, d, buy, q, p)
        }.sortedWith(compareBy({ it.date }, { !it.buy }))
    }

    /** NSE's series after a symbol, as in "INFY-EQ"; not the hyphen in BAJAJ-AUTO. */
    private val SERIES_SUFFIX = Regex("-(EQ|BE|BZ|SM|ST)$")

    fun csv(text: String): List<List<String>> = text.lineSequence().map(::split).toList()

    private fun split(line: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quoted = false
        for (c in line) {
            when {
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        out += cur.toString()
        return out
    }

    private val DATE_FORMATS = listOf("yyyy-MM-dd", "dd-MM-yyyy", "dd/MM/yyyy", "d/M/yyyy", "dd-MMM-yyyy", "d MMM yyyy", "MM/dd/yyyy")
        .map { DateTimeFormatter.ofPattern(it, Locale.ENGLISH) }

    fun parseDate(raw: String): LocalDate? {
        val s = raw.trim().take(11).trim().removeSuffix("T")
        val head = raw.trim().substringBefore('T').substringBefore(' ').ifEmpty { s }
        for (text in listOf(head, s, raw.trim())) for (f in DATE_FORMATS) runCatching { return LocalDate.parse(text, f) }
        return null
    }

    // ---- Lots ----

    /**
     * Trades restated for splits and bonuses: a fill before an action holds [factor] times
     * the shares at 1/[factor] the price, so its cost is unchanged and it compares with
     * today's price. [actions] per symbol: (first day after the action, factor).
     */
    fun adjust(trades: List<Trade>, actions: Map<String, List<Pair<LocalDate, Double>>>): List<Trade> = trades.map { t ->
        val f = actions[t.symbol].orEmpty().filter { t.date.isBefore(it.first) }.fold(1.0) { a, x -> a * x.second }
        if (f == 1.0) t else t.copy(quantity = t.quantity * f, price = t.price / f)
    }

    /** Open lots and realised sales, first in first out. Sales beyond what was bought are ignored. */
    fun match(trades: List<Trade>): Pair<List<Lot>, List<Realised>> {
        val open = LinkedHashMap<String, ArrayDeque<Lot>>()
        val realised = ArrayList<Realised>()
        for (t in trades.sortedWith(compareBy({ it.date }, { !it.buy }))) {
            val queue = open.getOrPut(t.symbol) { ArrayDeque() }
            if (t.buy) {
                queue.addLast(Lot(t.symbol, t.date, t.quantity, t.price))
                continue
            }
            var left = t.quantity
            while (left > 1e-9 && queue.isNotEmpty()) {
                val lot = queue.removeFirst()
                val used = minOf(left, lot.quantity)
                realised += Realised(t.symbol, lot.bought, t.date, used, lot.price, t.price)
                left -= used
                if (lot.quantity - used > 1e-9) queue.addFirst(lot.copy(quantity = lot.quantity - used))
            }
        }
        return open.values.flatten() to realised
    }

    // ---- Tax ----

    /** The financial year (April to March) a date falls in, as its starting year. */
    fun fyOf(date: LocalDate): Int = if (date.monthValue >= 4) date.year else date.year - 1

    fun fyLabel(start: Int): String = "FY ${start}-${(start + 1) % 100}"

    fun taxYears(realised: List<Realised>): List<TaxYear> = realised.groupBy { fyOf(it.sold) }.toSortedMap().map { (fy, rows) ->
        tax(fyLabel(fy), rows.filter { !it.longTerm }.sumOf { it.gain }, rows.filter { it.longTerm }.sumOf { it.gain })
            .copy(currentRates = rows.none { it.sold.isBefore(RATES_FROM) })
    }

    /** Tax on one year's net gains, with set-off and the long-term exemption. */
    fun tax(label: String, shortTerm: Double, longTerm: Double): TaxYear {
        var st = shortTerm
        var lt = longTerm
        // A short-term loss may be set off against long-term gains; a long-term loss only against long-term.
        if (st < 0 && lt > 0) {
            val use = minOf(-st, lt)
            st += use
            lt -= use
        }
        val stTax = maxOf(0.0, st) * STCG_RATE
        val ltTax = maxOf(0.0, lt - LTCG_EXEMPT) * LTCG_RATE
        return TaxYear(label, shortTerm, longTerm, stTax, ltTax)
    }

    /**
     * Open lots under water, with the tax booking each loss would save against this
     * year's realised gains, biggest saving first.
     */
    fun harvest(lots: List<Lot>, prices: Map<String, Double>, thisYear: TaxYear?, today: LocalDate): List<Harvest> {
        val baseTax = thisYear?.tax ?: 0.0
        val st = thisYear?.shortTermGain ?: 0.0
        val lt = thisYear?.longTermGain ?: 0.0
        return lots.mapNotNull { lot ->
            val last = prices[lot.symbol] ?: return@mapNotNull null
            val loss = (last - lot.price) * lot.quantity
            if (loss >= 0) return@mapNotNull null
            val longTerm = ChronoUnit.DAYS.between(lot.bought, today) > 365
            val after = if (longTerm) tax("", st, lt + loss) else tax("", st + loss, lt)
            Harvest(lot, last, loss, longTerm, (baseTax - after.tax).coerceAtLeast(0.0))
        }.sortedWith(compareByDescending<Harvest> { it.taxSaved }.thenBy { it.loss })
    }

    // ---- Returns ----

    /** Annualised internal rate of return; flows are negative when money goes in. */
    fun xirr(flows: List<Pair<LocalDate, Double>>): Double? {
        if (flows.size < 2 || flows.none { it.second > 0 } || flows.none { it.second < 0 }) return null
        val t0 = flows.minOf { it.first }
        val ts = flows.map { ChronoUnit.DAYS.between(t0, it.first) / 365.0 to it.second }
        fun npv(r: Double) = ts.sumOf { (t, v) -> v / (1 + r).pow(t) }
        var lo = -0.99
        var hi = 10.0
        if (npv(lo) * npv(hi) > 0) return null
        repeat(200) {
            val mid = (lo + hi) / 2
            if (npv(lo) * npv(mid) <= 0) hi = mid else lo = mid
        }
        return (lo + hi) / 2
    }

    /** The trades as cash flows, ending with today's value of what is still held. */
    fun flows(trades: List<Trade>, valueNow: Double, today: LocalDate): List<Pair<LocalDate, Double>> =
        trades.map { it.date to (if (it.buy) -1 else 1) * it.quantity * it.price } + (today to valueNow)

    /**
     * The same cash flows put into the Nifty instead: each buy buys index units at that
     * day's close and each sale sells the rupee amount, so the comparison is like for like.
     */
    fun benchmarkValue(trades: List<Trade>, closeOn: (LocalDate) -> Double?, closeNow: Double): Double? {
        var units = 0.0
        for (t in trades.sortedBy { it.date }) {
            val c = closeOn(t.date) ?: return null
            val amount = t.quantity * t.price
            units += if (t.buy) amount / c else -amount / c
        }
        return units * closeNow
    }

    // ---- Concentration and risk ----

    fun weights(values: Map<String, Double>): List<Weight> {
        val total = values.values.sum().takeIf { it > 0 } ?: return emptyList()
        return values.entries.map { Weight(it.key, it.value, it.value / total) }.sortedByDescending { it.value }
    }

    /** Herfindahl count: how many equal positions the portfolio is worth. */
    fun effectivePositions(weights: List<Weight>): Double? =
        weights.sumOf { it.share * it.share }.takeIf { it > 0 }?.let { 1 / it }

    fun returns(closes: List<Pair<Long, Double>>): Map<Long, Double> {
        val out = HashMap<Long, Double>()
        for (i in 1 until closes.size) {
            val prev = closes[i - 1].second
            if (prev > 0) out[closes[i].first] = closes[i].second / prev - 1
        }
        return out
    }

    /**
     * @param series per symbol, (day number, close) oldest first.
     * @param weights per symbol, summing to one.
     */
    fun risk(series: Map<String, List<Pair<Long, Double>>>, weights: Map<String, Double>, nifty: List<Pair<Long, Double>>): Risk {
        val r = series.mapValues { returns(it.value) }
        val n = returns(nifty)
        val days = n.keys.sorted().takeLast(250)
        val port = days.mapNotNull { d ->
            var sum = 0.0
            var w = 0.0
            for ((s, rs) in r) {
                val x = rs[d] ?: continue
                val ws = weights[s] ?: continue
                sum += ws * x
                w += ws
            }
            if (w < 0.5) null else d to sum / w
        }
        val pn = port.mapNotNull { (d, p) -> n[d]?.let { p to it } }
        val beta = if (pn.size < 60) null else {
            val mp = pn.map { it.first }.average()
            val mn = pn.map { it.second }.average()
            val cov = pn.sumOf { (it.first - mp) * (it.second - mn) }
            val varN = pn.sumOf { (it.second - mn) * (it.second - mn) }
            if (varN > 0) cov / varN else null
        }
        val vol = if (port.size < 60) null else stdev(port.map { it.second }) * sqrt(250.0) * 100
        val nVol = if (days.size < 60) null else stdev(days.mapNotNull { n[it] }) * sqrt(250.0) * 100
        return Risk(beta, vol, nVol, pairs(r, days).take(5))
    }

    /** Each pair's correlation over [days], the closest first; [r] is daily returns per symbol. */
    fun pairs(r: Map<String, Map<Long, Double>>, days: List<Long>): List<Triple<String, String, Double>> {
        val symbols = r.keys.sorted()
        val pairs = ArrayList<Triple<String, String, Double>>()
        for (i in symbols.indices) for (j in i + 1 until symbols.size) {
            val a = r.getValue(symbols[i])
            val b = r.getValue(symbols[j])
            val common = days.filter { it in a && it in b }
            if (common.size < 60) continue
            correlation(common.map { a.getValue(it) }, common.map { b.getValue(it) })?.let { pairs += Triple(symbols[i], symbols[j], it) }
        }
        return pairs.sortedByDescending { it.third }
    }

    fun correlation(a: List<Double>, b: List<Double>): Double? {
        if (a.size != b.size || a.size < 3) return null
        val ma = a.average()
        val mb = b.average()
        var cov = 0.0
        var va = 0.0
        var vb = 0.0
        for (i in a.indices) {
            cov += (a[i] - ma) * (b[i] - mb)
            va += (a[i] - ma) * (a[i] - ma)
            vb += (b[i] - mb) * (b[i] - mb)
        }
        return if (va > 0 && vb > 0) cov / sqrt(va * vb) else null
    }

    private fun stdev(x: List<Double>): Double {
        val m = x.average()
        return sqrt(x.sumOf { (it - m) * (it - m) } / (x.size - 1).coerceAtLeast(1))
    }

    // ---- Storage ----

    fun encode(trades: List<Trade>): String = trades.joinToString("\n") { "${it.symbol}|${it.date}|${if (it.buy) "B" else "S"}|${it.quantity}|${it.price}" }

    fun decode(raw: String?): List<Trade> = raw.orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('|')
        if (p.size != 5) return@mapNotNull null
        Trade(
            SymbolRenames.current(p[0]), runCatching { LocalDate.parse(p[1]) }.getOrNull() ?: return@mapNotNull null, p[2] == "B",
            p[3].toDoubleOrNull() ?: return@mapNotNull null, p[4].toDoubleOrNull() ?: return@mapNotNull null,
        )
    }.toList()
}
