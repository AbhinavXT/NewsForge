package com.abhinavxt.newsforge.ui.feed

/**
 * Tells a field's own keystrokes, coming back late, from a change made elsewhere.
 *
 * Every value sent is remembered until it, or a later one, comes back. The last one alone is
 * not enough: the echo of "a" can arrive after "abc" was typed, and would replace it.
 */
class TypedEchoes {
    private val awaited = ArrayDeque<String>()

    fun sent(text: String) {
        awaited.addLast(text)
    }

    /** Whether [value] was changed elsewhere, so the field has to take it. */
    fun isForeign(value: String): Boolean {
        val at = awaited.indexOf(value)
        // Values may be skipped on the way, so an echo also settles everything sent before it.
        if (at >= 0) repeat(at + 1) { awaited.removeFirst() } else awaited.clear()
        return at < 0
    }
}
