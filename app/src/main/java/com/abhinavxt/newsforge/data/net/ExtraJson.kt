package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.feed.FeedParseException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * JSON to flat rows for the sources outside the feeds: CNBC's quote service, NSE's ETF,
 * insider, SAST and pledge lists, and mfapi.in's fund records.
 *
 * Rows of strings, the same shape [NseJson] hands the parsers, so that everything past this
 * file is plain Kotlin a JVM test can feed from a fixture.
 */
object ExtraJson {

    /** CNBC `restQuote`: `FormattedQuoteResult.FormattedQuote[]`. */
    fun cnbcQuotes(bytes: ByteArray): List<Map<String, String?>> = parse(bytes) { root ->
        val list = (root as? JSONObject)?.optJSONObject("FormattedQuoteResult")?.optJSONArray("FormattedQuote")
        rows(list)
    }

    /** CNBC's chart history: `barData.priceBars[]`. */
    fun cnbcBars(bytes: ByteArray): List<Map<String, String?>> = parse(bytes) { root ->
        rows((root as? JSONObject)?.optJSONObject("barData")?.optJSONArray("priceBars"))
    }

    /** Any NSE list response: a bare array, or an object whose `data` is one. Without it, the answer is an error. */
    fun nseList(bytes: ByteArray): List<Map<String, String?>> = parse(bytes) { root ->
        when (root) {
            is JSONArray -> rows(root)
            is JSONObject -> rows(root.optJSONArray("data") ?: throw FeedParseException("NSE answered without data"))
            else -> emptyList()
        }
    }

    /** The top-level scalars of an NSE list response: its timestamp, totals, NAV date. */
    fun nseMeta(bytes: ByteArray): Map<String, String?> = parse(bytes) { root ->
        val obj = root as? JSONObject ?: return@parse emptyMap()
        obj.keys().asSequence()
            .filter { obj.opt(it) !is JSONArray && obj.opt(it) !is JSONObject }
            .associateWith { if (obj.isNull(it)) null else obj.get(it).toString() }
    }

    /** mfapi.in `/mf/search`: a bare array of `{schemeCode, schemeName}`. */
    fun fundSearch(bytes: ByteArray): List<Map<String, String?>> = parse(bytes) { rows(it as? JSONArray) }

    /** mfapi.in `/mf/{code}`: `meta` as one row, `data` as dated NAV rows, newest first. */
    fun fundHistory(bytes: ByteArray): Pair<Map<String, String?>, List<Map<String, String?>>> = parse(bytes) { root ->
        val obj = root as? JSONObject ?: return@parse emptyMap<String, String?>() to emptyList()
        (obj.optJSONObject("meta")?.let(::flat) ?: emptyMap()) to rows(obj.optJSONArray("data"))
    }

    private fun <T> parse(bytes: ByteArray, read: (Any?) -> T): T {
        val text = bytes.toString(Charsets.UTF_8).trim()
        if (!text.startsWith("{") && !text.startsWith("[")) throw FeedParseException("Response is not JSON")
        return try {
            read(if (text.startsWith("[")) JSONArray(text) else JSONObject(text))
        } catch (e: JSONException) {
            throw FeedParseException("Not valid JSON: ${e.message}", e)
        }
    }

    private fun rows(array: JSONArray?): List<Map<String, String?>> {
        array ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::flat) }
    }

    private fun flat(obj: JSONObject): Map<String, String?> {
        val out = HashMap<String, String?>()
        for (key in obj.keys()) {
            val value = obj.opt(key)
            if (value is JSONArray || value is JSONObject) continue
            out[key] = if (obj.isNull(key)) null else value.toString()
        }
        return out
    }
}
