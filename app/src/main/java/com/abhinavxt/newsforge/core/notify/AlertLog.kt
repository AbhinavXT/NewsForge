package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import org.json.JSONArray
import org.json.JSONObject

/** One notification the app posted: when, what kind, which stocks and its short title. Nothing of the reader's account. */
data class LoggedAlert(val at: Long, val type: AlertType, val symbols: List<String>, val title: String)

/** How many of each kind rang in a span, and the latest few of them, newest first. */
data class AlertWeek(val counts: Map<AlertType, Int>, val latest: List<LoggedAlert>)

/** The record of notifications, a JSON object a line. */
object AlertLog {

    const val KEEP_DAYS = 35
    const val MAX_ENTRIES = 1000
    const val MAX_TITLE = 120
    const val MAX_SYMBOLS = 10
    private const val LATEST = 5
    private const val DAY_MILLIS = 24 * 60 * 60 * 1000L

    fun entry(at: Long, type: AlertType, symbols: List<String>, title: String) =
        LoggedAlert(at, type, symbols.distinct().take(MAX_SYMBOLS), title.substringBefore('\n').take(MAX_TITLE))

    fun encode(a: LoggedAlert): String =
        JSONObject().put("at", a.at).put("k", a.type.name).put("s", JSONArray(a.symbols)).put("t", a.title).toString()

    /** Null for a line that is cut short, damaged, or of a kind this version does not know. */
    fun decode(line: String): LoggedAlert? = runCatching {
        val o = JSONObject(line)
        val s = o.getJSONArray("s")
        LoggedAlert(o.getLong("at"), AlertType.valueOf(o.getString("k")), SymbolRenames.current((0 until s.length()).map(s::getString)), o.getString("t"))
    }.getOrNull()

    /** Those no older than [KEEP_DAYS], and of them no more than the newest [MAX_ENTRIES]. */
    fun prune(entries: List<LoggedAlert>, now: Long, keepDays: Int = KEEP_DAYS): List<LoggedAlert> =
        entries.filter { it.at >= now - keepDays * DAY_MILLIS }.takeLast(MAX_ENTRIES)

    /** [from] and [to] are both included. */
    fun week(entries: List<LoggedAlert>, from: Long, to: Long): AlertWeek {
        val within = entries.filter { it.at in from..to }
        return AlertWeek(within.groupingBy { it.type }.eachCount(), within.sortedByDescending { it.at }.take(LATEST))
    }
}
