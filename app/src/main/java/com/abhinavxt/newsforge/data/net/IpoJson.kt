package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.ipo.IpoRaw
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Walks investorgain's and NSE's IPO responses into the string maps `IpoParser` reads.
 *
 * Thin on purpose, like [NseJson]: the judgement is in the pure parser, and this only
 * knows the envelopes. Every value becomes its string form; JSON null becomes null.
 */
object IpoJson {

    /** The GMP board's `reportTableData`, or null when the response is an error. */
    fun board(bytes: ByteArray): List<Map<String, String?>>? = try {
        JSONObject(bytes.decodeToString()).optJSONArray("reportTableData")?.let(::rows)
    } catch (e: JSONException) {
        null
    }

    /**
     * A detail response: `ipoData[0]` as the main record, and every array of records at
     * the top level or one object down (`biddingData.ipoBiddingData`) by its key.
     */
    fun detail(bytes: ByteArray): IpoRaw? = try {
        val root = JSONObject(bytes.decodeToString())
        val main = root.optJSONArray("ipoData")?.optJSONObject(0)?.let(::flat)
        if (main == null) {
            null
        } else {
            val lists = LinkedHashMap<String, List<Map<String, String?>>>()
            fun collect(obj: JSONObject) {
                for (key in obj.keys()) {
                    val array = obj.optJSONArray(key) ?: continue
                    if (array.length() > 0 && array.optJSONObject(0) != null) lists.putIfAbsent(key, rows(array))
                }
            }
            collect(root)
            for (key in root.keys()) root.optJSONObject(key)?.let(::collect)
            IpoRaw(main, lists)
        }
    } catch (e: JSONException) {
        null
    }

    /** NSE's lists: a bare array, or one wrapped in `dataList` or `data`. */
    fun nseRows(bytes: ByteArray): List<Map<String, String?>>? = try {
        val text = bytes.decodeToString().trim()
        when {
            text.startsWith("[") -> rows(JSONArray(text))
            text.startsWith("{") -> JSONObject(text).let { o ->
                (o.optJSONArray("dataList") ?: o.optJSONArray("data") ?: o.optJSONArray("bidDetails"))?.let(::rows)
            }
            else -> null
        }
    } catch (e: JSONException) {
        null
    }

    private fun rows(array: JSONArray): List<Map<String, String?>> =
        (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::flat) }

    private fun flat(obj: JSONObject): Map<String, String?> {
        val out = LinkedHashMap<String, String?>()
        for (key in obj.keys()) {
            val v = obj.opt(key)
            out[key] = if (v == null || v == JSONObject.NULL) null else v.toString()
        }
        return out
    }
}
