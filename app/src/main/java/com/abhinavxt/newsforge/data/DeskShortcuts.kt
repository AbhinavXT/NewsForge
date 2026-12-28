package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.desk.DeskPins
import com.abhinavxt.newsforge.core.desk.DeskSchedule
import com.abhinavxt.newsforge.core.desk.DeskShortcutList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Desk's pinned commands, one JSON string. They hold no secret, so unlike the `desk` preferences
 * they are in the phone's backup. Every change is committed and answers whether it was.
 */
class DeskShortcuts(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("desk_shortcuts", Context.MODE_PRIVATE))

    private val current = MutableStateFlow(decode(prefs.getString(KEY, null)))
    val state: StateFlow<DeskShortcutList> = current.asStateFlow()

    /** False when it could not be written. Writes to disk, so not for the main thread. */
    @Synchronized
    fun update(change: (DeskShortcutList) -> DeskShortcutList): Boolean {
        val next = change(current.value)
        if (next == current.value) return true
        val before = prefs.getString(KEY, null)
        if (!prefs.edit().putString(KEY, encode(next)).commit()) {
            // The memory copy changes even when the disk does not.
            prefs.edit().putString(KEY, before).apply()
            return false
        }
        current.value = next
        return true
    }

    fun export(): String = encode(current.value)

    /**
     * Adds the pins of a backup after the ones here, never removing any; returns how many were new.
     * Schedules are left out: nothing can yet say whether one is safe to run.
     */
    @Synchronized
    fun restore(raw: String): Int {
        val saved = decode(raw).pins
        val before = current.value.pins.size
        if (!update { list -> list.copy(pins = saved.fold(list.pins, DeskPins::add)) }) return 0
        return current.value.pins.size - before
    }

    private fun encode(list: DeskShortcutList): String = JSONObject()
        .put(PINS, JSONArray(list.pins))
        .put(
            SCHEDULES,
            JSONArray(list.schedules.map { JSONObject().put("id", it.id).put("line", it.line).put("minute", it.minuteOfDay).put("on", it.on) }),
        )
        .toString()

    /** Anything that does not read is left out, an entry at a time. */
    private fun decode(raw: String?): DeskShortcutList {
        val json = runCatching { JSONObject(raw.orEmpty()) }.getOrNull() ?: return DeskShortcutList()
        val pins = json.optJSONArray(PINS).entries().filterIsInstance<String>().fold(emptyList<String>(), DeskPins::add)
        val schedules = json.optJSONArray(SCHEDULES).entries().filterIsInstance<JSONObject>().mapNotNull {
            runCatching { DeskSchedule(it.getString("id"), it.getString("line"), it.getInt("minute"), it.getBoolean("on")) }.getOrNull()
        }
        return DeskShortcutList(pins, schedules)
    }

    private fun JSONArray?.entries(): List<Any> = if (this == null) emptyList() else List(length()) { get(it) }

    private companion object {
        const val KEY = "shortcuts"
        const val PINS = "pins"
        const val SCHEDULES = "schedules"
    }
}
