package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.desk.DeskPins
import com.abhinavxt.newsforge.core.desk.DeskSchedule
import com.abhinavxt.newsforge.core.desk.DeskSchedules
import com.abhinavxt.newsforge.core.desk.DeskShortcutList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Desk's pinned and scheduled commands, one JSON string. They hold no secret, so unlike the `desk` preferences
 * they are in the phone's backup. Every change is committed and answers whether it was.
 */
class DeskShortcuts(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("desk_shortcuts", Context.MODE_PRIVATE))

    /** What the stored text holds: what was read, and what was not and is to be written back as it was. */
    private class Read(
        val list: DeskShortcutList = DeskShortcutList(),
        val fields: JSONObject = JSONObject(),
        val oddPins: List<Any> = emptyList(),
        val oddSchedules: List<Any> = emptyList(),
        /** Each read schedule as it was stored, for the fields this version does not know. */
        val schedules: Map<String, JSONObject> = emptyMap(),
        /** Some of the text cannot be written back from here, so a copy is kept first. */
        val damaged: Boolean = false,
    )

    private val stored = decode(prefs.getString(KEY, null))
    private val current = MutableStateFlow(stored.list)
    val state: StateFlow<DeskShortcutList> = current.asStateFlow()

    /** False when it could not be written. Writes to disk, so not for the main thread. */
    @Synchronized
    fun update(change: (DeskShortcutList) -> DeskShortcutList): Boolean {
        val next = change(current.value)
        if (next == current.value) return true
        val before = prefs.getString(KEY, null)
        val editor = prefs.edit()
        if (before != null && decode(before).damaged) editor.putString(KEY_UNREAD, before)
        if (!editor.putString(KEY, encode(next)).commit()) {
            // The memory copy changes even when the disk does not.
            prefs.edit().putString(KEY, before).apply()
            return false
        }
        current.value = next
        return true
    }

    fun export(): String = encode(current.value)

    /**
     * Adds the pins and schedules of a backup after the ones here, never removing any; returns how many
     * were new. Never throws: a backup can be edited by hand, and the books after this one must still be read.
     */
    @Synchronized
    fun restore(raw: String): Int = runCatching {
        val saved = decode(raw).list
        fun size() = current.value.pins.size + current.value.schedules.size
        val before = size()
        val written = update { list ->
            list.copy(
                pins = saved.pins.fold(list.pins, DeskPins::add),
                schedules = saved.schedules.fold(list.schedules, DeskSchedules::add),
            )
        }
        if (written) size() - before else 0
    }.getOrDefault(0)

    /** The due moment of the last run of [id] that was filed. Not part of [export]: it is this phone's. */
    fun done(id: String): Long? = prefs.getLong(DONE + id, 0).takeIf { it > 0 }

    /** Writes to disk, so not for the main thread. */
    fun markDone(id: String, dueMillis: Long) {
        prefs.edit().putLong(DONE + id, dueMillis).commit()
    }

    private fun encode(list: DeskShortcutList): String {
        val json = JSONObject()
        for (name in stored.fields.keys()) json.put(name, stored.fields.get(name))
        val schedules = list.schedules.map { schedule ->
            val entry = JSONObject()
            stored.schedules[schedule.id]?.let { old -> for (name in old.keys()) entry.put(name, old.get(name)) }
            entry.put("id", schedule.id).put("line", schedule.line).put("minute", schedule.minuteOfDay).put("on", schedule.on)
        }
        return json
            .put(PINS, JSONArray(list.pins + stored.oddPins))
            .put(SCHEDULES, JSONArray(schedules + stored.oddSchedules))
            .toString()
    }

    /** Never throws. An entry that does not read is set aside, not lost. */
    private fun decode(raw: String?): Read {
        if (raw == null) return Read()
        return runCatching {
            val json = JSONObject(raw)
            var damaged = false
            fun entries(name: String): List<Any> {
                val value = json.opt(name) ?: return emptyList()
                json.remove(name)
                if (value !is JSONArray) {
                    damaged = true
                    return emptyList()
                }
                // `opt`, as a hole left by ",," is an entry that Android's `get` throws at.
                return List(value.length()) { value.opt(it) }.filterNotNull().filter { it != JSONObject.NULL }
            }

            var pins = emptyList<String>()
            val oddPins = mutableListOf<Any>()
            for (entry in entries(PINS)) {
                val next = if (entry is String) DeskPins.add(pins, entry) else pins
                val repeated = entry is String && (entry.isBlank() || entry.trim() in pins)
                if (next === pins && !repeated) oddPins += entry
                pins = next
            }

            val schedules = mutableListOf<DeskSchedule>()
            val originals = mutableMapOf<String, JSONObject>()
            val oddSchedules = mutableListOf<Any>()
            for (entry in entries(SCHEDULES)) {
                val schedule = (entry as? JSONObject)?.let(::schedule)
                if (schedule == null) {
                    oddSchedules += entry
                } else {
                    schedules += schedule
                    originals[schedule.id] = entry as JSONObject
                }
            }
            Read(DeskShortcutList(pins, schedules), json, oddPins, oddSchedules, originals, damaged)
        }.getOrElse { Read(damaged = true) }
    }

    private fun schedule(entry: JSONObject): DeskSchedule? = runCatching {
        DeskSchedule(entry.getString("id"), entry.getString("line"), entry.getInt("minute"), !entry.has("on") || entry.getBoolean("on"))
    }.getOrNull()

    private companion object {
        const val KEY = "shortcuts"
        const val DONE = "done_"

        /** The last text that could not be read, as it was before being written over. */
        const val KEY_UNREAD = "shortcuts_unread"
        const val PINS = "pins"
        const val SCHEDULES = "schedules"
    }
}
