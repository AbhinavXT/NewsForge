package com.abhinavxt.newsforge.core.desk

/** Answers a line typed on the Desk tab, on the phone. */
object DeskCommands {
    fun answer(line: String): String {
        val word = line.trim().removePrefix("/")
        return if (word.equals("help", ignoreCase = true)) {
            "help: list the commands. It is the only one so far."
        } else {
            "Unknown command \"${line.trim()}\". Only help works so far."
        }
    }
}
