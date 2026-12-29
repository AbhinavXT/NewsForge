package com.abhinavxt.newsforge.core.desk

/** What Ask NewsForge would run on: which button a line that is not a command gets, and what it says. */
enum class AskSetup(val button: String, val note: String) {
    CLAUDE("Ask NewsForge", "Uses your own paid Claude key. Nothing is sent until you tap Send on the next page."),
    GEMINI("Ask NewsForge", "Uses your own Gemini key, with a daily limit. Nothing is sent until you tap Send on the next page."),
    NO_KEY("Set up Ask NewsForge", "Needs your own Claude or Gemini key. Claude is paid by use."),
    ;

    companion object {
        fun of(claude: Boolean, hasKey: Boolean): AskSetup = when {
            !hasKey -> NO_KEY
            claude -> CLAUDE
            else -> GEMINI
        }
    }
}

private val space = Regex("\\s+")

private fun typedText(line: String) = line.trim().removePrefix("/").trim()

/** The question to hand to Ask, or null when [line] is a command, an order word, or looks like a typo. */
fun deskQuestion(line: String): String? {
    val parsed = DeskCommands.parse(line) as? DeskLine.Unknown ?: return null
    val text = typedText(line)
    // Asked for by name, so it goes however short, and whatever word it starts with.
    if (parsed.typed.equals("ask", ignoreCase = true)) return text.removePrefix(parsed.typed).trim().takeIf { it.any(Char::isLetter) }
    val words = text.split(space)
    // A stock's name with a figure, or marks and pictures alone, ask nothing.
    if (words.count { word -> word.any(Char::isLetter) } < 2) return null
    if (words.size == 2 && parsed.nearest != null) return null
    return text
}

/** [line] with its first word put right, for a line that could be a typo or a question; null otherwise. */
fun deskCorrection(line: String): String? {
    val parsed = DeskCommands.parse(line) as? DeskLine.Unknown ?: return null
    val nearest = parsed.nearest ?: return null
    if (deskQuestion(line) == null) return null
    return nearest.word + typedText(line).removePrefix(parsed.typed)
}

/** The typed line [message] answers, when it may be taken to Ask. Alerts and scheduled notes are not answers. */
fun askableLine(message: DeskMessage): String? =
    message.title?.takeIf { message.id.startsWith(answerId("")) && deskQuestion(it) != null }

/** Whether a typed line joins the recent ones: a question in plain English does not. */
fun joinsRecent(line: String): Boolean = DeskCommands.parse(line) !is DeskLine.Unknown
