package com.abhinavxt.newsforge.core.desk

/** A command to be run at [minuteOfDay]. Stored with the pins; nothing runs it yet. */
data class DeskSchedule(val id: String, val line: String, val minuteOfDay: Int, val on: Boolean = true)

/** What the reader has set up for the Desk. */
data class DeskShortcutList(val pins: List<String> = emptyList(), val schedules: List<DeskSchedule> = emptyList())

/** Command lines kept first in the Desk's strip, in the reader's order. */
object DeskPins {
    const val MAX = 12
    const val MAX_LENGTH = 200

    /** [pins] with [line] at the end. Unchanged when it is blank, not one line, too long, already there, or there is no room. */
    fun add(pins: List<String>, line: String): List<String> {
        val pin = line.trim()
        val refused = pin.isEmpty() || tooLong(pin) || pin.lines().size > 1 || pin in pins || pins.size >= MAX
        return if (refused) pins else pins + pin
    }

    /** [pins] with the one at [at] moved [by] places; unchanged when either end is out of range. */
    fun move(pins: List<String>, at: Int, by: Int): List<String> =
        if (at !in pins.indices || at + by !in pins.indices) pins else pins.toMutableList().apply { add(at + by, removeAt(at)) }

    fun tooLong(line: String): Boolean = line.trim().length > MAX_LENGTH

    /** The recent lines that are not already pinned. */
    fun unpinned(recent: List<String>, pins: List<String>): List<String> = recent.filterNot { it in pins }
}
