package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** A screen that can be pinned; [id] is what is stored. */
enum class PinScreen(val id: String, val label: String) {
    SCANS("scans", "Scans"),
    BOARD("board", "F&O board"),
    IPOS("ipos", "IPOs"),
    PAPER("paper", "Paper trading"),
    ASK("ask", "Ask NewsForge"),
    TODAY("today", "Today"),
    RESEARCH("research", "Research"),
    LISTS("lists", "Lists"),
    TOOLS("tools", "Tools"),
    HEATMAP("heatmap", "Heatmap"),
    OPTIONS("options", "Options"),
    EARNINGS("earnings", "Results"),
    FLOWS("flows", "FII and DII flows"),
    PORTFOLIO_XRAY("xray", "Portfolio X-ray"),
    JOURNAL("journal", "Journal"),
    MORNING_BRIEF("brief", "Morning brief"),
    SWINGS("swings", "Swing ideas"),
    VALUE("value", "Value ideas"),
    CALENDAR("calendar", "Calendar"),
}

/** A shortcut on the home page. [key] tells two pins of the same thing apart from different ones. */
sealed interface HomePin {
    val key: String

    data class Screen(val screen: PinScreen) : HomePin {
        override val key get() = "screen:${screen.id}"
    }

    /** A saved scan, by [com.abhinavxt.newsforge.core.scan.ScanRule.id]. */
    data class Scan(val ruleId: String) : HomePin {
        override val key get() = "scan:$ruleId"
    }

    /** By [com.abhinavxt.newsforge.core.lists.NamedList.id], so a rename keeps it. */
    data class NamedList(val listId: String) : HomePin {
        override val key get() = "list:$listId"
    }

    /** Make one with [HomePins.stock], which checks the symbol. [kept] is a newer build's row for it, written back whole. */
    data class Stock(val symbol: String, val kept: String? = null) : HomePin {
        override val key get() = "stock:$symbol"
    }

    /** A newer build's pin, kept as [stored] so saving does not erase it; not drawn. */
    data class Unknown(val stored: String) : HomePin {
        override val key get() = stored
    }
}

/** The rules for the pinned shortcuts and how they are stored. */
object HomePins {
    const val MAX_PINS = 12
    const val MAX_STOCK_PINS = 8

    private val SYMBOL = Regex("[A-Z0-9&-]{1,20}")

    /** The pin for [raw] as a stock symbol, or null when it cannot be one. */
    fun stock(raw: String): HomePin.Stock? =
        raw.trim().uppercase(Locale.US).takeIf(SYMBOL::matches)?.let { HomePin.Stock(SymbolRenames.current(it)) }

    /** What [pin] is called; null for a scan or list that is gone, or a pin this build cannot read. */
    fun name(pin: HomePin, scanName: (String) -> String?, listName: (String) -> String?): String? = when (pin) {
        is HomePin.Screen -> pin.screen.label
        is HomePin.Scan -> scanName(pin.ruleId)
        is HomePin.NamedList -> listName(pin.listId)
        is HomePin.Stock -> pin.symbol
        is HomePin.Unknown -> null
    }

    /** The pins this build can draw, in order. */
    fun shown(pins: List<HomePin>): List<HomePin> = pins.filter { it !is HomePin.Unknown }

    /** Why [pin] cannot be added to [pins]; null when it can. Unknown pins take up no room. */
    fun refusal(pins: List<HomePin>, pin: HomePin): String? = when {
        pin is HomePin.Stock && stock(pin.symbol)?.symbol != pin.symbol -> "That is not a stock symbol."
        pins.any { it.key == pin.key } -> "Already pinned."
        shown(pins).size >= MAX_PINS -> "Home holds at most $MAX_PINS shortcuts. Remove one to add another."
        pin is HomePin.Stock && pins.count { it is HomePin.Stock } >= MAX_STOCK_PINS ->
            "Home holds at most $MAX_STOCK_PINS stocks. Remove one to add another."
        else -> null
    }

    /** [pins] with [pin] last, or unchanged when [refusal] has a reason. */
    fun pin(pins: List<HomePin>, pin: HomePin): List<HomePin> =
        if (refusal(pins, pin) == null) pins + pin else pins

    fun unpin(pins: List<HomePin>, key: String): List<HomePin> = pins.filterNot { it.key == key }

    /** The pin [key] swapped with the drawn one before or after it; unchanged at either end. */
    fun move(pins: List<HomePin>, key: String, up: Boolean): List<HomePin> {
        val rows = pins.map { HomeItem(it.key) }
        val moved = HomeLayout.move(rows, key, up, shown(pins).map { it.key })
        val byKey = pins.associateBy { it.key }
        return moved.map { byKey.getValue(it.id) }
    }

    fun encode(pins: List<HomePin>): JSONArray = JSONArray(
        pins.map { pin ->
            when (pin) {
                is HomePin.Screen -> JSONObject().put("screen", pin.screen.id)
                is HomePin.Scan -> JSONObject().put("scan", pin.ruleId)
                is HomePin.NamedList -> JSONObject().put("list", pin.listId)
                is HomePin.Stock -> pin.kept?.let(::JSONObject) ?: JSONObject().put("stock", pin.symbol)
                is HomePin.Unknown -> JSONObject(pin.stored)
            }
        },
    )

    /**
     * Rows that are not objects are dropped and repeats are read once. The caps are not applied
     * here, so a layout from a build that allows more keeps them all.
     */
    fun decode(stored: JSONArray?): List<HomePin> =
        (0 until (stored?.length() ?: 0))
            .mapNotNull { stored!!.optJSONObject(it)?.let(::read) }
            .distinctBy { it.key }

    // A kind is read only when it is all the row says, so that a newer build's extra fields are kept.
    // A stock is the exception: unread, it could be pinned a second time and would miss the stock cap.
    private fun read(row: JSONObject): HomePin {
        val kind = if (row.length() == 1) row.keys().next() else null
        val value = kind?.let { row.opt(it) as? String }?.takeIf { it.isNotBlank() }
        val pin = if (value == null) null else when (kind) {
            "screen" -> PinScreen.entries.firstOrNull { it.id == value }?.let { HomePin.Screen(it) }
            "scan" -> HomePin.Scan(value)
            "list" -> HomePin.NamedList(value)
            "stock" -> stock(value)
            else -> null
        }
        return pin
            ?: (row.opt("stock") as? String)?.let(::stock)?.copy(kept = row.toString())
            ?: HomePin.Unknown(row.toString())
    }
}
