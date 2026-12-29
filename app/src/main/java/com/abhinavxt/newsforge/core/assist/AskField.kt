package com.abhinavxt.newsforge.core.assist

/** What the Ask field holds after each thing that can touch it. Only [send] gives a question to send. */
object AskField {
    data class Sent(val field: String, val question: String?)

    fun send(field: String): Sent = Sent("", field.trim().ifEmpty { null })

    /** A suggestion only fills the field, and never over what is there. */
    fun suggestion(field: String, suggestion: String): String = field.ifEmpty { suggestion }

    /** The suggestions to show: none while the field has text. */
    fun offered(field: String, all: List<String>): List<String> = if (field.isEmpty()) all else emptyList()

    /** A question that did not get through goes back, unless something else has been typed since. */
    fun failed(field: String, question: String): String = field.ifEmpty { question }
}
