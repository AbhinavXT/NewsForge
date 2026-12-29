package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences

/**
 * The price alerts set on a share before it was renamed and split up, whose levels the reader
 * should look at again. Kept here so that the database needs no new column.
 */
class SplitAlerts(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("split_alerts", Context.MODE_PRIVATE))

    fun ids(): Set<Long> = prefs.getStringSet(KEY, null).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    /** Throws when the disk does not take it, so that the alerts are not renamed unmarked. */
    fun add(ids: List<Long>) {
        val all = prefs.getStringSet(KEY, null).orEmpty() + ids.map(Long::toString)
        check(prefs.edit().putStringSet(KEY, all).commit()) { "Not written" }
    }

    private companion object {
        const val KEY = "check_level"
    }
}
