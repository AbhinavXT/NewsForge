package com.abhinavxt.newsforge.core.tag

/**
 * "Tata Motors" since the split: two listed companies answer to it, and newsrooms seldom say which.
 */
internal object TataMotors {

    const val PASSENGER = "TMPV"
    const val COMMERCIAL = "TMCV"

    /** The names both go by. The second is TMCV's legal name, which copy uses as loosely as the first. */
    val SHARED_NAMES = listOf("Tata Motors", "Tata Motors Ltd")

    /**
     * Which companies a shared name in [text] means. A company [named] outright in the same text
     * settles it, as a filing's ticker does; then what the text is about; and with no sign either
     * way it is both, since missing a held stock is worse than one story too many.
     */
    fun meant(text: String, named: List<String>): List<String> {
        if (named.isNotEmpty()) return named
        val passenger = PASSENGER_WORDS.containsMatchIn(text)
        val commercial = COMMERCIAL_WORDS.containsMatchIn(text)
        return when {
            passenger && !commercial -> listOf(PASSENGER)
            commercial && !passenger -> listOf(COMMERCIAL)
            else -> listOf(PASSENGER, COMMERCIAL)
        }
    }

    private val PASSENGER_WORDS = Regex("\\b(?:passenger|pvs?|cars?|evs?|jlr)\\b", RegexOption.IGNORE_CASE)

    // "Commercial paper" is borrowing, not vehicles.
    private val COMMERCIAL_WORDS =
        Regex("\\b(?:commercial(?![\\s-]+papers?\\b)|cvs?|trucks?|bus(?:es)?)\\b", RegexOption.IGNORE_CASE)
}
