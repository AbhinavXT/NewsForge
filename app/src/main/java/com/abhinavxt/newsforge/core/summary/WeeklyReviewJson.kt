package com.abhinavxt.newsforge.core.summary

import com.abhinavxt.newsforge.core.ipo.IpoBoard
import com.abhinavxt.newsforge.core.notify.AlertType
import com.abhinavxt.newsforge.core.portfolio.PriceAction
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** A [WeeklyReview] as one JSON object, so that the screen can show the one that was announced. */
object WeeklyReviewJson {

    /** The most entries any list is written with. */
    const val MAX_ITEMS = 500

    fun encode(r: WeeklyReview): String = JSONObject()
        .put("weekOf", r.weekOf.toString())
        .put("hasStocks", r.hasStocks)
        .put("hasHoldings", r.hasHoldings)
        .put("moves", list(r.moves, ::move))
        .put("gainers", list(r.gainers, ::move))
        .put("losers", list(r.losers, ::move))
        .put("notPriced", strings(r.notPriced))
        .putOpt("pricedTo", r.pricedTo?.toString())
        .putOpt("holdings", r.holdings?.let { JSONObject().put("percent", it.percent).put("priced", it.priced).put("leftOut", strings(it.leftOut)) })
        .put(
            "alerts",
            JSONObject()
                .put("total", r.alerts.total)
                .put("counts", list(r.alerts.counts) { (type, n) -> JSONObject().put("type", type.name).put("n", n) })
                .put("latest", list(r.alerts.latest) { JSONObject().put("at", it.at).put("type", it.type.name).put("symbols", strings(it.symbols)).put("title", it.title) })
                .putOpt("since", r.alerts.since?.toString()),
        )
        .put("results", list(r.ahead.results) { JSONObject().put("symbol", it.symbol).put("date", it.date.toString()) })
        .put(
            "exDates",
            list(r.ahead.exDates) {
                JSONObject().put("symbol", it.symbol).put("date", it.date.toString())
                    .putOpt("perShare", it.perShare).putOpt("action", it.action?.name).put("atLeast", it.atLeast)
            },
        )
        .put("ipos", list(r.ahead.ipos) { JSONObject().put("name", it.name).put("date", it.date.toString()).put("opens", it.opens).put("board", it.board.name) })
        .toString()

    /** Null for text that is damaged. An alert of a kind this version does not know is left out. */
    fun decode(text: String): WeeklyReview? = runCatching {
        val o = JSONObject(text)
        val alerts = o.getJSONObject("alerts")
        WeeklyReview(
            weekOf = o.date("weekOf"),
            hasStocks = o.getBoolean("hasStocks"),
            hasHoldings = o.optBoolean("hasHoldings", o.has("holdings")),
            moves = o.objects("moves", ::move),
            gainers = o.objects("gainers", ::move),
            losers = o.objects("losers", ::move),
            notPriced = o.strings("notPriced"),
            pricedTo = if (o.has("pricedTo")) o.date("pricedTo") else null,
            holdings = o.optJSONObject("holdings")?.let { HoldingsMove(it.getDouble("percent"), it.getInt("priced"), it.strings("leftOut")) },
            alerts = WeekAlerts(
                total = alerts.getInt("total"),
                counts = alerts.objects("counts") { c -> type(c)?.let { it to c.getInt("n") } }.filterNotNull(),
                latest = alerts.objects("latest") { a -> type(a)?.let { RungAlert(a.getLong("at"), it, a.strings("symbols"), a.getString("title")) } }.filterNotNull(),
                since = if (alerts.has("since")) alerts.date("since") else null,
            ),
            ahead = WeekAhead(
                results = o.objects("results") { AheadResults(it.getString("symbol"), it.date("date")) },
                exDates = o.objects("exDates") {
                    AheadExDate(
                        symbol = it.getString("symbol"),
                        date = it.date("date"),
                        perShare = if (it.has("perShare")) it.getDouble("perShare") else null,
                        action = if (it.has("action")) PriceAction.valueOf(it.getString("action")) else null,
                        atLeast = it.getBoolean("atLeast"),
                    )
                },
                ipos = o.objects("ipos") { AheadIpo(it.getString("name"), it.date("date"), it.getBoolean("opens"), IpoBoard.valueOf(it.getString("board"))) },
            ),
        )
    }.getOrNull()

    private fun move(m: WeekMove) = JSONObject().put("symbol", m.symbol).put("percent", m.percent).put("from", m.from.toString()).put("partial", m.partial)

    private fun move(o: JSONObject) = WeekMove(o.getString("symbol"), o.getDouble("percent"), o.date("from"), o.getBoolean("partial"))

    private fun <T> list(items: List<T>, one: (T) -> JSONObject) = JSONArray(items.take(MAX_ITEMS).map(one))

    private fun strings(items: List<String>) = JSONArray(items.take(MAX_ITEMS))

    private fun JSONObject.date(key: String): LocalDate = LocalDate.parse(getString(key))

    private fun JSONObject.strings(key: String): List<String> = getJSONArray(key).let { a -> (0 until a.length()).map(a::getString) }

    private fun <T> JSONObject.objects(key: String, one: (JSONObject) -> T): List<T> =
        getJSONArray(key).let { a -> (0 until a.length()).map { one(a.getJSONObject(it)) } }

    private fun type(o: JSONObject): AlertType? = AlertType.entries.firstOrNull { it.name == o.getString("type") }
}
