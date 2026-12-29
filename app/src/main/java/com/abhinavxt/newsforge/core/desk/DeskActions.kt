package com.abhinavxt.newsforge.core.desk

/** Something a row of the log can be used for. */
sealed interface DeskAction {
    data class Chart(val symbol: String) : DeskAction
    data class SetAlert(val symbol: String) : DeskAction
    data class PaperTrade(val symbol: String) : DeskAction

    /** The typed line once more: sent when [runs], else put in the field to be looked at first. */
    data class Again(val line: String, val runs: Boolean) : DeskAction
}

object DeskActions {
    /** The one stock a row is about; null for none or several. */
    fun stock(message: DeskMessage): String? = (message.symbols + listOfNotNull(message.chart)).distinct().singleOrNull()

    /** What the row's menu offers. A row with a chart has its own button, so the menu leaves that one out. */
    fun of(message: DeskMessage): List<DeskAction> {
        val stock = stock(message)
        val line = when {
            message.id.startsWith(questionId("")) -> message.body
            message.id.startsWith(answerId("")) -> message.title
            else -> null
        }
        // A reminder has its own button, so the menu leaves that one out.
        val again = line ?: message.title?.takeIf { isScheduledNote(message) && reminder(message) == null }
        return listOfNotNull(
            stock?.takeIf { it != message.chart }?.let(DeskAction::Chart),
            stock?.let(DeskAction::SetAlert),
            stock?.let(DeskAction::PaperTrade),
            again?.let { DeskAction.Again(it, runs(it)) },
        )
    }

    /** The line a "due" reminder is run with: a scheduled note about a command whose answer is not read by itself. */
    fun reminder(message: DeskMessage): String? = message.title?.takeIf {
        isScheduledNote(message) && runs(it) && (DeskCommands.parse(it) as? DeskLine.Run)?.private == true
    }

    /** A row about a scheduled run that is not the line it filed itself. */
    private fun isScheduledNote(message: DeskMessage) =
        message.tag == DeskTag.SCHEDULED.label && !message.id.startsWith(questionId(""))

    /** Only a line that parses and edits nothing is sent without being looked at. */
    private fun runs(line: String): Boolean = (DeskCommands.parse(line) as? DeskLine.Run)?.command?.changes == false
}
