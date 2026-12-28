package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.strategy.Strategy
import java.util.Locale

/** [words] could go where the cursor is; [command] is the one whose word has been typed in full. */
data class DeskHints(val words: List<String> = emptyList(), val command: DeskCommand? = null)

/**
 * What to offer while a line is typed on the Desk tab. Where a stock or a fixed word goes is
 * read from [DeskCommand.usage], so a new command is covered by writing its usage.
 *
 * [followed] come before [others]; both are tickers, matched by how they start.
 */
class DeskSuggester(
    private val available: Set<DeskCommand> = emptySet(),
    followed: Collection<String> = emptyList(),
    others: Collection<String> = emptyList(),
) {
    private val followed = followed.distinct().sorted()
    // Sorted, so that an exact ticker is ahead of those that only start the same.
    private val others = (others.distinct() - this.followed.toSet()).sorted()

    fun suggest(line: String): DeskHints {
        val text = line.trimStart().removePrefix("/").trimStart()
        if (text.isEmpty()) return DeskHints()
        val words = text.split(space)
        val typed = words.last()
        val first = words.first().lowercase(Locale.ROOT)
        val command = available.firstOrNull { first == it.word || first in it.aliases }
        if (words.size == 1) return DeskHints(commands(first), command)
        if (command == null || '=' in typed) return DeskHints(command = command)
        // As the handlers read them: named settings such as sl=404 take no place.
        val before = words.subList(1, words.size - 1).filter { '=' !in it }
        return DeskHints(arguments(command, before, typed), command)
    }

    private fun commands(typed: String): List<String> {
        val inOrder = available.sorted()
        val byWord = inOrder.filter { it.word.startsWith(typed) }
        val byAlias = inOrder.filter { c -> c !in byWord && c.aliases.any { it.startsWith(typed) } }
        return (byWord + byAlias).map { it.word }
    }

    private fun arguments(command: DeskCommand, before: List<String>, typed: String): List<String> {
        if (command == DeskCommand.HELP) {
            return if (before.isEmpty()) commands(typed.lowercase(Locale.ROOT)).take(MOST) else emptyList()
        }
        val slot = slot(command, before) ?: return emptyList()
        val choices = slot.choices.filter { it.startsWith(typed, ignoreCase = true) }
        return (choices + if (slot.stock) stocks(typed, MOST - choices.size) else emptyList()).take(MOST)
    }

    /** Without a letter typed only the followed ones: the first few of thousands would mean nothing. */
    private fun stocks(typed: String, most: Int): List<String> {
        val mine = followed.asSequence().filter { it.startsWith(typed, ignoreCase = true) }
        val rest = if (typed.isEmpty()) emptySequence() else others.asSequence().filter { it.startsWith(typed, ignoreCase = true) }
        return (mine + rest).take(most).toList()
    }

    companion object {
        /** The most offered for an argument. */
        const val MOST = 8
        private val space = Regex("\\s+")

        /** Usage words that stand for something typed freely. */
        internal val PLACEHOLDERS = setOf("SYM", "NAME", "TEXT", "FORMULA", "STRATEGY", "ID", "PRICE", "COMMAND", "TOPIC", "CONDITION")

        /** These can run to several words, so nothing after them has a known place. */
        private val OPEN_ENDED = setOf("TEXT", "FORMULA", "STRATEGY", "CONDITION", "NAME")

        /** Upper case in a usage, but typed as they are. */
        internal val INDICES = setOf("NIFTY", "BANKNIFTY", "FINNIFTY")

        internal data class Slot(val stock: Boolean, val choices: List<String>)

        /** The alternatives a usage token names: "[buy|sell]" -> buy, sell. A named setting such as "sl=" has none. */
        internal fun alternatives(token: String): List<String> =
            if ('=' in token) emptyList() else token.trim('[', ']').split('|').map { it.removeSuffix("…") }

        /** The words that can follow [before] in a strategy's label; none once it is a whole name. */
        private fun restOfStrategy(before: List<String>): List<String> {
            val typed = before.joinToString(" ").lowercase(Locale.ROOT)
            val labels = Strategy.entries.map { it.label.lowercase(Locale.ROOT) }
            if (typed.isEmpty() || typed in labels || Strategy.entries.any { it.name.lowercase(Locale.ROOT) == typed }) return emptyList()
            return labels.filter { it.startsWith("$typed ") }.map { it.split(' ')[before.size] }.distinct()
        }

        /** What goes after [before], the arguments already typed; null when the usage does not say. */
        internal fun slot(command: DeskCommand, before: List<String>): Slot? {
            // The usage of `paper` names only its verbs.
            if (command == DeskCommand.PAPER && before.size == 1) {
                return Slot(true, emptyList()).takeIf { before[0].lowercase(Locale.ROOT) in setOf("buy", "sell", "close") }
            }
            // A strategy is one word or several, so the parser says where the stocks begin.
            if (command == DeskCommand.BATCH) {
                // The parser takes one word for a strategy, so ask first whether the name goes on.
                val rest = restOfStrategy(before)
                if (rest.isNotEmpty()) return Slot(false, rest)
                val ask = runCatching { TestAnswers.batchAsk(before) }.getOrNull() ?: return null
                if (ask.stocks.any { it == "followed" || it == "held" }) return null
                return Slot(true, if (ask.stocks.isEmpty()) listOf("followed", "held") else emptyList())
            }
            // "mute SYM | source NAME | word TEXT" is three forms.
            val forms = command.usage.substringAfter(' ', "").split(" | ").map { it.split(' ').filter(String::isNotEmpty) }
            val tokens = if (before.isEmpty()) {
                forms.mapNotNull { it.firstOrNull() }
            } else {
                val form = forms.singleOrNull()
                    ?: forms.firstOrNull { it.firstOrNull()?.equals(before[0], ignoreCase = true) == true }
                    ?: return null
                if (form.take(before.size).any { t -> alternatives(t).any { it in OPEN_ENDED } }) return null
                listOfNotNull(form.getOrNull(before.size))
            }
            val all = tokens.flatMap(::alternatives)
            if (all.isEmpty()) return null
            return Slot("SYM" in all, all.filter { it !in PLACEHOLDERS })
        }
    }
}

/** [line] with the word being typed replaced by [word], and a space after it. */
fun acceptSuggestion(line: String, word: String): String {
    var from = line.indexOfLast { it.isWhitespace() } + 1
    // A leading slash is part of how the line was begun, not of the word.
    if (line.substring(0, from).isBlank() && line.startsWith("/", from)) from++
    return line.substring(0, from) + word + " "
}
