package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.desk.DeskAlertRule
import com.abhinavxt.newsforge.core.desk.DeskBrief
import com.abhinavxt.newsforge.core.desk.DeskLogResult
import com.abhinavxt.newsforge.core.desk.DeskTrade
import com.abhinavxt.newsforge.core.desk.Dossier
import com.abhinavxt.newsforge.core.desk.DossierCard
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads the desk's HTTP answers (TickerForge `app/nfapi.py`).
 *
 * Lenient on purpose: a field the desk leaves out, or a card it adds, must never cost the
 * rest of the answer. Unlike the ntfy payloads these may use arrays — they never pass
 * through the flattener.
 */
object TickerForgeJson {

    fun dossier(text: String): Dossier {
        val root = JSONObject(text)
        val cards = root.optJSONArray("cards").objects().mapNotNull { c ->
            val id = c.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            DossierCard(
                id = id,
                title = c.optString("title", id),
                headline = c.optStringOrNull("headline"),
                tone = DossierCard.Tone.of(c.optStringOrNull("tone")),
                rows = c.optJSONArray("rows").arrays().mapNotNull { row ->
                    if (row.length() < 2) null else row.optString(0) to row.optString(1)
                },
                note = c.optStringOrNull("note"),
            )
        }
        val alerts = root.optJSONArray("alerts").objects().map { a ->
            DeskAlertRule(a.optLong("id"), a.optString("label"), a.optStringOrNull("kind"))
        }
        val trades = root.optJSONArray("trades").objects().map { t ->
            DeskTrade(
                id = t.optLong("id"),
                side = t.optString("side", "long"),
                entry = t.optDouble("entry", 0.0),
                stop = t.optDoubleOrNull("stop"),
                target = t.optDoubleOrNull("target"),
                quantity = t.optInt("qty"),
                tag = t.optStringOrNull("tag"),
            )
        }
        val errors = root.optJSONObject("errors")?.let { e ->
            e.keys().asSequence().associateWith { e.optString(it) }
        }.orEmpty()
        return Dossier(
            symbol = root.optString("symbol"),
            name = root.optString("name"),
            atMillis = root.optLong("ts") * 1000,
            session = root.optBoolean("session"),
            cards = cards,
            alerts = alerts,
            trades = trades,
            errors = errors,
        )
    }

    fun brief(text: String): DeskBrief {
        val root = JSONObject(text)
        return DeskBrief(
            atMillis = root.optLong("ts") * 1000,
            sections = root.optJSONArray("sections").objects().map { s ->
                val lines = s.optJSONArray("lines")
                DeskBrief.Section(
                    id = s.optString("id"),
                    lines = (0 until (lines?.length() ?: 0)).map { lines!!.optString(it) },
                )
            },
            failed = root.optJSONArray("failed").objects().map { it.optString("id") },
        )
    }

    fun logResult(text: String): DeskLogResult {
        val root = JSONObject(text)
        return DeskLogResult(
            tradeId = root.optLong("id"),
            warnings = root.optJSONArray("warnings").objects().map {
                it.optStringOrNull("label") ?: it.optString("detail")
            },
        )
    }

    /** The detail of an error response, which FastAPI sends as `{"detail": "..."}`. */
    fun detail(text: String): String? =
        runCatching { JSONObject(text).optStringOrNull("detail") }.getOrNull()

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONArray?.arrays(): List<JSONArray> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONArray(it) }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.optDoubleOrNull(key: String): Double? =
        if (isNull(key) || !has(key)) null else optDouble(key).takeIf { !it.isNaN() }
}
