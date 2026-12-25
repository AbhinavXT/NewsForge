package com.abhinavxt.newsforge.ui.tools

private const val MAX_RECENT = 4

/** Tools whose title or blurb holds every typed word, in their listed order. */
fun matchingTools(query: String): List<Tool> {
    val words = query.trim().split(Regex("\\s+"))
    return Tool.entries.filter { it.shown }.filter { tool ->
        val text = "${tool.title} ${tool.blurb}"
        words.all { text.contains(it, ignoreCase = true) }
    }
}

/** Stored names back to tools; a name no longer in [Tool] is dropped. */
fun recentTools(names: List<String>): List<Tool> =
    names.mapNotNull { name -> Tool.entries.find { it.name == name } }.filter { it.shown }.distinct().take(MAX_RECENT)

/** The names to store once [opened] has been used, newest first. */
fun withRecent(names: List<String>, opened: Tool): List<String> =
    recentTools(listOf(opened.name) + names).map { it.name }
