package com.abhinavxt.newsforge.core.desk

/** The ids of a typed line and its answer, by the line's key. */
fun questionId(key: String): String = DeskNotices.id("command#$key")

fun answerId(key: String): String = DeskNotices.id("answer#$key")

/** Keys of the questions that have no answer and are not [running]. */
fun unanswered(messages: List<DeskMessage>, running: Set<String>): Set<String> {
    val prefix = questionId("")
    val ids = messages.mapTo(HashSet()) { it.id }
    return messages.filter { it.id.startsWith(prefix) }
        .map { it.id.removePrefix(prefix) }
        .filter { it !in running && answerId(it) !in ids }
        .toSet()
}

/** What to say under a question whose answer the app never got to write. */
fun closedBeforeAnswer(line: String): String {
    val changes = (DeskCommands.parse(line) as? DeskLine.Run)?.command?.changes == true
    return "The app closed before this finished. " +
        if (changes) "Check `alerts`, `journal`, `paper` or `watchlist` before sending it again." else "Send it again."
}

data class DeskView(val messages: List<DeskMessage>, val lost: Map<String, String>)

/**
 * The log as shown: private answers drawn over their stored stand-ins, and a note under each
 * question the app closed on. Keys from [startedAt] on are this run's, and may only be waiting
 * for the log to catch up.
 */
fun deskView(messages: List<DeskMessage>, running: Set<String>, unstored: Map<String, DeskAnswer>, startedAt: Long): DeskView {
    val private = unstored.mapKeys { answerId(it.key) }
    val shown = messages.map { message ->
        private[message.id]?.let { message.copy(body = it.text, symbols = it.symbols, chart = it.chart) } ?: message
    }
    val lines = messages.associate { it.id to it.body }
    val lost = unanswered(messages, running)
        .filter { (it.toLongOrNull() ?: 0L) < startedAt }
        .associate { questionId(it) to closedBeforeAnswer(lines.getValue(questionId(it))) }
    return DeskView(shown, lost)
}
