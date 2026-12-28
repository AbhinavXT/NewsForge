package com.abhinavxt.newsforge.core.lists

import java.util.Locale

/** A list of stocks the reader named, for scans and the feed. Following is something else and drives alerts. */
data class NamedList(val id: String, val name: String, val symbols: List<String> = emptyList())

object NamedListRules {
    const val MAX_NAME = 40
    const val MAX_STOCKS = 200
    const val FULL = "A list holds at most $MAX_STOCKS stocks. Remove one to add another."

    /** Any run of spaces, the non-breaking ones too, counts as one. */
    fun cleanName(name: String): String = name
        .map { if (it.isWhitespace() || Character.isSpaceChar(it) || it == '\u0085') ' ' else it }.joinToString("")
        .split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        .take(MAX_NAME).trim()

    /** Whether [list] has no room for a stock it does not hold. */
    fun isFull(list: NamedList): Boolean = list.symbols.size >= MAX_STOCKS

    fun symbol(raw: String): String = raw.trim().uppercase(Locale.US)

    fun sameName(a: String, b: String): Boolean = cleanName(a).equals(cleanName(b), ignoreCase = true)

    /** Why [name] cannot be the name of a new list, or of the list [renaming]; null when it can. */
    fun nameRefusal(name: String, lists: List<NamedList>, renaming: String? = null): String? = when {
        cleanName(name).isEmpty() -> "Give the list a name."
        lists.any { it.id != renaming && sameName(it.name, name) } -> "You already have a list of that name."
        else -> null
    }
}
