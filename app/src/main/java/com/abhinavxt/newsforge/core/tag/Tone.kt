package com.abhinavxt.newsforge.core.tag

import com.abhinavxt.newsforge.core.model.Category
import java.util.Locale

/** Whether a headline reads as good or bad news for the company it names. */
enum class Tone(val label: String) {
    POSITIVE("Positive"),
    NEGATIVE("Negative"),
    NEUTRAL("Neutral"),
}

/**
 * A headline's tone, from its words.
 *
 * A lexicon, not a model, and deliberately coarse: it exists to split "volume is spiking
 * on news" into the spikes on good news and the ones on bad, the way PKScreener's News
 * Outlook does. A wrong call costs a dot of the wrong colour beside a headline the reader
 * is about to read anyway, so the bar is "usually right", and anything without a clear
 * signal stays neutral rather than being guessed.
 */
object Tones {

    private val POSITIVE = listOf(
        "surge", "soar", "jump", "rally", "rallies", "gain", "rise", "rose", "climb", "beat",
        "record high", "upgrade", "outperform", "wins", "bags", "secures", "order win", "profit up",
        "profit rises", "growth", "strong", "approval", "approves", "raises guidance", "buyback",
        "bonus", "dividend", "expands", "partnership", "acquires", "top gainer", "52-week high",
        "all-time high", "bullish", "buy rating", "turnaround", "multibagger",
    )

    private val NEGATIVE = listOf(
        "plunge", "slump", "crash", "tumble", "sink", "fall", "fell", "drop", "decline",
        "slide", "miss", "downgrade", "underperform", "loss", "probe", "raid",
        "penalty", "fine", "default", "fraud", "resign", "quits", "pledge", "cut",
        "weak", "warning", "lawsuit", "ban", "halt", "recall", "top loser",
        "52-week low", "sell rating", "bearish", "slashes", "insolvency", "shortfall", "show cause",
    )

    /** Words that flip what follows: "no penalty", "not a loss". */
    private val NEGATIONS = listOf("no ", "not ", "without ", "despite ")

    /** Categories whose stories lean one way unless the words say otherwise. */
    private val LEAN: Map<Category, Tone> = mapOf(
        Category.ORDER_WIN to Tone.POSITIVE,
        Category.REGULATORY to Tone.NEGATIVE,
    )

    fun of(headline: String, category: Category? = null): Tone {
        val text = " " + headline.lowercase(Locale.US) + " "
        val up = score(text, POSITIVE)
        val down = score(text, NEGATIVE)
        return when {
            up > down -> Tone.POSITIVE
            down > up -> Tone.NEGATIVE
            else -> category?.let { LEAN[it] } ?: Tone.NEUTRAL
        }
    }

    private val patterns = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    /**
     * Whole words with the common inflections, so "surges" counts and "bank" is not "ban".
     */
    private fun patternFor(word: String): Regex = patterns.getOrPut(word) {
        Regex("\\b" + Regex.escape(word) + "(s|es|d|ed|ing)?\\b")
    }

    private fun score(text: String, words: List<String>): Int = words.count { word ->
        patternFor(word).findAll(text).any { match ->
            // The few characters before the match decide whether it is negated.
            val before = text.substring(maxOf(0, match.range.first - 9), match.range.first)
            NEGATIONS.none { before.endsWith(it) }
        }
    }
}
