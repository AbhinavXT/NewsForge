package com.abhinavxt.newsforge.data

import android.content.Context

/** What the Desk tab remembers. Still the `desk` file, which stays excluded from backup. */
class DeskPreferences(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("desk", Context.MODE_PRIVATE)

    /**
     * Clears the addresses and tokens earlier versions saved for reaching a computer.
     * Safe to call on every launch.
     */
    fun forgetBridge() {
        val old = listOf("server", "topic", "token", "commandTopic", "api_url", "api_token").filter(prefs::contains)
        if (old.isNotEmpty()) prefs.edit().apply { old.forEach(::remove) }.apply()
    }

    /**
     * The last few things typed, newest first.
     *
     * Commands are short, repeated and awkward to type on a phone, so keeping what has been
     * used is cheaper than remembering it.
     */
    var recentCommands: List<String>
        get() = prefs.getString(KEY_COMMANDS, null)
            ?.split(SEPARATOR)
            ?.filter { it.isNotBlank() }
            .orEmpty()
        set(value) {
            prefs.edit()
                .putString(KEY_COMMANDS, value.take(MAX_COMMANDS).joinToString(SEPARATOR))
                .apply()
        }

    /** Moves a command to the front, or adds it. */
    fun rememberCommand(command: String) {
        val line = command.trim()
        if (line.isEmpty() || SEPARATOR in line) return
        recentCommands = (listOf(line) + recentCommands.filterNot { it == line })
    }

    private companion object {
        const val KEY_COMMANDS = "commands"

        /** A newline cannot appear in a single-line command, so it cannot corrupt the list. */
        const val SEPARATOR = "\n"
        const val MAX_COMMANDS = 8
    }
}
