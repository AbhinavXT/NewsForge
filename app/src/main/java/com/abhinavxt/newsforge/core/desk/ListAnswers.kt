package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceAlertRule
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.math.BigDecimal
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
    /** The line that sets it again; null when it cannot be typed. */
    val retype: String? = null,
    /** It has a name of its own, which typing it again would not bring back. */
    val named: Boolean = false,
    /** Not armed and not rung either: it waits for its level to be confirmed. */
    val paused: Boolean = false,
)

/** [word] is an id, `all` or a symbol. */
data class UnalertAsk(val word: String, val yes: Boolean)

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

    /** Every digit of a level: a listed or removed alert must not be rounded. */
    private fun exact(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    fun priceText(rule: PriceAlertRule): String {
        val at = exact(rule.threshold)
        return when (rule.kind) {
            PriceAlertKind.ABOVE -> "rises above ₹$at"
            PriceAlertKind.BELOW -> "falls below ₹$at"
            PriceAlertKind.MOVE -> "moves by $at% in a day"
            PriceAlertKind.FROM_OPEN -> "moves from the open by $at%"
            PriceAlertKind.VOLUME -> "volume reaches $at× normal"
            PriceAlertKind.ABOVE_VWAP -> "goes above VWAP"
            PriceAlertKind.BELOW_VWAP -> "goes below VWAP"
        }
    }

    fun listedPrice(rule: PriceAlertRule, armed: Boolean, note: String = "", paused: Boolean = false): ListedAlert {
        val at = exact(rule.threshold)
        val condition = when (rule.kind) {
            PriceAlertKind.ABOVE -> "> $at"
            PriceAlertKind.BELOW -> "< $at"
            PriceAlertKind.MOVE -> "$at%"
            PriceAlertKind.FROM_OPEN -> "open $at%"
            PriceAlertKind.VOLUME -> "vol ${at}x"
            PriceAlertKind.ABOVE_VWAP -> "vwap up"
            PriceAlertKind.BELOW_VWAP -> "vwap down"
        }
        val read = AlertLine.parse(condition.split(' '))
        val same = read == AlertAsk.Price(rule.kind, rule.threshold) ||
            read == AlertAsk.Vwap(rule.kind == PriceAlertKind.ABOVE_VWAP) && !rule.kind.needsThreshold
        return ListedAlert(
            priceId(rule.id), rule.id.toString(), true, rule.symbol, priceText(rule), armed, note,
            retype = "alert ${rule.symbol} $condition".takeIf { same },
            paused = paused,
        )
    }

    fun listedIndicator(alert: IndicatorAlert, note: String = ""): ListedAlert {
        val frame = if (alert.frame == Timeframe.DAY) "" else " ${alert.frame.label}"
        val condition = alert.formula + frame + if (alert.repeat) " repeat" else ""
        val read = AlertLine.parse(condition.split(' ')) as? AlertAsk.Indicator
        val same = read != null && read.formula == alert.formula && read.frame == alert.frame && read.repeat == alert.repeat
        // A label that is only the condition as typed (`price < 699`) is not a name.
        val typed = (Formula.parse(alert.label) as? Formula.Parsed.Ok)?.query?.let(Formula::format)
        return ListedAlert(
            indicatorId(alert.id), alert.id, false, alert.symbol, indicatorText(alert), alert.armed, note,
            retype = "alert ${alert.symbol} $condition".takeIf { same },
            named = typed != alert.formula && alert.label != read?.label.orEmpty().ifBlank { alert.formula }.take(60),
        )
    }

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
        last: Double? = null,
        atMillis: Long? = null,
    ): AlertStep {
        val same = held.filter {
            it.rule.symbol == symbol && it.rule.kind == kind && (!kind.needsThreshold || it.rule.threshold == threshold)
        }
        same.firstOrNull { it.armed }?.let {
            return AlertStep.Refuse("Already set (${priceId(it.rule.id)}). Nothing was changed.")
        }
        // Price alerts ring as soon as the level is true, not on crossing.
        val rule = PriceAlertRule(0, symbol, kind, threshold)
        val now = judged(symbol, kind, quote, last, atMillis, nowMillis)
        // Its own stamp as the time, so a shut market's price is compared exactly as the worker compares a live one.
        if (now != null && PriceAlerts.check(listOf(rule), mapOf(symbol to now), now.timestampMillis ?: nowMillis).isNotEmpty()) {
            val from = if (now === quote) "" else now.timestampMillis?.let { " (last session, ${time(it)})" }.orEmpty()
            return AlertStep.Refuse("$symbol is already at ${PriceAlerts.rupees(now.ltp!!)}$from: ${priceText(rule)} is true now. Nothing was set.")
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

    /**
     * The price a new alert can be judged on: a quote the worker would read, or, for a price level with the
     * market shut, [last] from the last session. A day's move, open, VWAP and volume start again next session.
     */
    private fun judged(
        symbol: String,
        kind: PriceAlertKind,
        quote: DeskPayload?,
        last: Double?,
        atMillis: Long?,
        nowMillis: Long,
    ): DeskPayload? {
        if (checkable(kind, quote, nowMillis)) return quote
        if (!kind.isPrice || last == null || atMillis == null || MarketClock.phase(nowMillis) == MarketPhase.OPEN) return null
        if (day(atMillis) < day(MarketClock.lastCloseMillis(nowMillis))) return null
        return DeskPayload(symbol, DeskPayload.KIND_QUOTE, atMillis, ltp = last)
    }

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    /** [last] and [atMillis] are the newest price on the phone, live or not. */
    fun priceSet(
        rule: PriceAlertRule,
        rearmed: Boolean,
        quote: DeskPayload?,
        last: Double?,
        atMillis: Long?,
        nowMillis: Long,
    ): String {
        val judged = judged(rule.symbol, rule.kind, quote, last, atMillis, nowMillis)
        val price = when {
            judged != null && judged === quote -> " (now ${PriceAlerts.rupees(judged.ltp!!)})"
            last != null -> " (last ${PriceAlerts.rupees(last)}${atMillis?.let { " at ${time(it)}" }.orEmpty()})"
            else -> ""
        }
        val unchecked = when {
            judged != null -> ""
            !rule.kind.isPrice && MarketClock.phase(nowMillis) != MarketPhase.OPEN -> " The market is shut, so it is judged from the next session."
            else -> " It could not be checked against a live price."
        }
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
    fun indicatorSet(alert: IndicatorAlert, key: String, label: String, rearmed: Boolean, checked: Boolean): String {
        val rings = if (alert.repeat) "Rings every time." else "Rings once, then waits to be re-armed."
        val now = when {
            // An alert starting from "no" rings at its first true check; one starting from unknown only takes note.
            !checked && alert.lastHeld == false && !rearmed ->
                " It could not be checked, as there are not enough bars: it may ring as soon as they arrive."
            !checked -> " It could not be checked, as there are not enough bars: it starts watching when they arrive."
            alert.lastHeld == true -> " It is true now, so it rings the next time it becomes true."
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
        val paused = shown.count { it.paused }
        val rung = shown.size - armed - paused
        val head = "$armed armed" + (if (paused > 0) ", $paused paused" else "") + if (rung > 0) ", $rung rung" else ""
        val lines = shown.map {
            when {
                it.armed -> line(it)
                it.paused -> "${line(it)}. ${PriceAlerts.PAUSED}"
                else -> "${line(it)}, ${it.note.ifEmpty { "rung" }}"
            }
        }
        return DeskAnswer((listOf(head) + capped(lines)).joinToString("\n"), shown.map { it.symbol }.distinct())
    }

    /** Null unless the words are one id, one stock, or `all`, with `yes` after `all` alone. */
    fun unalertAsk(args: List<String>): UnalertAsk? {
        val word = args.firstOrNull() ?: return null
        val yes = args.size == 2 && word.equals("all", ignoreCase = true) && args[1].equals("yes", ignoreCase = true)
        return UnalertAsk(word, yes).takeIf { args.size == 1 || yes }
    }

    /** The refusal when more was typed than a command reads; null otherwise. */
    fun tooMany(args: List<String>, most: Int, usage: String): String? =
        if (args.size <= most) null else "That is more than `$usage` takes. Nothing was changed."

    /** [yes] is the second word that `all` needs. */
    fun unalert(word: String, yes: Boolean, all: List<ListedAlert>): UnalertPick {
        if (word.equals("all", ignoreCase = true)) {
            return when {
                all.isEmpty() -> UnalertPick.Refuse("No alerts set. Nothing was changed.")
                !yes -> UnalertPick.Refuse("This removes ${counted(all.size, "alert")}. Send `unalert all yes`. Nothing was changed.")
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

    /** Every alert that went is listed as the line that sets it again, however many: there is no other record of them. */
    fun removed(alerts: List<ListedAlert>, zerodha: Boolean): DeskAnswer {
        val head = if (alerts.size == 1) "Removed: ${alerts[0].symbol} ${alerts[0].text}. To set it again:"
        else "Removed ${counted(alerts.size, "alert")}. To set them again:"
        val lines = alerts.map { it.retype ?: "${it.symbol} ${it.text}: cannot be typed, so set it on the stock's page." }
        val name = if (alerts.any { it.named }) listOf("Typed again, an alert does not get back a name you gave it.") else emptyList()
        val kept = if (zerodha) listOf("Alerts kept at Zerodha are separate and were not changed.") else emptyList()
        return DeskAnswer((listOf(head) + lines + name + kept).joinToString("\n"), alerts.map { it.symbol }.distinct())
    }

    // ---- the watchlist ----

    /** [manual] is the level it was followed at by hand, null when it was not. */
    fun follow(symbol: String, manual: WatchTier?, held: Boolean): FollowStep {
        if (manual != null) return FollowStep(false, "You already follow $symbol (${manual.label}). Nothing was changed.")
        val also = if (held) " It is also one of your holdings." else ""
        return FollowStep(true, "Following $symbol. Its news, results dates and scans are now watched.$also `unfollow $symbol` undoes it.")
    }

    /**
     * [atZerodha] holdings keep a row in the watchlist of their own; holdings [typed] in by
     * hand do not, so unfollowing one stops what only followed stocks get.
     */
    fun unfollow(symbol: String, manual: WatchTier?, atZerodha: Boolean, typed: Boolean, alerts: Int): FollowStep {
        if (manual == null) {
            return FollowStep(
                false,
                when {
                    atZerodha -> "$symbol is here because you hold it, not because you follow it. Nothing was changed."
                    typed -> "You hold $symbol but do not follow it. Nothing was changed."
                    else -> "You do not follow $symbol. Nothing was changed."
                },
            )
        }
        val stays = when {
            atZerodha -> " It stays watched while you hold it."
            typed -> " Holding it by a typed entry does not keep it watched: its news is no longer alerted as yours and " +
                "results reminders stop. Insider, delivery, linked-company and strategy notices continue."
            else -> ""
        }
        val stand = when (alerts) {
            0 -> ""
            1 -> " Its 1 alert still stands."
            else -> " Its $alerts alerts still stand."
        }
        val level = if (manual == WatchTier.DEFAULT) "" else ", as ${WatchTier.DEFAULT.label}"
        return FollowStep(true, "Unfollowed $symbol (it was set to ${manual.label}).$stays$stand `follow $symbol` adds it again$level.")
    }

    /** [held] are the stocks held, to list those watched only for that reason. */
    fun watchlist(manual: Map<String, WatchTier>, held: Set<String>, quotes: Map<String, DeskPayload>, nowMillis: Long): DeskAnswer {
        val followed = manual.keys.sorted()
        val others = (held - manual.keys).sorted()
        val also = if (others.isEmpty()) null
        else "Also held, not followed: ${capped(others).joinToString(", ")}"
        if (followed.isEmpty()) {
            return DeskAnswer(listOfNotNull("You follow no stocks. `follow BEL` adds one.", also).joinToString("\n"), others)
        }
        val lines = followed.map { symbol ->
            val tier = manual.getValue(symbol).takeIf { it != WatchTier.DEFAULT }?.let { " (${it.label})" }.orEmpty()
            "$symbol$tier ${quoted(quotes[symbol], nowMillis)}"
        }
        val text = (listOf("You follow ${counted(followed.size, "stock")}.") + capped(lines) + listOfNotNull(also)).joinToString("\n")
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
