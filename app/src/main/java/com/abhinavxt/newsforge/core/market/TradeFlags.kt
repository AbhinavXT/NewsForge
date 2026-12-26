package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import java.util.Locale

/**
 * The exchange's restrictions and day-old facts about each stock, from NSE's daily files.
 *
 * Everything a buyer should know before clicking buy that the price itself does not say:
 * whether the stock is in the F&O ban (no fresh positions in its derivatives), under
 * additional surveillance (higher margins, and often a stock that has run on thin
 * buying), how wide its circuit band is, and how much of yesterday's volume was actually
 * delivered rather than flipped within the day.
 */
data class TradeFlags(
    val fnoBan: Set<String> = emptySet(),
    /** Symbol to its price band, in per cent; stocks with no band are absent. */
    val priceBands: Map<String, Double> = emptyMap(),
    /** Symbol to the surveillance stage NSE lists, e.g. "STASM Stage I". */
    val surveillance: Map<String, String> = emptyMap(),
    /** Symbol to the last session's delivery percentage. */
    val delivery: Map<String, Double> = emptyMap(),
    val deliveryDate: String? = null,
    /** F&O stock to its open interest as a share of the market-wide limit, per cent. */
    val limitUse: Map<String, Double> = emptyMap(),
    val fetchedAtMillis: Long = 0L,
)

enum class WarningLevel { CAUTION, DANGER }

data class BuyerWarning(val label: String, val detail: String, val level: WarningLevel)

object TradeFlagParser {

    /** `fo_secban.csv`: a title line, then `n,SYMBOL` lines. */
    fun fnoBan(csv: String): Set<String> = csv.lineSequence()
        .drop(1)
        .mapNotNull { line -> line.split(',').getOrNull(1)?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } }
        .toSet()

    /** `sec_list.csv`: Symbol, Series, Security Name, Band, Remarks. Equity series only. */
    fun priceBands(csv: String): Map<String, Double> {
        val out = HashMap<String, Double>()
        for (line in csv.lineSequence().drop(1)) {
            val f = splitCsv(line)
            if (f.size < 4) continue
            val series = f[1].trim().uppercase(Locale.US)
            if (series != "EQ" && series != "BE" && series != "BZ") continue
            val band = f[3].trim().toDoubleOrNull() ?: continue
            out[f[0].trim().uppercase(Locale.US)] = band
        }
        return out
    }

    /** `sec_bhavdata_full_DDMMYYYY.csv`: SYMBOL, SERIES, …, DELIV_PER last. EQ and BE rows; a stock in both keeps EQ. */
    fun delivery(csv: String): Map<String, Double> {
        val lines = csv.lineSequence().iterator()
        if (!lines.hasNext()) return emptyMap()
        val header = lines.next().split(',').map { it.trim().uppercase(Locale.US) }
        val symbolAt = header.indexOf("SYMBOL")
        val seriesAt = header.indexOf("SERIES")
        val deliveryAt = header.indexOf("DELIV_PER")
        if (symbolAt < 0 || deliveryAt < 0) return emptyMap()
        val out = HashMap<String, Double>()
        while (lines.hasNext()) {
            val f = lines.next().split(',')
            if (f.size <= deliveryAt) continue
            val series = if (seriesAt >= 0) f[seriesAt].trim() else "EQ"
            if (series != "EQ" && (series != "BE" || f[symbolAt].trim().uppercase(Locale.US) in out)) continue
            val value = f[deliveryAt].trim().toDoubleOrNull() ?: continue
            out[f[symbolAt].trim().uppercase(Locale.US)] = value
        }
        return out
    }

    /** `reportASM` rows, flattened: symbol and its stage description. */
    fun surveillance(rows: List<Map<String, String?>>): Map<String, String> =
        rows.mapNotNull { row ->
            val symbol = row["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val code = row["survCode"]?.substringBefore('(')?.trim()
            val stage = row["asmSurvIndicator"]?.trim()
            symbol to listOfNotNull(code?.takeIf { it.isNotEmpty() } ?: stage).joinToString(" ").ifEmpty { "ASM" }
        }.toMap()

    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quoted = false
        for (c in line) {
            when {
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> {
                    out += current.toString()
                    current.clear()
                }
                else -> current.append(c)
            }
        }
        out += current.toString()
        return out
    }
}

object BuyerWarnings {

    /** Within this many per cent of a circuit limit, a stock can freeze with you in it. */
    const val NEAR_CIRCUIT_PERCENT = 2.0

    /** A warning when the live price is close to its upper or lower circuit. */
    fun circuit(snapshot: com.abhinavxt.newsforge.core.quote.SymbolSnapshot?): List<BuyerWarning> {
        snapshot ?: return emptyList()
        val up = snapshot.toUpperCircuitPercent
        val down = snapshot.toLowerCircuitPercent
        return when {
            up != null && up <= NEAR_CIRCUIT_PERCENT -> listOf(
                BuyerWarning(
                    "Near upper circuit",
                    String.format(java.util.Locale.US, "%.1f %% below its limit of ₹%,.2f: buyers can get stuck at the top.", up, snapshot.bandHigh),
                    WarningLevel.DANGER,
                )
            )
            down != null && down <= NEAR_CIRCUIT_PERCENT -> listOf(
                BuyerWarning(
                    "Near lower circuit",
                    String.format(java.util.Locale.US, "%.1f %% above its limit of ₹%,.2f: it can freeze with no buyers.", down, snapshot.bandLow),
                    WarningLevel.DANGER,
                )
            )
            else -> emptyList()
        }
    }

    /** Results this close are a coin toss held overnight, whatever the chart says. */
    const val EVENT_DAYS = 2L
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** Bands at or below this are tight enough to lock a trader in. */
    const val TIGHT_BAND = 5.0

    fun of(
        symbol: String,
        flags: TradeFlags,
        events: List<UpcomingEvent>,
        nowMillis: Long,
    ): List<BuyerWarning> {
        val out = ArrayList<BuyerWarning>()
        if (symbol in flags.fnoBan) {
            out += BuyerWarning(
                "F&O ban", "Above 95 % of its open-interest limit: only closing trades in its derivatives.",
                WarningLevel.DANGER,
            )
        } else {
            flags.limitUse[symbol]?.takeIf { it >= Derivatives.NEAR_BAN_PERCENT }?.let { used ->
                out += BuyerWarning(
                    "Near F&O ban",
                    String.format(Locale.US, "Open interest at %.0f %% of its limit; at 95 %% only closing trades are allowed.", used),
                    WarningLevel.CAUTION,
                )
            }
        }
        flags.surveillance[symbol]?.let { stage ->
            out += BuyerWarning(
                "Surveillance", "$stage — higher margins, and often a thinly bought run-up.",
                WarningLevel.DANGER,
            )
        }
        flags.priceBands[symbol]?.let { band ->
            if (band <= TIGHT_BAND) {
                out += BuyerWarning(
                    "${band.toInt()} % circuit", "It can lock at the limit and leave you unable to exit.",
                    WarningLevel.CAUTION,
                )
            }
        }
        val soon = events.filter { event ->
            event.symbol == symbol &&
                event.type in setOf(EventType.RESULTS, EventType.BOARD_MEETING, EventType.CORPORATE_ACTION) &&
                event.dateMillis >= nowMillis - DAY_MS &&
                event.dateMillis <= nowMillis + EVENT_DAYS * DAY_MS
        }
        for (event in soon) {
            out += BuyerWarning(
                event.type.label, "${event.title} — gap risk if held across it.",
                if (event.type == EventType.RESULTS) WarningLevel.DANGER else WarningLevel.CAUTION,
            )
        }
        return out
    }
}
