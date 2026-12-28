package com.abhinavxt.newsforge.core.desk

/** One row of the Desk log. */
data class DeskMessage(
    val id: String,
    /** What kind of notice it is, shown as a label. */
    val tag: String,
    val title: String?,
    val body: String,
    val atMillis: Long,
    /** Words in [body] that open a company. */
    val symbols: List<String> = emptyList(),
    val chart: String? = null,
    val unread: Boolean = false,
)

/**
 * Something the app noticed, to be logged once: [key] is what makes it the same thing twice.
 * [symbols] are the stocks it was made from; those its words name open the company.
 */
data class DeskNotice(val key: String, val tag: DeskTag, val title: String?, val body: String, val symbols: List<String> = emptyList())

object DeskNotices {
    /** Marks the app's own rows. Rows without it were stored by older versions and stay hidden. */
    const val PREFIX = "app:"

    fun id(key: String): String = PREFIX + key

    fun owns(id: String): Boolean = id.startsWith(PREFIX)
}
