package com.abhinavxt.newsforge.ui.ask

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.assist.AskContext
import com.abhinavxt.newsforge.core.assist.AskField
import com.abhinavxt.newsforge.core.research.Technicals
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.AssistantAnswer
import com.abhinavxt.newsforge.data.AssistantModel
import com.abhinavxt.newsforge.data.AssistantService
import com.abhinavxt.newsforge.data.ChatTurn
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SwitchRow
import com.abhinavxt.newsforge.ui.theme.Chalk500
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

data class AskUiState(
    val turns: List<ChatTurn> = emptyList(),
    val thinking: Boolean = false,
    val error: String? = null,
    /** A question that did not get through, waiting to go back into the field. */
    val unsent: String? = null,
    val hasKey: Boolean = false,
    val model: AssistantModel = AssistantModel.OPUS,
    /** Whether Gemini may see what the reader holds. */
    val holdingsForGemini: Boolean = false,
    /** Characters of data the assistant was given; shown so the reader knows what it sees. */
    val dataSize: Int = 0,
) {
    val seesHoldings: Boolean get() = model.service == AssistantService.CLAUDE || holdingsForGemini
}

/**
 * Ask NewsForge. The snapshot is built once per session and reused for follow-ups, so the
 * conversation reads one consistent picture and the prompt cache holds.
 */
class AskViewModel(private val app: AppContainer, private val clock: () -> Long = System::currentTimeMillis) : ViewModel() {
    private val state = MutableStateFlow(
        AskUiState(
            hasKey = app.assistantRepository.apiKey.value.isNotBlank(), model = app.assistantRepository.model.value,
            holdingsForGemini = app.assistantRepository.holdingsForGemini.value,
        ),
    )
    val uiState: StateFlow<AskUiState> = state.asStateFlow()
    private var data: String? = null

    /** Whether [data], and so the answers to it, may say what the reader holds. */
    private var dataHasHoldings = false

    fun setKey(key: String) {
        app.assistantRepository.setApiKey(key)
        state.update { it.copy(hasKey = key.isNotBlank(), error = null) }
    }

    fun setModel(model: AssistantModel) {
        if (state.value.thinking) return
        // Another service must not be handed what this one was told.
        if (model.service != state.value.model.service) newChat()
        app.assistantRepository.setModel(model)
        state.update { it.copy(model = model, hasKey = app.assistantRepository.apiKey.value.isNotBlank(), error = null) }
    }

    fun setHoldingsForGemini(allowed: Boolean) {
        if (state.value.thinking) return
        newChat()
        app.assistantRepository.setHoldingsForGemini(allowed)
        state.update { it.copy(holdingsForGemini = allowed) }
    }

    fun newChat() {
        data = null
        state.update { it.copy(turns = emptyList(), error = null, unsent = null, dataSize = 0) }
    }

    /** The stock of the page the next question is asked from. Send sets it each time, null for none. */
    var about: String? = null

    fun ask(question: String) {
        val q = question.trim()
        if (q.isEmpty() || state.value.thinking) return
        val stock = about
        val turns = state.value.turns + ChatTurn(true, q)
        state.update { it.copy(turns = turns, thinking = true, error = null, unsent = null) }
        viewModelScope.launch {
            try {
                val base = data ?: app.assistantRepository.maySendHoldings.let { may -> snapshot(may).also { dataHasHoldings = may } }.also {
                    data = it
                    state.update { s -> s.copy(dataSize = it.length) }
                }
                // A stock named in the question gets its own detail, after the cached part.
                val detail = stockDetail(q, stock)
                val history = if (detail.isEmpty()) turns else turns.dropLast(1) + ChatTurn(true, "$q\n\n$detail")
                when (val answer = app.assistantRepository.ask(history, base, dataHasHoldings) { detailOf(it, fetch = true) }) {
                    is AssistantAnswer.Ok -> state.update { it.copy(turns = it.turns + ChatTurn(false, answer.text), thinking = false) }
                    is AssistantAnswer.Failed -> failed(q, answer.message)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(q, e.message ?: "Something went wrong.")
            }
        }
    }

    private fun failed(question: String, why: String) {
        state.update { it.copy(turns = it.turns.dropLast(1), thinking = false, error = why, unsent = question) }
    }

    fun unsentTaken() {
        state.update { it.copy(unsent = null) }
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        withTimeoutOrNull(15_000) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun snapshot(withHoldings: Boolean): String {
        val now = clock()
        val quotes = app.quoteRepository.quotes().value
        val followed = guard { app.repository.watchlistSymbols() }.orEmpty()
        // Held stocks are scored, scanned and watched for insiders too, so each of those lists would name them.
        val held = if (withHoldings) app.holdingsRepository.holdings.value else emptyList()
        val strengths = guard { app.strengthRepository.latest() }.orEmpty().filter { withHoldings || it.symbol in followed }
        val bySymbol = strengths.associateBy { it.symbol }

        val market = buildList {
            app.quoteRepository.breadth().value?.let { b ->
                add("${b.index}: ${b.advances} up, ${b.declines} down, median ${AskContext.pct(b.medianChangePercent)}")
            }
            val sectors = app.quoteRepository.sectorBreadth().value.values.sortedByDescending { it.medianChangePercent }
            if (sectors.isNotEmpty()) {
                add("Strongest sectors: " + sectors.take(3).joinToString { "${it.sector.label} ${AskContext.pct(it.medianChangePercent)}" })
                add("Weakest sectors: " + sectors.takeLast(3).reversed().joinToString { "${it.sector.label} ${AskContext.pct(it.medianChangePercent)}" })
            }
            app.quoteRepository.movers().value?.let { m ->
                add("Top gainers: " + m.gainers.take(5).joinToString { "${it.symbol} ${AskContext.pct(it.changePercent)}" })
                add("Top losers: " + m.losers.take(5).joinToString { "${it.symbol} ${AskContext.pct(it.changePercent)}" })
            }
            app.marketExtrasRepository.globalCues().value.takeIf { it.isNotEmpty() }?.let { cues ->
                add("World: " + cues.take(10).joinToString { c -> "${c.label} ${String.format(Locale.US, "%,.2f", c.last)}" + (c.changePercent?.let { " (${AskContext.pct(it)})" } ?: "") })
            }
            app.marketDataRepository.derivatives().value.participant("FII")?.let { f ->
                add("FII index futures: ${f.indexFuturesLong} long vs ${f.indexFuturesShort} short contracts; index calls long ${f.indexCallsLong}, puts long ${f.indexPutsLong}")
            }
        }

        val stories = guard { app.repository.stories().first() }.orEmpty()
            .filter { now - it.article.publishedAt <= 36L * 3600_000 }
            .sortedByDescending { it.score }
            .take(AskContext.MAX_STORIES)
        val sizes = guard { app.researchRepository.companySizes(stories.flatMap { it.article.symbols }.toSet()) }.orEmpty()

        val scanSymbols = (followed.keys + held.map { it.symbol }).toSet()
        val bars = guard { app.candleRepository.dailySeries(scanSymbols).first() }.orEmpty()
        val rules = app.scanPreferences.current().custom + ScanRule.BUILT_IN
        val gaps = EventGaps.all(bars, guard { app.priceEventsNow() }?.let { it::between })
        // Delivery files still loading must not use up the limit the other company scans share.
        val facts = guard { app.factsRepository.of(rules, bars, gaps, filesMillis = FILES_MS) }.orEmpty()
        val scanLines = AskContext.scans(bars, rules, facts, gaps, newerThanMillis = now - 5L * 86_400_000)

        val alerts = buildList {
            guard { app.priceAlertRepository.all().first() }.orEmpty().filter { withHoldings || it.rule.symbol in followed }.forEach { a ->
                add("${a.rule.symbol}: ${com.abhinavxt.newsforge.core.quote.PriceAlerts.describe(a.rule.kind, a.rule.threshold)}" + if (a.triggeredAt != null) " (fired)" else if (a.paused) " (paused: check the level)" else " (armed)")
            }
            app.indicatorAlertRepository.alerts.value.filter { withHoldings || it.symbol in followed }.forEach { a -> add("${a.symbol}: ${a.label} [${a.formula}, ${a.frame.label} bars]" + if (a.armed) " (armed)" else " (fired)") }
        }

        val insiders = guard { app.marketExtrasRepository.insiderBook(scanSymbols, days = 30) }?.trades.orEmpty()
            .filter { it.buy != null && (it.valueRupees ?: 0.0) > 0 }
            .take(25)
            .map { t -> "${t.symbol}: ${t.person} (${t.category}) ${if (t.buy == true) "bought" else "sold"} ${AskContext.rupees(t.valueRupees ?: 0.0)} via ${t.mode}" + (t.tradeDate?.let { " on $it" } ?: "") }

        val snap = AskContext.Snapshot(
            nowMillis = now,
            market = market,
            followed = followed.keys.sorted().map { s ->
                val q = quotes[s]
                AskContext.Quote(s, q?.ltp, q?.changePercent, followed[s]?.name?.lowercase().takeIf { withHoldings })
            },
            holdings = held.map { h ->
                val q = quotes[h.symbol]
                val b = bySymbol[h.symbol]
                AskContext.HoldingLine(h.symbol, h.quantity, h.averagePrice, q?.ltp, q?.changePercent, b?.score, b?.verdict?.label, h.reasonText?.replace('\n', ' '))
            },
            strengths = strengths.take(40).map { AskContext.Strength(it.symbol, it.score, it.verdict.label, it.day, it.topFor, it.topAgainst) },
            stories = stories.map { s ->
                val a = s.article
                AskContext.Story(
                    a.title, a.category.label, a.symbols, a.sourceName, a.publishedAt,
                    a.symbols.singleOrNull()?.let { com.abhinavxt.newsforge.core.research.FilingImpact.of(a.title, a.category, sizes[it])?.summary },
                )
            },
            scans = scanLines,
            alerts = alerts,
            holdingsWithheld = !withHoldings,
            extra = listOfNotNull(insiders.takeIf { it.isNotEmpty() }?.let { AskContext.Section("Insider trades, last 30 days", it) }),
        )
        return AskContext.render(snap)
    }

    /** Technicals, fundamentals and the score's reasons for the page's stock and those named in the question. */
    private suspend fun stockDetail(question: String, about: String?): String {
        val known = (app.holdingsRepository.symbols() + (guard { app.repository.watchlistSymbols() }?.keys.orEmpty()) +
            (guard { app.strengthRepository.latest() }.orEmpty().map { it.symbol })).toSet()
        val words = AskContext.mentionedSymbols(question, known).ifEmpty {
            // Not one the app follows: try the exchange's list for a word that is a symbol.
            val candidates = Regex("\\b[A-Z][A-Z0-9&]{2,14}\\b").findAll(question).map { it.value }.distinct().take(3).toList()
            val found = ArrayList<String>()
            for (w in candidates) if (guard { app.symbolDirectory.search(w, 3) }.orEmpty().any { it.symbol == w }) found += w
            found
        }
        val stocks = AskContext.asked(about, words)
        return if (stocks.isEmpty()) "" else about?.let(AskContext::aboutLine).orEmpty() + detailOf(stocks, fetch = false)
    }

    /** What the app holds on [words]; with [fetch], also what it can download on a stock it does not follow. */
    private suspend fun detailOf(words: List<String>, fetch: Boolean): String =
        buildString {
            append("[App data for the stocks named]\n")
            for (symbol in words) {
                val bars = guard { app.candleRepository.dailyBars(symbol, 300) }.orEmpty()
                if (bars.isEmpty() && guard { app.symbolDirectory.search(symbol, 3) }.orEmpty().none { it.symbol == symbol }) {
                    append("\n$symbol: not a symbol the app knows\n")
                    continue
                }
                val quote = app.quoteRepository.quotes().value[symbol]
                val technicals = Technicals.from(bars, quote?.ltp)
                append("\n$symbol\n")
                if (technicals != null) {
                    val events = guard { app.priceEventsNow() }?.let { it::between }
                    val (t, hidden) = AskContext.guarded(technicals, bars, EventGaps.of(symbol, IndicatorAlerts.withLive(bars, quote, clock()), events))
                    append("- Last ${AskContext.rupees(t.last)}; returns ")
                    append(t.returns.entries.joinToString { "${it.key} ${AskContext.pct(it.value)}" })
                    append("\n- SMA20 ${t.sma20?.let { AskContext.rupees(it) } ?: "?"}, SMA50 ${t.sma50?.let { AskContext.rupees(it) } ?: "?"}, SMA200 ${t.sma200?.let { AskContext.rupees(it) } ?: "?"}")
                    append("; RSI ${t.rsi?.let { String.format(Locale.US, "%.1f", it) } ?: "?"}; ATR ${t.atrPercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: "?"}")
                    t.belowHighPercent?.let { append("; ${String.format(Locale.US, "%.1f", it)}% below 52-week high") }
                    append('\n')
                    hidden?.let { append("- ").append(it).append('\n') }
                    append("- Indicators now: ").append(IndicatorAlerts.context(IndicatorAlerts.withLive(bars, quote, clock()))).append('\n')
                }
                val fundamentals = app.researchRepository.cachedFundamentals(symbol)
                    ?: if (fetch) guard { app.researchRepository.fundamentals(symbol) } else null
                fundamentals?.let { f ->
                    append("- Fundamentals: m-cap ${f.marketCapCrore?.let { String.format(Locale.US, "₹%,.0f cr", it) } ?: "?"}, P/E ${f.pe ?: "?"}, ROE ${f.roe ?: "?"}%, ROCE ${f.roce ?: "?"}%")
                    append(", promoters ${f.promoterHolding ?: "?"}% (change ${f.promoterChange ?: "?"}), FII ${f.fiiHolding ?: "?"}%, DII ${f.diiHolding ?: "?"}%")
                    f.salesYoY?.let { append(", sales YoY ${AskContext.pct(it)}") }
                    f.profitYoY?.let { append(", profit YoY ${AskContext.pct(it)}") }
                    append('\n')
                    if (f.pros.isNotEmpty()) append("- Pros: ").append(f.pros.take(3).joinToString("; ")).append('\n')
                    if (f.cons.isNotEmpty()) append("- Cons: ").append(f.cons.take(3).joinToString("; ")).append('\n')
                }
                guard { app.strengthRepository.latest() }.orEmpty().firstOrNull { it.symbol == symbol }?.let { b ->
                    append("- Buy strength ${b.score} ${b.verdict.label} on ${b.day}; ")
                    append(b.pillars.entries.joinToString { "${it.key.label} ${it.value}" }).append('\n')
                }
                guard { app.repository.storiesForSymbol(symbol).first() }.orEmpty().take(8).forEach { s ->
                    append("- Story: ${s.article.title} (${s.article.sourceName})\n")
                }
            }
        }

    companion object {
        private const val FILES_MS = 5_000L

        fun factory(app: AppContainer): ViewModelProvider.Factory = viewModelFactory { initializer { AskViewModel(app) } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskScreen(
    state: AskUiState,
    vm: AskViewModel,
    onBack: () -> Unit,
    /** The stock of the page this was opened from. */
    symbol: String? = null,
    modifier: Modifier = Modifier,
    /** A question to put in the field, not to send. */
    draft: String? = null,
    onDraftTaken: () -> Unit = {},
) {
    var input by rememberSaveable { mutableStateOf("") }
    var cleared by rememberSaveable { mutableStateOf(false) }
    val about = symbol?.takeUnless { cleared }
    LaunchedEffect(draft) {
        if (draft != null) {
            input = draft
            onDraftTaken()
        }
    }
    // Not saveable: a key that was typed and not saved stays out of the saved state.
    var keyText by remember { mutableStateOf("") }
    LaunchedEffect(state.unsent) {
        state.unsent?.let {
            input = AskField.failed(input, it)
            vm.unsentTaken()
        }
    }
    // The second tap of a double tap on the way here must not press anything on this page.
    var settled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(OPENING_MILLIS)
        settled = true
    }
    // With little height the line about the charge scrolls with the page, not above the field.
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < SHORT_WINDOW
    val charged = state.model.service == AssistantService.CLAUDE && state.hasKey
    var settings by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(state.turns.size, state.thinking) {
        val said = state.turns.size + (if (state.thinking) 1 else 0)
        // The set-up item stands above them, and on a short window the line about the charge.
        val above = 1 + (if (charged && short) 1 else 0) + (if (about != null && short) 1 else 0)
        if (said > 0) list.animateScrollToItem(above + said - 1)
    }
    Scaffold(
        modifier = modifier.fillMaxSize().imePadding().pointerInput(settled) {
            if (!settled) awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            // A phone on its side with the keyboard up has room for the field and no more.
            if (!(short && WindowInsets.isImeVisible)) ScreenHeader(
                title = "Ask NewsForge",
                subtitle = if (state.dataSize > 0) "Reading ${state.dataSize / 1000}k characters of your data" else if (state.seesHoldings) "Answers from your market, holdings and news" else "Answers from the market, news and stocks you follow",
                onBack = onBack,
                actions = {
                    if (state.turns.isNotEmpty() && !state.thinking) IconCircleButton(R.drawable.ic_refresh, "New chat", onClick = vm::newChat)
                    IconCircleButton(R.drawable.ic_settings, "Assistant settings", onClick = { settings = !settings })
                },
            )
        },
        bottomBar = {
            Column {
                if (charged && !short) ChargeLine(Modifier.padding(top = 6.dp))
                // Where height is short it scrolls with the page, as the line about the charge does.
                if (about != null && !short) AboutChip(about, Modifier.padding(top = 6.dp)) { cleared = true }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = { Text("Ask about your stocks, the market, the news…") },
                        modifier = Modifier.weight(1f),
                        maxLines = 4,
                        enabled = state.hasKey,
                    )
                    IconCircleButton(
                        R.drawable.ic_send, "Send",
                        onClick = {
                            val sent = AskField.send(input)
                            input = sent.field
                            vm.about = about
                            sent.question?.let(vm::ask)
                        },
                        enabled = state.hasKey && input.isNotBlank() && !state.thinking,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 12.dp)) {
            if (charged && short) item(key = "charge") { ChargeLine(Modifier.padding(vertical = 4.dp)) }
            if (about != null && short) item(key = "about") { AboutChip(about, Modifier.padding(vertical = 4.dp)) { cleared = true } }
            item(key = "setup") {
                if (!state.hasKey || settings) {
                    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp)) {
                        val gemini = state.model.service == AssistantService.GEMINI
                        Text("Who answers", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                            for (m in AssistantModel.entries) NfChip(m.label, selected = state.model == m, onClick = { if (m.service != state.model.service) keyText = ""; vm.setModel(m) })
                        }
                        Text(
                            if (gemini) "Free, with a daily limit. Create a key at aistudio.google.com under API keys; it stays on this phone. " +
                                "Google may use what it is sent on the free plan to improve its products. Each question sends the market, news, the stocks you follow and their alerts."
                            else "Paid by use. Create a key in the Claude Console under API keys; it stays on this phone. " +
                                "Each question sends a snapshot of the app's data, your holdings included, to Anthropic.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Chalk500,
                            modifier = Modifier.padding(vertical = 6.dp),
                        )
                        OutlinedTextField(
                            value = keyText,
                            onValueChange = { keyText = it.trim() },
                            label = { Text((if (state.hasKey) "Replace the " else "") + "${state.model.service.label} API key") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            if (state.hasKey) TextButton(onClick = { vm.setKey(""); keyText = "" }) { Text("Remove key") }
                            TextButton(onClick = { vm.setKey(keyText); keyText = ""; settings = false }, enabled = keyText.length > 20) { Text("Save") }
                        }
                        if (gemini) {
                            SwitchRow("Send my holdings to Gemini too", state.holdingsForGemini, vm::setHoldingsForGemini)
                            Text("Changing this starts a new chat.", style = MaterialTheme.typography.labelSmall, color = Chalk500)
                        }
                    }
                }
            }
            itemsIndexed(state.turns, key = { i, _ -> "turn$i" }) { _, turn -> Bubble(turn) }
            if (state.thinking) {
                item(key = "thinking") {
                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                        Text(if (state.turns.size <= 1) "Reading your data and thinking…" else "Thinking…", style = MaterialTheme.typography.labelMedium, color = Chalk500)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    }
                }
            }
            val offered = AskField.offered(input, AskContext.suggestions(about, state.seesHoldings))
            if ((state.turns.isEmpty() || about != null && !state.thinking) && state.hasKey && offered.isNotEmpty()) {
                item(key = "suggest") {
                    Column(Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp)) {
                        Text("Try", style = MaterialTheme.typography.labelMedium, color = Chalk500)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                            for (s in offered) NfChip(s, selected = false, onClick = { input = AskField.suggestion(input, s) })
                        }
                    }
                }
            }
            state.error?.let { e ->
                item(key = "error") {
                    Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 6.dp))
                }
            }
            item(key = "note") {
                Text(
                    "Answers come from the app's data and can be wrong. They are not investment advice.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Chalk500,
                    modifier = Modifier.padding(horizontal = ScreenGutter, vertical = 8.dp),
                )
            }
        }
    }
}

/** Says which stock's detail goes with each question, and takes it off. */
@Composable
private fun AboutChip(symbol: String, modifier: Modifier, onClear: () -> Unit) {
    NfChip(
        "About $symbol  \u2715",
        selected = true,
        onClick = onClear,
        modifier = modifier.padding(horizontal = ScreenGutter).semantics { contentDescription = "About $symbol. Clear" },
    )
}

@Composable
private fun ChargeLine(modifier: Modifier = Modifier) {
    Text(
        "Each question is charged to your Claude key and sends your holdings and app data to Anthropic.",
        style = MaterialTheme.typography.labelSmall,
        color = Chalk500,
        modifier = modifier.padding(horizontal = ScreenGutter),
    )
}

/** Longer than a double tap. */
private const val OPENING_MILLIS = 600L

/** Below this a window is a phone on its side; portrait is well over it. */
internal val SHORT_WINDOW = 480.dp

@Composable
internal fun Bubble(turn: ChatTurn) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
        contentAlignment = if (turn.fromUser) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        SelectionContainer {
            Text(
                turn.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (turn.fromUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .widthIn(max = 340.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (turn.fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}
