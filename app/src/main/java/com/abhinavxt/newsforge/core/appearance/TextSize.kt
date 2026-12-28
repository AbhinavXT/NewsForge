package com.abhinavxt.newsforge.core.appearance

/** The reader's in-app text size, applied on top of the phone's font size. */
enum class TextSize(val label: String, val factor: Float) {
    SMALLEST("Smallest", 0.80f),
    SMALLER("Smaller", 0.90f),
    DEFAULT("Default", 1.0f),
    LARGER("Larger", 1.15f);

    companion object {
        private const val MIN_SCALE = 0.7f

        /** The largest font scale the screens are checked at. */
        private const val MAX_SCALE = 2.0f

        /** A name no build knows, or none at all, is the default. */
        fun parse(name: String?): TextSize = entries.firstOrNull { it.name == name } ?: DEFAULT

        /** The font scale to draw with, from the phone's [system] scale and the reader's [choice]. */
        fun scale(system: Float, choice: TextSize): Float =
            (system * choice.factor).coerceIn(MIN_SCALE, MAX_SCALE)
    }
}
