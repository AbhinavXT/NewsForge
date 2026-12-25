package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceAlertRule
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * One alert of either kind, under the id the reader types: `p12` for a price alert, `i48213`
 * for an indicator one. [key] is what its own repository knows it by.
 */
data class ListedAlert(
    val id: String,
    val key: String,
    val isPrice: Boolean,
    val symbol: String,
    val text: String,
    val armed: Boolean,
    /** When and where it rang. */
    val note: String = "",
)

/** A stored price alert, as far as a duplicate check needs it. */
data class HeldPriceAlert(val rule: PriceAlertRule, val armed: Boolean)

/** What to do about a new alert. */
sealed interface AlertStep {
    data class Refuse(val text: String) : AlertStep
    /** The same rule has rung before: arm [key] again rather than store a second. */
    data class Rearm(val key: String) : AlertStep
    data object Add : AlertStep
}

sealed interface UnalertPick {
    data class Remove(val alerts: List<ListedAlert>) : UnalertPick
    data class Refuse(val text: String) : UnalertPick
}

/** [flip] is whether the watchlist is to be toggled. */
data class FollowStep(val flip: Boolean, val text: String)

sealed interface MuteAsk {
    data class Rule(val rule: MuteRule) : MuteAsk
    data class Bad(val message: String) : MuteAsk
}

object ListAnswers {
    private const val LINES = 12
    private val WHEN = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH).withZone(MarketClock.ZONE)
    private val alertId = Regex("[pi]\\d+", RegexOption.IGNORE_CASE)

    fun time(millis: Long): String = WHEN.format(Instant.ofEpochMilli(millis))

    fun priceId(id: Long): String = "p$id"

    fun indicatorId(id: String): String = "i" + id.removePrefix("ind-").takeLast(5)

    fun priceText(rule: PriceAlertRule): String =
        PriceAlerts.describe(rule.kind, rule.threshold).replaceFirstChar { it.lowercase(Locale.ROOT) }

    fun indicatorText(alert: IndicatorAlert): String =
        alert.label + if (alert.frame == Timeframe.DAY) "" else " on ${alert.frame.label} bars"

    // ---- setting ----

    /** [threshold] is ignored by the VWAP kinds. */
    fun priceStep(
        symbol: String,
        kind: PriceAlertKind,
        threshold: Double,
        held: List<HeldPriceAlert>,
        quote: DeskPayload?,
        nowMillis: Long,
    ): AlertStep {
        val same = held.filter {
            it.rule.symbol == symbol && it.rule.kind == kind && (!kind.needsThreshold || it.rule.threshold == threshold)
        }
        same.firstOrNull { it.armed }?.let {
            return AlertStep.Refuse("Already set (${priceId(it.rule.id)}). Nothing was changed.")
        }
        // Price alerts ring as soon as the level is true, not on crossing.
        val rule = PriceAlertRule(0, symbol, kind, threshold)
        if (quote != null && PriceAlerts.check(listOf(rule), mapOf(symbol to quote), nowMillis).isNotEmpty()) {
            return AlertStep.Refuse("$symbol is already at ${PriceAlerts.rupees(quote.ltp!!)}: ${priceText(rule)} is true now. Nothing was set.")
        }
        return same.firstOrNull()?.let { AlertStep.Rearm(it.rule.id.toString()) } ?: AlertStep.Add
    }

    /** Whether [quote] is fresh and full enough to have judged [kind]. */
    fun checkable(kind: PriceAlertKind, quote: DeskPayload?, nowMillis: Long): Boolean {
        val at = quote?.timestampMillis
        if (quote?.ltp == null || at != null && nowMillis - at > PriceAlerts.MAX_QUOTE_AGE_MS) return false
        return when (kind) {
            PriceAlertKind.ABOVE, PriceAlertKind.BELOW -> true
            PriceAlertKind.MOVE -> quote.changePercent != null
            PriceAlertKind.ABOVE_VWAP, PriceAlertKind.BELOW_VWAP -> quote.vwap != null
            PriceAlertKind.FROM_OPEN -> quote.dayOpen != null
            PriceAlertKind.VOLUME -> quote.relativeVolume != null
        }
    }

    /** [last] and [atMillis] are the newest price on the phone, live or not. */
    fun priceSet(
        rule: PriceAlertRule,
        rearmed: Boolean,
        quote: DeskPayload?,
        last: Double?,
        atMillis: Long?,
        nowMillis: Long,
    ): String {
        val checked = checkable(rule.kind, quote, nowMillis)
        val price = when {
            checked -> " (now ${PriceAlerts.rupees(quote!!.ltp!!)})"
            last != null -> " (last ${PriceAlerts.rupees(last)}${atMillis?.let { " at ${time(it)}" }.orEmpty()})"
            else -> ""
        }
        val unchecked = if (checked) "" else " It could not be checked against a live price."
        val set = if (rearmed) "Set again" else "Set"
        return "$set: ${rule.symbol} ${priceText(rule)}$price. Rings once. Remove with `unalert ${priceId(rule.id)}`.$unchecked"
    }

    fun indicatorStep(alert: IndicatorAlert, held: List<IndicatorAlert>): AlertStep {
        val same = held.filter { it.symbol == alert.symbol && it.formula == alert.formula && it.frame == alert.frame }
        same.firstOrNull { it.armed }?.let {
            return AlertStep.Refuse("Already set (${indicatorId(it.id)}). Nothing was changed.")
        }
        return same.firstOrNull()?.let { AlertStep.Rearm(it.id) } ?: AlertStep.Add
    }

    /** [alert] carries the first state; [key] is the stored alert's id. */
    fun indicatorSet(alert: IndicatorAlert, key: String, label: String, rearmed: Boolean): String {
        val rings = if (alert.repeat) "Rings every time." else "Rings once, then waits to be re-armed."
        val now = when {
            alert.lastHeld == true -> " It is true now, so it rings the next time it becomes true."
            alert.lastHeld == null -> " There are not enough bars yet to judge it."
            else -> ""
        }
        val set = if (rearmed) "Set again" else "Set"
        return "$set: ${alert.symbol} ${indicatorText(alert.copy(label = label))}. $rings$now Remove with `unalert ${indicatorId(key)}`."
    }

    // ---- listing and removing ----

    private fun capped(lines: List<String>): List<String> =
        if (lines.size <= LINES) lines else lines.take(LINES) + "and ${lines.size - LINES} more"

    private fun line(a: ListedAlert) = "${a.id} ${a.symbol} ${a.text}"

    /** Armed first, then those that have rung. */
    fun alerts(all: List<ListedAlert>, symbol: String?): DeskAnswer {
        val shown = all.filter { symbol == null || it.symbol.equals(symbol, ignoreCase = true) }.sortedBy { !it.armed }
        if (shown.isEmpty()) return DeskAnswer(if (symbol == null) "No alerts set." else "No alerts set on $symbol.", listOfNotNull(symbol))
        val armed = shown.count { it.armed }
        val head = "$armed armed" + if (armed < shown.size) ", ${shown.size - armed} rung" else ""
        val lines = shown.map { if (it.armed) line(it) else "${line(it)}, ${it.note.ifEmpty { "rung" }}" }
        return DeskAnswer((listOf(head) + capped(lines)).joinToString("\n"), shown.map { it.symbol }.distinct())
    }

    /** [word] is an id, `all` or a symbol; [yes] is the second word that `all` needs. */
    fun unalert(word: String, yes: Boolean, all: List<ListedAlert>): UnalertPick {
        if (word.equals("all", ignoreCase = true)) {
            return when {
                all.isEmpty() -> UnalertPick.Refuse("No alerts set. Nothing was changed.")
                !yes -> UnalertPick.Refuse("This removes ${count(all.size, "alert")}. Send `unalert all yes`. Nothing was changed.")
                else -> UnalertPick.Remove(all)
            }
        }
        if (alertId.matches(word)) {
            val found = all.filter { it.id.equals(word, ignoreCase = true) }
            // A symbol such as P100 reads like an id, so ids are tried first and symbols after.
            if (found.size == 1) return UnalertPick.Remove(found)
            if (found.size > 1) {
                return UnalertPick.Refuse(
                    "Two alerts share $word, so neither was removed. Nothing was changed.\n" +
                        found.joinToString("\n") { line(it) } + "\nRemove them on the stock's page.",
                )
            }
        }
        val own = all.filter { it.symbol.equals(word, ignoreCase = true) }
        if (own.isNotEmpty()) return UnalertPick.Remove(own)
        return UnalertPick.Refuse(
            (if (alertId.matches(word)) "No alert $word." else "No alerts on ${word.uppercase()}.") +
                " `alerts` lists them. Nothing was changed.",
        )
    }

    /** Every alert that went is listed, however many: there is no other record of them. */
    fun removed(alerts: List<ListedAlert>, zerodha: Boolean): DeskAnswer {
        val text = if (alerts.size == 1) "Removed: ${alerts[0].symbol} ${alerts[0].text}."
        else "Removed ${count(alerts.size, "alert")}:\n" + alerts.joinToString("\n") { "${it.symbol} ${it.text}" }
        val kept = if (zerodha) "\nAlerts kept at Zerodha are separate and were not changed." else ""
        return DeskAnswer(text + kept, alerts.map { it.symbol }.distinct())
    }

    private fun count(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"

    // ---- the watchlist ----

    /** [manual] is the level it was followed at by hand, null when it was not. */
    fun follow(symbol: String, manual: WatchTier?, held: Boolean): FollowStep {
        if (manual != null) return FollowStep(false, "You already follow $symbol (${manual.label}). Nothing was changed.")
        val also = if (held) " It is also one of your holdings." else ""
        return FollowStep(true, "Following $symbol. Its news, results dates and scans are now watched.$also `unfollow $symbol` undoes it.")
    }

    fun unfollow(symbol: String, manual: WatchTier?, held: Boolean, alerts: Int): FollowStep {
        if (manual == null) {
            return FollowStep(
                false,
                if (held) "$symbol is here because you hold it, not because you follow it. Nothing was changed."
                else "You do not follow $symbol. Nothing was changed.",
            )
        }
        val stays = if (held) " It stays watched while you hold it." else ""
        val stand = when (alerts) {
            0 -> ""
            1 -> " Its 1 alert still stands."
            else -> " Its $alerts alerts still stand."
        }
        return FollowStep(true, "Unfollowed $symbol (it was set to ${manual.label}).$stays$stand `follow $symbol` adds it again.")
    }

    /** [held] are the stocks held, to list those watched only for that reason. */
    fun watchlist(manual: Map<String, WatchTier>, held: Set<String>, quotes: Map<String, DeskPayload>, nowMillis: Long): DeskAnswer {
        val followed = manual.keys.sorted()
        val others = (held - manual.keys).sorted()
        val also = if (others.isEmpty()) null
        else "Also watched because you hold them: ${capped(others).joinToString(", ")}"
        if (followed.isEmpty()) {
            return DeskAnswer(listOfNotNull("You follow no stocks. `follow BEL` adds one.", also).joinToString("\n"), others)
        }
        val lines = followed.map { symbol ->
            val tier = manual.getValue(symbol).takeIf { it != WatchTier.DEFAULT }?.let { " (${it.label})" }.orEmpty()
            "$symbol$tier ${quoted(quotes[symbol], nowMillis)}"
        }
        val text = (listOf("You follow ${count(followed.size, "stock")}.") + capped(lines) + listOfNotNull(also)).joinToString("\n")
        return DeskAnswer(text, followed + others)
    }

    private fun quoted(quote: DeskPayload?, nowMillis: Long): String {
        val last = quote?.ltp ?: return "no price on hand"
        val change = quote.changePercent?.let {
            " ${if (it >= 0) "+" else "−"}${String.format(Locale.US, "%.1f", abs(it))}%"
        }.orEmpty()
        val live = !quote.isDelayed && !quote.isStale(nowMillis)
        val at = if (live) "" else quote.timestampMillis?.let { " (${time(it)})" } ?: " (time unknown)"
        return "${PriceAlerts.rupees(last)}$change$at"
    }

    // ---- mutes ----

    /**
     * `BEL`, `source NAME` or `word TEXT`. [rest] is the line after the command, with its
     * case kept. A stock comes back as typed, for the caller to look up.
     */
    fun muteAsk(command: String, rest: String): MuteAsk {
        val first = rest.substringBefore(' ')
        val after = rest.substring(first.length).trim()
        val kind = when (first.lowercase(Locale.ROOT)) {
            "source" -> MuteKind.SOURCE
            "word" -> MuteKind.KEYWORD
            else -> null
        }
        return when {
            rest.isEmpty() || kind != null && after.isEmpty() -> MuteAsk.Bad("$command what? $command SYM | source NAME | word TEXT.")
            kind != null -> MuteAsk.Rule(MuteRule(kind, after))
            after.isNotEmpty() -> MuteAsk.Bad("That is more than one word. For a phrase: `$command word $rest`.")
            else -> MuteAsk.Rule(MuteRule(MuteKind.SYMBOL, first.uppercase(Locale.ROOT)))
        }
    }

    /** The three outlets sharing the most letter pairs with [typed]. */
    fun nearestOutlets(typed: String, outlets: Collection<String>): List<String> {
        fun pairs(s: String) = s.lowercase(Locale.ROOT).windowed(2).toSet()
        val wanted = pairs(typed)
        return outlets.sortedByDescending { name -> pairs(name).let { (it intersect wanted).size * 2.0 / (it.size + wanted.size).coerceAtLeast(1) } }.take(3)
    }

    /** What follows `mute` or `unmute` to name [rule]. */
    private fun words(rule: MuteRule): String = when (rule.kind) {
        MuteKind.SYMBOL -> rule.value
        MuteKind.SOURCE -> "source ${rule.value}"
        MuteKind.KEYWORD -> "word ${rule.value}"
    }

    fun muted(rule: MuteRule, hidden: Int, followed: Boolean, held: Boolean): DeskAnswer {
        val stories = if (hidden == 1) "1 story is hidden" else "$hidden stories are hidden"
        val body = when (rule.kind) {
            MuteKind.SYMBOL -> "Muted ${rule.value}. $stories and its news alerts stop. Price alerts still ring."
            MuteKind.SOURCE -> "Muted the outlet ${rule.value}. $stories and they no longer alert."
            MuteKind.KEYWORD -> "Muted the phrase \"${rule.value}\". $stories and they no longer alert."
        }
        val warning = when {
            rule.kind != MuteKind.SYMBOL -> ""
            held -> " You hold ${rule.value}, so bad news on it will not reach you."
            followed -> " You follow ${rule.value}, so bad news on it will not reach you."
            else -> ""
        }
        return DeskAnswer(
            "$body Nothing was deleted; `unmute ${words(rule)}` brings them back.$warning",
            listOfNotNull(rule.value.takeIf { rule.kind == MuteKind.SYMBOL }),
        )
    }

    fun unmuted(rule: MuteRule): DeskAnswer = DeskAnswer(
        "Unmuted ${words(rule)}. Its stories show and alert again. `mute ${words(rule)}` hides them again.",
        listOfNotNull(rule.value.takeIf { rule.kind == MuteKind.SYMBOL }),
    )

    fun mutes(rules: List<MuteRule>): DeskAnswer {
        if (rules.isEmpty()) return DeskAnswer("Nothing is muted.")
        val sorted = rules.sortedWith(compareBy<MuteRule> { it.kind != MuteKind.SYMBOL }.thenBy { it.kind }.thenBy { it.value.lowercase(Locale.ROOT) })
        return DeskAnswer(
            (listOf("${rules.size} muted. `unmute` with any of these brings it back.") + capped(sorted.map(::words))).joinToString("\n"),
            sorted.filter { it.kind == MuteKind.SYMBOL }.map { it.value },
        )
    }
}
