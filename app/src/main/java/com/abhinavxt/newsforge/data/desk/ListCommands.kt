package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.AlertAsk
import com.abhinavxt.newsforge.core.desk.AlertLine
import com.abhinavxt.newsforge.core.desk.AlertStep
import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.FollowStep
import com.abhinavxt.newsforge.core.desk.HeldPriceAlert
import com.abhinavxt.newsforge.core.desk.ListAnswers
import com.abhinavxt.newsforge.core.desk.ListedAlert
import com.abhinavxt.newsforge.core.desk.MuteAsk
import com.abhinavxt.newsforge.core.desk.UnalertPick
import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.mute.MuteRules
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceAlertRule
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.scan.SymbolSignalsBuilder
import com.abhinavxt.newsforge.core.ta.Timeframe
import com.abhinavxt.newsforge.core.scan.EventLookup
import com.abhinavxt.newsforge.data.indicatorHolds
import com.abhinavxt.newsforge.data.model.WatchlistView
import com.abhinavxt.newsforge.data.newIndicatorAlert
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.work.tolerate
import kotlinx.coroutines.flow.first

/** Alerts, the watchlist and mutes: everything typed that changes what the app watches. */
class ListCommands(private val app: AppContainer) {
    private val lookup = DeskLookup(app)

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.ALERT to ::alert,
        DeskCommand.ALERTS to ::alerts,
        DeskCommand.UNALERT to ::unalert,
        DeskCommand.FOLLOW to ::follow,
        DeskCommand.UNFOLLOW to ::unfollow,
        DeskCommand.WATCHLIST to ::watchlist,
        DeskCommand.MUTE to ::mute,
        DeskCommand.UNMUTE to ::unmute,
        DeskCommand.MUTES to ::mutes,
    )

    private fun say(text: String) = DeskReply.Say(DeskAnswer(text))

    private suspend fun symbol(line: DeskLine.Run, unchanged: String = "Nothing was changed."): String = try {
        lookup.symbol(line.args.firstOrNull(), line.command.usage).symbol
    } catch (e: DeskProblem) {
        throw DeskProblem("${e.message} $unchanged")
    }

    // ---- alerts ----

    private suspend fun alert(line: DeskLine.Run): DeskReply {
        val symbol = symbol(line, NOT_SET)
        return when (val ask = AlertLine.parse(line.args.drop(1))) {
            is AlertAsk.Bad -> say("${ask.message} $NOT_SET")
            AlertAsk.OpeningRange -> say(
                "Opening-range breaks on followed stocks are already announced." +
                    (if (app.tradingPreferences.settings.value.rangeBreakAlerts) "" else " That setting is off; turn it on under Today.") +
                    " $NOT_SET",
            )
            is AlertAsk.Price -> priceAlert(symbol, ask.kind, ask.threshold, priceOf(symbol))
            is AlertAsk.Level -> {
                val bar = SymbolSignalsBuilder.completedSession(finishedDaily(symbol, 250), System.currentTimeMillis())
                    ?: return say("No finished session for $symbol on the phone yet. $NOT_SET")
                val level = if (ask.high) bar.high else bar.low
                priceAlert(
                    symbol,
                    if (ask.high) PriceAlertKind.ABOVE else PriceAlertKind.BELOW,
                    level,
                    priceOf(symbol),
                    " That is the ${if (ask.high) "high" else "low"} of ${ListAnswers.time(bar.openTimeMillis).substringBeforeLast(' ')}, fixed at that figure.",
                )
            }
            is AlertAsk.Vwap -> {
                val price = priceOf(symbol)
                val up = ask.up ?: run {
                    val quote = price?.quote?.takeIf { ListAnswers.checkable(PriceAlertKind.ABOVE_VWAP, it, System.currentTimeMillis()) }
                        ?: return say("$symbol's VWAP is not known right now. Say `vwap up` or `vwap down`. $NOT_SET")
                    quote.aboveVwap != true
                }
                priceAlert(symbol, if (up) PriceAlertKind.ABOVE_VWAP else PriceAlertKind.BELOW_VWAP, 0.0, price)
            }
            is AlertAsk.Indicator -> indicatorAlert(symbol, ask)
        }
    }

    /** Finished sessions only: the stored bars may be days old, or hold a copy of a day still trading. */
    private suspend fun finishedDaily(symbol: String, wanted: Int): List<Candle> {
        tolerate("Desk", "alert bars") { app.candleRepository.request(symbol, CandleInterval.DAY) }
        return app.candleRepository.dailyBars(symbol, wanted, upToLastClose = true)
    }

    /** Also asks for a live quote when the market is open. Null when there is no price at all. */
    private suspend fun priceOf(symbol: String): DeskPrice? = try {
        lookup.price(symbol)
    } catch (_: DeskProblem) {
        null
    }

    private fun priceAlert(
        symbol: String,
        kind: PriceAlertKind,
        threshold: Double,
        price: DeskPrice?,
        also: String = "",
    ) = DeskReply.Change {
        val repo = app.priceAlertRepository
        val now = System.currentTimeMillis()
        val quote = app.quoteRepository.quotes().value[symbol]
        val held = repo.all().first().map { HeldPriceAlert(it.rule, it.triggeredAt == null) }
        val step = ListAnswers.priceStep(symbol, kind, threshold, held, quote, now, price?.last, price?.atMillis)
        val id = when (step) {
            is AlertStep.Refuse -> return@Change DeskAnswer(step.text, listOf(symbol))
            is AlertStep.Rearm -> step.key.toLong().also { repo.rearm(it) }
            AlertStep.Add -> {
                repo.add(symbol, kind, threshold)
                // add() returns nothing; the newest matching row is the one just written.
                repo.all().first().map { it.rule }
                    .filter { it.symbol == symbol && it.kind == kind && it.threshold == threshold }
                    .maxOf { it.id }
            }
        }
        val rule = PriceAlertRule(id, symbol, kind, threshold)
        val text = ListAnswers.priceSet(rule, step is AlertStep.Rearm, quote, price?.last, price?.atMillis, now)
        DeskAnswer(text + also, listOf(symbol))
    }

    private suspend fun indicatorAlert(symbol: String, ask: AlertAsk.Indicator): DeskReply {
        val events: EventLookup? = app.priceEventsNow()?.let { it::between }
        fun build(daily: List<Candle>, five: List<Candle>, one: List<Candle>, now: Long) =
            newIndicatorAlert(symbol, ask.label, ask.formula, ask.repeat, ask.frame, daily, five, one, now, events)
        // Refused before anything is fetched.
        build(emptyList(), emptyList(), emptyList(), System.currentTimeMillis()).exceptionOrNull()?.let { return say("${it.message}. $NOT_SET") }

        val candles = app.candleRepository
        val daily = finishedDaily(symbol, 300)
        val intraday = ask.frame != Timeframe.DAY
        // So the bars start arriving now, not at the next check.
        if (intraday || IndicatorAlerts.needsAgreement(ask.formula)) {
            tolerate("Desk", "alert bars") {
                candles.request(symbol, if (intraday) ask.frame.source else CandleInterval.FIVE_MINUTE)
            }
        }
        val five = candles.series(symbol, CandleInterval.FIVE_MINUTE, candles.keepMillis(CandleInterval.FIVE_MINUTE)).first()
        val one = candles.series(symbol, CandleInterval.MINUTE).first()
        priceOf(symbol)

        return DeskReply.Change {
            val repo = app.indicatorAlertRepository
            val now = System.currentTimeMillis()
            val live = IndicatorAlerts.withLive(daily, app.quoteRepository.quotes().value[symbol], now)
            val alert = build(live, five, one, now).getOrThrow()
            val step = ListAnswers.indicatorStep(alert, repo.alerts.value)
            val key = when (step) {
                is AlertStep.Refuse -> return@Change DeskAnswer(step.text, listOf(symbol))
                is AlertStep.Rearm -> step.key.also {
                    repo.rearm(it)
                    repo.setRepeat(it, ask.repeat)
                }
                AlertStep.Add -> alert.id.also { repo.add(alert) }
            }
            // A re-armed alert keeps its stored name, and judges afresh at the next check.
            val label = repo.alerts.value.firstOrNull { it.id == key }?.label ?: alert.label
            val checked = indicatorHolds(symbol, alert.formula, alert.frame, live, five, one, now, events = null) != null
            DeskAnswer(ListAnswers.indicatorSet(alert, key, label, step is AlertStep.Rearm, checked), listOf(symbol))
        }
    }

    private suspend fun listed(): List<ListedAlert> {
        val prices = app.priceAlertRepository.all().first().map { item ->
            val rung = item.triggeredAt?.let { at ->
                "rang" + item.triggeredPrice?.let { " at ${PriceAlerts.rupees(it)}" }.orEmpty() + " on ${ListAnswers.time(at)}"
            }.orEmpty()
            ListAnswers.listedPrice(item.rule, item.triggeredAt == null, rung)
        }
        val indicators = app.indicatorAlertRepository.alerts.value.map { a ->
            ListAnswers.listedIndicator(a, a.lastFiredMillis?.let { "rang on ${ListAnswers.time(it)}" }.orEmpty())
        }
        return prices + indicators
    }

    /** An alias becomes its ticker; an alert's own symbol needs no directory. */
    private suspend fun alertSymbol(word: String, all: List<ListedAlert>, line: DeskLine.Run): String =
        if (all.any { it.symbol.equals(word, ignoreCase = true) }) word.uppercase() else symbol(line)

    private suspend fun alerts(line: DeskLine.Run): DeskReply {
        ListAnswers.tooMany(line.args, 1, line.command.usage)?.let { return say(it) }
        val all = listed()
        val symbol = line.args.firstOrNull()?.let { alertSymbol(it, all, line) }
        return DeskReply.Say(ListAnswers.alerts(all, symbol))
    }

    private suspend fun unalert(line: DeskLine.Run): DeskReply {
        val (typed, yes) = ListAnswers.unalertAsk(line.args)
            ?: return say("Nothing was removed. Send one id, one stock, or `all yes`: ${line.command.usage}.")
        val before = listed()
        val asTyped = typed.equals("all", ignoreCase = true) || typed.matches(Regex("[pPiI]\\d+"))
        val word = if (asTyped) typed else alertSymbol(typed, before, line)
        return DeskReply.Change {
            when (val pick = ListAnswers.unalert(word, yes, listed())) {
                is UnalertPick.Refuse -> DeskAnswer(pick.text)
                is UnalertPick.Remove -> {
                    for (alert in pick.alerts) {
                        if (alert.isPrice) app.priceAlertRepository.remove(alert.key.toLong())
                        else app.indicatorAlertRepository.remove(alert.key)
                    }
                    ListAnswers.removed(pick.alerts, app.kiteRepository.alerts.value.orEmpty().isNotEmpty())
                }
            }
        }
    }

    // ---- the watchlist ----

    private fun typedHoldings(): Set<String> = app.holdingsRepository.holdings.value.map { it.symbol.uppercase() }.toSet()

    private suspend fun follow(line: DeskLine.Run): DeskReply = flip(line) { symbol, view ->
        ListAnswers.follow(symbol, view.manual[symbol], symbol in view.desk || symbol in typedHoldings())
    }

    private suspend fun unfollow(line: DeskLine.Run): DeskReply = flip(line) { symbol, view ->
        val alerts = listed().count { it.armed && it.symbol.equals(symbol, ignoreCase = true) }
        ListAnswers.unfollow(symbol, view.manual[symbol], symbol in view.desk, symbol in typedHoldings(), alerts)
    }

    private suspend fun flip(line: DeskLine.Run, step: suspend (String, WatchlistView) -> FollowStep): DeskReply {
        ListAnswers.tooMany(line.args, 1, line.command.usage)?.let { return say(it) }
        val symbol = symbol(line)
        return DeskReply.Change {
            // Read here because the toggle flips whatever it finds.
            val next = step(symbol, app.repository.watchlistView().first())
            if (next.flip) app.repository.toggleWatchlist(symbol)
            DeskAnswer(next.text, listOf(symbol))
        }
    }

    private suspend fun watchlist(line: DeskLine.Run): DeskReply {
        ListAnswers.tooMany(line.args, 0, line.command.usage)?.let { return say(it) }
        val view = app.repository.watchlistView().first()
        return DeskReply.Say(
            ListAnswers.watchlist(
                view.manual, view.desk.keys + typedHoldings(), app.quoteRepository.quotes().value, System.currentTimeMillis(),
            ),
        )
    }

    // ---- mutes ----

    private suspend fun mute(line: DeskLine.Run): DeskReply {
        val rule = when (val ask = ListAnswers.muteAsk("mute", line.rest)) {
            is MuteAsk.Bad -> return say("${ask.message} Nothing was changed.")
            is MuteAsk.Rule -> ask.rule
        }
        val exact = when (rule.kind) {
            MuteKind.SYMBOL -> MuteRule(
                MuteKind.SYMBOL,
                try {
                    lookup.symbol(rule.value, line.command.usage).symbol
                } catch (e: DeskProblem) {
                    throw DeskProblem("No stock called \"${line.rest}\". To mute a phrase: `mute word ${line.rest}`. Nothing was changed.")
                },
            )
            MuteKind.SOURCE -> outlet(rule)
            MuteKind.KEYWORD ->
                if (rule.value.length >= 3) rule
                else return say("A phrase needs at least 3 characters, as it matches inside words. Nothing was changed.")
        }
        return DeskReply.Change {
            val news = app.repository
            if (news.muteRulesNow().any { it.key == exact.key }) return@Change DeskAnswer("Already muted. Nothing was changed.")
            news.addMute(exact)
            val hidden = news.stories().first().count {
                val a = it.article
                MuteRules.matches(exact, a.sourceName, "${a.title} ${a.summary.orEmpty()}", a.symbols)
            }
            val view = news.watchlistView().first()
            ListAnswers.muted(
                exact, hidden,
                followed = exact.value in view.manual,
                held = exact.value in view.desk || exact.value in typedHoldings(),
            )
        }
    }

    /** An outlet as a stored story spells it. An already muted one passes as typed, to be reported as such. */
    private suspend fun outlet(rule: MuteRule): MuteRule {
        if (app.repository.muteRulesNow().any { it.key == rule.key }) return rule
        // A story lists its lead outlet and, beside it, the others that carried it.
        val outlets = app.repository.stories().first().flatMap { listOf(it.article.sourceName) + it.article.otherSources }.distinct()
        outlets.firstOrNull { it.trim().equals(rule.value, ignoreCase = true) }?.let { return rule.copy(value = it.trim()) }
        val near = ListAnswers.nearestOutlets(rule.value, outlets)
        val meant = if (near.isEmpty()) "There are no stories on the phone to match it against."
        else "Did you mean ${near.joinToString(", ")}?"
        throw DeskProblem("No outlet called \"${rule.value}\" in the stories on the phone. $meant Nothing was changed.")
    }

    private suspend fun unmute(line: DeskLine.Run): DeskReply {
        val ask = ListAnswers.muteAsk("unmute", line.rest)
        if (ask is MuteAsk.Bad) return say("${ask.message} Nothing was changed.")
        var rule = (ask as MuteAsk.Rule).rule
        // An alias such as RIL was muted under its ticker.
        if (rule.kind == MuteKind.SYMBOL && app.repository.muteRulesNow().none { it.key == rule.key }) {
            val entry = app.symbolDirectory.search(rule.value, 50).let { DeskLookup.exact(rule.value, it) }
            if (entry != null) rule = MuteRule(MuteKind.SYMBOL, entry.symbol)
        }
        return DeskReply.Change {
            val rules = app.repository.muteRulesNow()
            val found = rules.firstOrNull { it.key == rule.key }
            if (found == null) {
                val list = ListAnswers.mutes(rules)
                DeskAnswer("That is not muted. Nothing was changed.\n${list.text}", list.symbols)
            } else {
                app.repository.removeMute(found)
                ListAnswers.unmuted(found)
            }
        }
    }

    private suspend fun mutes(line: DeskLine.Run): DeskReply {
        ListAnswers.tooMany(line.args, 0, line.command.usage)?.let { return say(it) }
        return DeskReply.Say(ListAnswers.mutes(app.repository.muteRulesNow()))
    }

    private companion object {
        const val NOT_SET = "Nothing was set."
    }
}
