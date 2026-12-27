package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.portfolio.PriceAction
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

enum class ChangeKind { SCORE, RESULTS, PROMOTERS, INVESTORS, VALUE }

/** One thing that changed, as the sentence the reader sees, and when the app saw it. */
data class ResearchChange(val symbol: String, val kind: ChangeKind, val text: String, val seenAtMillis: Long)

/** What was last seen of one stock. A null is something never yet read. */
data class StockMemory(
    val symbol: String,
    /** When the newest page compared was read; an older copy of the page teaches nothing. */
    val pageAtMillis: Long = 0,
    val consolidated: Boolean = true,
    /** The newest results column, "Sep 2026". */
    val results: String? = null,
    /** The newest shareholding column. */
    val promoters: String? = null,
    /** The newest quarter's named holders. */
    val holders: LocalDate? = null,
    /** +1 above fair value, -1 below, 0 not yet clearly either; with the price and value it was last clearly there. */
    val side: Int = 0,
    val sidePrice: Double = 0.0,
    val sideValue: Double = 0.0,
)

/** The last close of a stock and its day. */
data class LastClose(val day: LocalDate, val price: Double)

/** What the phone holds about one stock now. */
data class StockReading(
    val page: Fundamentals,
    val holders: List<QuarterHolders> = emptyList(),
    val close: LastClose? = null,
    /** A split, bonus or the like since the page was read: its per-share figures and the close do not match. */
    val restated: Boolean = false,
)

/** Old memory and what is held now give the new memory and what changed. Unknown keeps the old memory. */
object ResearchChanges {
    const val KEPT_DAYS = 90L
    const val MAX_KEPT = 500
    private const val PROMOTER_MOVE = 0.5
    private const val INVESTOR_MOVE = 0.25
    private const val VALUE_MARGIN = 0.05
    /** A value or price moving less than this is not what took it across. */
    private const val MOVED = 0.01
    /** Older than this is not the last close. */
    private const val CLOSE_DAYS = 7L

    fun compare(before: StockMemory?, now: StockReading, today: LocalDate, atMillis: Long): Pair<StockMemory, List<ResearchChange>> {
        val page = now.page
        val changes = ArrayList<ResearchChange>()
        fun add(kind: ChangeKind, text: String) = changes.add(ResearchChange(page.symbol, kind, text, atMillis))
        var memory = before ?: StockMemory(page.symbol, consolidated = page.consolidated)
        if (page.fetchedAtMillis >= memory.pageAtMillis) {
            // The group's figures against the parent's own would read as a change that never happened.
            if (page.consolidated != memory.consolidated) memory = memory.copy(consolidated = page.consolidated, results = null, side = 0)
            memory = memory.copy(pageAtMillis = page.fetchedAtMillis)
            memory = results(memory, page) { add(ChangeKind.RESULTS, it) }
            memory = promoters(memory, page) { add(ChangeKind.PROMOTERS, it) }
            if (!now.restated) memory = value(memory, page, now.close?.takeIf { it.day >= today.minusDays(CLOSE_DAYS) }) { add(ChangeKind.VALUE, it) }
        }
        memory = investors(memory, now.holders) { add(ChangeKind.INVESTORS, it) }
        return memory to changes
    }

    private fun results(memory: StockMemory, page: Fundamentals, say: (String) -> Unit): StockMemory {
        val newest = page.quarters.lastOrNull() ?: return memory
        val profit = newest.netProfit ?: return memory
        val month = Periods.month(newest.period) ?: return memory
        val old = memory.results?.let(Periods::month)
        if (old != null && month <= old) return memory
        if (old != null) {
            val noun = Periods.noun(page.quarters)
            val reading = ResultReadings.of(page.quarters)
            val then = Periods.yearBefore(page.quarters, newest)
            say(
                if (reading != null && then?.netProfit != null) {
                    "${newest.period} $noun results: ${reading.text.replaceFirstChar { it.lowercase() }}. Profit ${crore(profit)}, against ${crore(then.netProfit)} in ${then.period}."
                } else {
                    "${newest.period} $noun results are in: profit ${crore(profit)}. There is no like period a year before to compare it with."
                },
            )
        }
        return memory.copy(results = newest.period)
    }

    private fun promoters(memory: StockMemory, page: Fundamentals, say: (String) -> Unit): StockMemory {
        val held = page.quarterlyHoldings["Promoters"].orEmpty().mapNotNull { (label, v) -> Periods.month(label)?.let { it to v } }.sortedBy { it.first }
        val (month, part) = held.lastOrNull() ?: return memory
        val old = memory.promoters?.let(Periods::month)
        if (old != null && month <= old) return memory
        if (old != null) {
            val (earlier, was) = held.getOrNull(held.size - 2) ?: return memory
            // The page prints two decimals; the sum of doubles must not turn 0.50 into 0.4999.
            if (Math.round(abs(part - was) * 100) >= PROMOTER_MOVE * 100) {
                val how = if (part > was) "up from" else "down from"
                val why = if (part > was) "" else " They sold, or new shares were issued."
                say("Promoters held ${percent(part)} in ${Periods.label(month)}, $how ${percent(was)} in ${Periods.label(earlier)}.$why")
            }
        }
        return memory.copy(promoters = Periods.label(month))
    }

    private fun investors(memory: StockMemory, quarters: List<QuarterHolders>, say: (String) -> Unit): StockMemory {
        val newest = quarters.maxByOrNull { it.quarter } ?: return memory
        val old = memory.holders
        if (old != null && newest.quarter <= old) return memory
        if (old != null) {
            // Without the quarter before, who came or went cannot be told.
            val previous = Shareholders.previous(quarters, newest) ?: return memory
            val now = quarter(newest.quarter)
            val then = quarter(previous.quarter)
            for (investor in Shareholders.KNOWN) {
                val c = Shareholders.positions(investor, mapOf(memory.symbol to quarters)).firstOrNull()?.change ?: continue
                val part = c.now
                val was = c.before
                when {
                    was == null -> say("${investor.name} is newly named with ${percent(part!!)} for the quarter to $now; not above 1% in $then.")
                    part == null -> say("${investor.name} is no longer named above 1% for the quarter to $now; held ${percent(was)} in $then.")
                    Math.round(abs(c.change!!) * 100) >= INVESTOR_MOVE * 100 ->
                        say("${investor.name} held ${percent(part)} for the quarter to $now, ${if (part > was) "up" else "down"} from ${percent(was)} in $then.")
                }
            }
        }
        return memory.copy(holders = newest.quarter)
    }

    private fun value(memory: StockMemory, page: Fundamentals, close: LastClose?, say: (String) -> Unit): StockMemory {
        if (close == null) return memory
        // A lender's and a loss-maker's fair value is not a sum worth ringing about.
        if ("Financing Profit" in page.statements) return memory
        val earned = page.statements["EPS in Rs"]?.values?.lastOrNull() ?: page.pe
        if (earned == null || earned <= 0) return memory
        val fair = Valuations.of(page)?.fair?.takeIf { it > 0 } ?: return memory
        val side = when {
            close.price >= fair * (1 + VALUE_MARGIN) -> 1
            close.price <= fair * (1 - VALUE_MARGIN) -> -1
            else -> return memory
        }
        if (memory.side != 0 && side != memory.side) {
            val price = abs(close.price - memory.sidePrice) / memory.sidePrice >= MOVED
            val value = abs(fair - memory.sideValue) / memory.sideValue >= MOVED
            val why = when {
                price && value -> "Both the price and the fair value moved."
                value -> "The fair value moved, not the price."
                else -> "The price moved, not the fair value."
            }
            say(
                "Price is now ${if (side > 0) "above" else "below"} fair value: ${rupees(close.price)} against about ${rupees(fair)} at the close of ${date(close.day)}. " +
                    "It was ${rupees(memory.sidePrice)} against ${rupees(memory.sideValue)}. $why Fair value is a sum on past accounts.",
            )
        }
        return memory.copy(side = side, sidePrice = close.price, sideValue = fair)
    }

    /** A score's change of band, as the daily check found it at the close of [day]. */
    fun score(change: StrengthChange, day: LocalDate, atMillis: Long): ResearchChange {
        val driver = change.driver?.let { " ${it.label} %+d drove it.".format(Locale.US, change.driverDelta) }.orEmpty()
        val text = "Buy score ${if (change.upgrade) "up" else "down"} from ${change.from.label} (${change.fromScore}) to ${change.to.label} (${change.toScore}) " +
            "after the close on ${date(day)}.$driver"
        return ResearchChange(change.symbol, ChangeKind.SCORE, text, atMillis)
    }

    /** True when one of [events] changed the price of a share between a week before the page was read and the close. */
    fun restated(events: List<PriceEvent>?): Boolean = events.orEmpty().any { it.action != PriceAction.RIGHTS }

    /** Newest first, within [KEPT_DAYS] and [MAX_KEPT]. */
    fun kept(changes: List<ResearchChange>, nowMillis: Long): List<ResearchChange> =
        changes.filter { it.seenAtMillis >= nowMillis - KEPT_DAYS * DAY_MS }.sortedByDescending { it.seenAtMillis }.take(MAX_KEPT)

    // ---- Storage: one line each ---------------------------------------------------------

    fun encode(m: StockMemory): String = JSONObject().put("m", m.symbol).put("at", m.pageAtMillis).put("c", m.consolidated)
        .putOpt("r", m.results).putOpt("p", m.promoters).putOpt("h", m.holders?.toString())
        .put("s", m.side).put("sp", m.sidePrice).put("sv", m.sideValue).toString()

    fun encode(c: ResearchChange): String = JSONObject().put("s", c.symbol).put("k", c.kind.name).put("t", c.text).put("at", c.seenAtMillis).toString()

    /** Null for a line that is not a memory, or is damaged. */
    fun memory(line: String): StockMemory? = runCatching {
        val o = JSONObject(line)
        StockMemory(
            o.getString("m"), o.getLong("at"), o.getBoolean("c"),
            o.optString("r").ifEmpty { null }, o.optString("p").ifEmpty { null }, o.optString("h").ifEmpty { null }?.let(LocalDate::parse),
            o.getInt("s"), o.getDouble("sp"), o.getDouble("sv"),
        )
    }.getOrNull()

    fun change(line: String): ResearchChange? = runCatching {
        val o = JSONObject(line)
        ResearchChange(o.getString("s"), ChangeKind.valueOf(o.getString("k")), o.getString("t"), o.getLong("at"))
    }.getOrNull()

    private fun crore(x: Double) = (if (x < 0) "-₹" else "₹") + "%,.0f crore".format(Locale.US, abs(x))
    private fun rupees(x: Double) = "₹" + (if (x < 100) "%,.2f" else "%,.0f").format(Locale.US, x)
    private fun percent(x: Double) = "%.2f%%".format(Locale.US, x)
    private fun quarter(end: LocalDate) = Periods.label(YearMonth.from(end))
    private fun date(day: LocalDate): String = DATE.format(day)

    private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
    private const val DAY_MS = 24L * 60 * 60 * 1000
}
