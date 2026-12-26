package com.abhinavxt.newsforge.core.filings

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** What one stock's insider filings, takeover-code deals and pledge said. */
data class InsiderRead(
    val trades: List<InsiderTrade>,
    val sast: List<SastDeal>,
    val pledge: PledgeReading?,
    /** Every request behind it was answered. */
    val complete: Boolean,
)

/** One day's complete reads as text, so that restarting the app does not ask NSE again. */
object InsiderReads {

    fun encode(day: String, reads: Map<String, InsiderRead>): String {
        val all = JSONObject()
        reads.forEach { (symbol, r) ->
            val o = JSONObject()
                .put("t", JSONArray(r.trades.map { t ->
                    JSONObject().put("symbol", t.symbol).put("company", t.company).put("person", t.person).put("category", t.category)
                        .putOpt("buy", t.buy).put("transaction", t.transaction).putOpt("shares", t.shares).putOpt("value", t.valueRupees)
                        .putOpt("after", t.holdingAfterPercent).put("mode", t.mode).putOpt("date", t.tradeDate?.toString())
                        .putOpt("filed", t.filedAtMillis).putOpt("link", t.link)
                }))
                .put("s", JSONArray(r.sast.map { d ->
                    JSONObject().put("symbol", d.symbol).put("company", d.company).put("acquirer", d.acquirer).put("acquisition", d.acquisition)
                        .putOpt("shares", d.shares).putOpt("after", d.afterPercent).putOpt("change", d.changePercent).put("mode", d.mode)
                        .put("promoter", d.promoter).putOpt("filed", d.filedAtMillis).putOpt("link", d.link)
                }))
            r.pledge?.let { p ->
                o.put("p", JSONObject().put("company", p.company).putOpt("held", p.promoterHoldingPercent).putOpt("pledged", p.pledgedPercent).putOpt("asOf", p.asOf))
            }
            all.put(symbol, o)
        }
        return JSONObject().put("day", day).put("reads", all).toString()
    }

    /** Empty for another day's text, or a damaged one. */
    fun decode(text: String?, day: String): Map<String, InsiderRead> = runCatching {
        val root = JSONObject(text!!)
        if (root.getString("day") != day) return emptyMap()
        val all = root.getJSONObject("reads")
        all.keys().asSequence().associateWith { symbol ->
            val o = all.getJSONObject(symbol)
            InsiderRead(
                trades = o.getJSONArray("t").objects().map { t ->
                    InsiderTrade(
                        t.getString("symbol"), t.getString("company"), t.getString("person"), t.getString("category"),
                        if (t.has("buy")) t.getBoolean("buy") else null, t.getString("transaction"), t.long("shares"), t.double("value"),
                        t.double("after"), t.getString("mode"), t.string("date")?.let(LocalDate::parse), t.long("filed"), t.string("link"),
                    )
                },
                sast = o.getJSONArray("s").objects().map { d ->
                    SastDeal(
                        d.getString("symbol"), d.getString("company"), d.getString("acquirer"), d.getBoolean("acquisition"), d.long("shares"),
                        d.double("after"), d.double("change"), d.getString("mode"), d.getBoolean("promoter"), d.long("filed"), d.string("link"),
                    )
                },
                pledge = o.optJSONObject("p")?.let { p -> PledgeReading(p.getString("company"), p.double("held"), p.double("pledged"), p.string("asOf")) },
                complete = true,
            )
        }
    }.getOrDefault(emptyMap())

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun JSONObject.string(key: String) = if (has(key)) getString(key) else null
    private fun JSONObject.long(key: String) = if (has(key)) getLong(key) else null
    private fun JSONObject.double(key: String) = if (has(key)) getDouble(key) else null
}
