@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.abhinavxt.newsforge.ui.desk

import com.abhinavxt.newsforge.ui.components.AlertHealthLine
import com.abhinavxt.newsforge.ui.theme.Mono
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.components.ControlShape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.OutlinedTextFieldDefaults
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.Pill
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.TextButton
import com.abhinavxt.newsforge.core.desk.DeskSpans
import com.abhinavxt.newsforge.core.desk.DeskSuggester
import com.abhinavxt.newsforge.core.desk.acceptSuggestion
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.abhinavxt.newsforge.data.desk.DeskJob
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.desk.AskSetup
import com.abhinavxt.newsforge.core.desk.askableLine
import com.abhinavxt.newsforge.core.desk.deskCorrection
import com.abhinavxt.newsforge.core.desk.deskQuestion
import com.abhinavxt.newsforge.core.desk.DeskAction
import com.abhinavxt.newsforge.core.desk.DeskActions
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskCommands
import com.abhinavxt.newsforge.core.desk.DeskFilter
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskMessage
import com.abhinavxt.newsforge.core.desk.DeskPins
import com.abhinavxt.newsforge.core.desk.TestAnswers
import com.abhinavxt.newsforge.ui.symbol.AddPriceAlertDialog
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.util.RelativeTime

@Composable
fun DeskScreen(
    state: DeskUiState,
    suggester: DeskSuggester,
    onMarkAllRead: () -> Unit,
    onSend: (String) -> Unit,
    onCancel: (key: String) -> Unit,
    onOpenSymbol: (String) -> Unit,
    onOpenChart: (String) -> Unit,
    onPaperTrade: (String) -> Unit,
    onSetAlert: (String, PriceAlertKind, Double) -> Unit,
    lastPrice: (String) -> Double?,
    onFilter: (DeskFilter) -> Unit,
    onPin: (String) -> Unit,
    onUnpin: (String) -> Unit,
    onMovePin: (line: String, by: Int) -> Unit,
    onPinsOpened: () -> Unit,
    onAddSchedule: (line: String, minuteOfDay: Int) -> Unit,
    onChangeSchedule: (id: String, line: String, minuteOfDay: Int) -> Unit,
    onSwitchSchedule: (id: String, on: Boolean) -> Unit,
    onRemoveSchedule: (id: String) -> Unit,
    /** Opens Ask NewsForge with the question in its field; nothing is sent from here. */
    onAsk: (question: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var command by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    // A chip opens its log at the newest row, not where another chip was scrolled to.
    val listState = key(state.filter) { rememberLazyListState() }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    // Newest first, so the top is where an answer lands. Followed only when the top is already
    // in view: scrolled back through yesterday, being yanked away would make it unreadable.
    // Landscape on a phone: the header and the bar's extras would leave the log about one answer.
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < SHORT_WINDOW

    LaunchedEffect(state.messages.firstOrNull()?.id) {
        if (listState.firstVisibleItemIndex <= FOLLOW_THRESHOLD) listState.animateScrollToItem(0)
    }

    fun send(line: String) {
        onSend(line)
        // On a short window the keyboard leaves no room for the answer.
        if (short) keyboard?.hide()
        // Typing is asking to see the answer, wherever the list was.
        scope.launch { listState.animateScrollToItem(0) }
    }

    var alerting by rememberSaveable { mutableStateOf<String?>(null) }
    alerting?.let { symbol ->
        AddPriceAlertDialog(
            lastPrice = lastPrice(symbol),
            presets = emptyList(),
            symbol = symbol,
            onAdd = { kind, value ->
                alerting = null
                onSetAlert(symbol, kind, value)
            },
            onDismiss = { alerting = null },
        )
    }

    var managing by rememberSaveable { mutableStateOf(false) }
    // Here and not in the bar, whose strip goes away while a keyboard is up.
    if (managing) {
        DeskShortcutsSheet(
            pins = state.pins,
            recent = state.recentCommands,
            schedules = state.schedules,
            failed = state.saveFailed,
            short = short,
            onPin = onPin,
            onUnpin = onUnpin,
            onMove = onMovePin,
            onAddSchedule = onAddSchedule,
            onChangeSchedule = onChangeSchedule,
            onSwitchSchedule = onSwitchSchedule,
            onRemoveSchedule = onRemoveSchedule,
        ) { managing = false }
    }

    fun act(action: DeskAction) {
        when (action) {
            is DeskAction.Chart -> onOpenChart(action.symbol)
            is DeskAction.SetAlert -> alerting = action.symbol
            is DeskAction.PaperTrade -> onPaperTrade(action.symbol)
            is DeskAction.Again ->
                if (action.runs) send(action.line) else command = TextFieldValue(action.line, TextRange(action.line.length))
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            CommandBar(
                value = command,
                pins = state.pins,
                recent = state.recentCommands,
                onManagePins = {
                    onPinsOpened()
                    managing = true
                },
                suggester = suggester,
                // With no header, its button moves down beside the field.
                onMarkAllRead = onMarkAllRead.takeIf { short },
                onValueChange = { command = it },
                onSend = {
                    val line = command.text
                    command = TextFieldValue()
                    send(line)
                },
            )
        },
        topBar = {
            if (!short) ScreenHeader(
                title = "Desk",
                subtitle = "What the app noticed. Type help to ask.",
                subtitleLines = 3,
                actions = {
                    IconCircleButton(
                        icon = R.drawable.ic_done_all,
                        contentDescription = "Mark all read",
                        onClick = onMarkAllRead,
                    )
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // A phone on its side has no room for it above the log; every other screen still says so.
            if (LocalConfiguration.current.screenHeightDp >= 480) AlertHealthLine()
            // Scrolls past a few, so that many at once cannot push the log off screen.
            Column(Modifier.heightIn(max = if (short) 56.dp else 144.dp).verticalScroll(rememberScrollState())) {
                for (job in state.running) RunningRow(job, onCancel)
            }
            // On its side with the keyboard up the chips would be all there is of the log. The chosen one still applies.
            val typing = short && WindowInsets.isImeVisible
            // Empty while typing rather than taken out of the list, which would leave it scrolled past them.
            val chips: @Composable () -> Unit = { if (!typing) Filters(state.filter, onFilter) }
            // On a short window they scroll away with the log, which needs the room.
            if (!short) chips()
            if (state.messages.isEmpty()) {
                Column(if (short) Modifier.verticalScroll(rememberScrollState()) else Modifier) {
                    if (short) chips()
                    val all = state.filter == DeskFilter.ALL
                    EmptyState(
                        icon = R.drawable.ic_desk,
                        title = if (all) "Nothing noticed yet" else state.filter.empty,
                        body = if (!all) null else "Price alerts, strategy flips, scans, Board set-ups, pre-open gaps, " +
                            "insider trades and delivery spikes land here. Type help to see what you can ask.",
                    )
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (short) item(key = "filters") { chips() }
                    items(state.messages, key = { it.id }) { message ->
                        Box(Modifier.padding(horizontal = ScreenGutter)) {
                            MessageRow(message, state.nowMillis, state.lost[message.id], state.ask, onOpenSymbol, onOpenChart, ::act, onAsk)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Filters(chosen: DeskFilter, onFilter: (DeskFilter) -> Unit) {
    ChipStrip {
        for (filter in DeskFilter.entries) {
            NfChip(
                label = filter.label,
                selected = filter == chosen,
                onClick = { onFilter(filter) },
                modifier = Modifier.semantics { selected = filter == chosen },
            )
        }
    }
}

/** A command still being answered. */
@Composable
private fun RunningRow(job: DeskJob, onCancel: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(job.line, style = MaterialTheme.typography.bodySmall, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(job.progress ?: "Working…", style = MaterialTheme.typography.labelSmall, color = Chalk500)
        }
        if (!job.changing) {
            TextButton(
                onClick = { onCancel(job.key) },
                modifier = Modifier.semantics { contentDescription = "Cancel ${job.line}" },
            ) { Text("Cancel") }
        }
    }
}

private fun isGrid(line: String?) = (line?.let(DeskCommands::parse) as? DeskLine.Run)?.command == DeskCommand.HEATMAP

/** One row of the log, as a card. */
@Composable
private fun MessageRow(
    message: DeskMessage,
    nowMillis: Long,
    lost: String?,
    ask: AskSetup?,
    onOpenSymbol: (String) -> Unit,
    onOpenChart: (String) -> Unit,
    onAction: (DeskAction) -> Unit,
    onAsk: (String) -> Unit,
) {
    val actions = remember(message) { DeskActions.of(message) }
    // The menu button's own height stands in for the padding above the first line.
    val top = if (actions.isEmpty()) 12.dp else 0.dp
    NfCard(contentPadding = PaddingValues(start = 16.dp, end = 14.dp, top = top, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Pill(message.tag, Chalk500)
                // A word as well as a colour, so that it is read out.
                if (message.unread) Pill("Unread", MaterialTheme.colorScheme.primary, dot = true)
                Text(
                    text = RelativeTime.format(message.atMillis, nowMillis),
                    style = NumStyle.copy(fontSize = 11.sp),
                    color = Chalk500,
                )
            }
            if (actions.isNotEmpty()) RowMenu(message, RelativeTime.ago(message.atMillis, nowMillis), actions, onAction)
        }
        val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary))
        fun linked(text: String) = buildAnnotatedString {
            append(text)
            for (span in DeskSpans.find(text, message.symbols)) {
                addLink(LinkAnnotation.Clickable(span.symbol, link) { onOpenSymbol(span.symbol) }, span.start, span.end)
            }
        }
        message.title?.let {
            Text(
                text = linked(it),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = if (actions.isEmpty()) 6.dp else 0.dp),
            )
        }
        val body = linked(message.body)
        val prose = MaterialTheme.typography.bodySmall
        val colour = MaterialTheme.colorScheme.onSurfaceVariant
        // A heatmap is words, grid, words, with blank lines between.
        val parts = if (isGrid(message.title)) message.body.split("\n\n") else emptyList()
        if (parts.size != 3) {
            Text(body, style = prose, color = colour, modifier = Modifier.padding(top = 4.dp))
        } else {
            val from = parts[0].length + 2
            val to = from + parts[1].length
            Text(body.subSequence(0, from - 2), style = prose, color = colour, modifier = Modifier.padding(top = 4.dp))
            // Only lines up with every character the same width, and unwrapped: large text scrolls
            // instead, with the row labels staying put.
            val grid = parts[1].lines()
            val labels = TestAnswers.labelWidth(grid)
            val cells = prose.copy(fontFamily = Mono, fontSize = 11.sp)
            Row(Modifier.padding(top = 8.dp).clearAndSetSemantics { contentDescription = parts[1] }) {
                Text(grid.joinToString("\n") { it.take(labels) }, style = cells, color = colour, softWrap = false)
                Text(
                    grid.joinToString("\n") { it.drop(labels) },
                    style = cells,
                    color = colour,
                    softWrap = false,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
            Text(body.subSequence(to + 2, body.length), style = prose, color = colour, modifier = Modifier.padding(top = 8.dp))
        }
        lost?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = Chalk500,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        val askable = remember(message) { askableLine(message) }
        if (ask != null && askable != null) {
            TextButton(onClick = { deskQuestion(askable)?.let(onAsk) }) { Text(ask.button) }
            Text(ask.note, style = MaterialTheme.typography.labelSmall, color = Chalk500)
            deskCorrection(askable)?.let { line ->
                val word = line.substringBefore(' ')
                TextButton(onClick = { onAction(DeskAction.Again(line, false)) }) { Text(monoCommands("Use `$word`")) }
            }
        }
        remember(message) { DeskActions.reminder(message) }?.let { line ->
            TextButton(
                onClick = { onAction(DeskAction.Again(line, true)) },
                modifier = Modifier.semantics { contentDescription = "Run $line" },
            ) { Text("Run") }
        }
        message.chart?.let { symbol ->
            TextButton(onClick = { onOpenChart(symbol) }) { Text("Open chart") }
        }
    }
}

/** The row's buttons, behind one tap so that the log stays a log. */
@Composable
private fun RowMenu(message: DeskMessage, age: String, actions: List<DeskAction>, onAction: (DeskAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconCircleButton(
            icon = R.drawable.ic_more,
            // Told apart when read out one after another: several rows can be about one stock.
            contentDescription = "Actions for ${DeskActions.stock(message) ?: message.title ?: message.body}, ${message.tag}, $age",
            onClick = { open = true },
            container = Color.Transparent,
            tint = Chalk500,
            size = 48.dp,
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (action in actions) {
                DropdownMenuItem(
                    text = {
                        Text(
                            when (action) {
                                is DeskAction.Chart -> "Chart"
                                is DeskAction.SetAlert -> "Set alert"
                                is DeskAction.PaperTrade -> "Paper trade"
                                is DeskAction.Again -> if (action.runs) "Run again" else "Put in the field"
                            },
                        )
                    },
                    onClick = {
                        // The menu takes taps while it fades out; only the first counts.
                        if (open) {
                            open = false
                            onAction(action)
                        }
                    },
                )
            }
        }
    }
}

/** A line typed to the app, with the pinned ones and those used before above it. */
@Composable
private fun CommandBar(
    value: TextFieldValue,
    pins: List<String>,
    recent: List<String>,
    onManagePins: () -> Unit,
    suggester: DeskSuggester,
    onValueChange: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    /** Set on a short window, which also drops the past commands while the keyboard is up. */
    onMarkAllRead: (() -> Unit)?,
) {
    val cramped = onMarkAllRead != null && WindowInsets.isImeVisible
    val hints = remember(value.text, suggester) { suggester.suggest(value.text) }
    // They are about the end of the line, so none while the cursor is back inside it.
    val words = if (value.selection.end == value.text.length) hints.words else emptyList()
    fun put(line: String) = onValueChange(TextFieldValue(line, TextRange(line.length)))
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            // The keyboard covers this bar without it. `enableEdgeToEdge` switches the
            // window to drawing behind the system bars, which also stops the manifest's
            // `adjustResize` from resizing anything — so the composer stays where it was
            // and the keyboard is simply drawn over it. Nothing in the manifest fixes
            // that; the inset has to be applied here.
            //
            // After the background, so the surface colour fills the strip the padding
            // opens up rather than leaving the scaffold showing through behind it.
            .imePadding()
            .padding(vertical = if (onMarkAllRead == null) 6.dp else 0.dp),
    ) {
        // Only while the field is empty: once there is something to send, a row of past
        // commands is competing with the thing being typed.
        if (value.text.isEmpty() && !cramped) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Outside the strip, so that it stays put while the chips scroll.
                IconCircleButton(
                    icon = R.drawable.ic_pin,
                    contentDescription = "Pinned and scheduled commands",
                    onClick = onManagePins,
                    modifier = Modifier.padding(start = ScreenGutter),
                    size = 48.dp,
                )
                ChipStrip(Modifier.weight(1f)) {
                    for (line in pins) {
                        NfChip(
                            label = line,
                            selected = false,
                            monospace = true,
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics { contentDescription = "Pinned: $line" },
                            onClick = { put(line) },
                        )
                    }
                    for (line in DeskPins.unpinned(recent, pins)) {
                        NfChip(
                            label = line,
                            selected = false,
                            monospace = true,
                            onClick = { put(line) },
                        )
                    }
                }
            }
        }
        // A short window with the keyboard up keeps only the one row of suggestions.
        hints.command?.takeIf { !cramped }?.let {
            Column(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 2.dp)) {
                Text(it.usage, style = MaterialTheme.typography.labelSmall, fontFamily = Mono, color = MaterialTheme.colorScheme.onSurface)
                Text(it.help, style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
        }
        if (words.isNotEmpty()) {
            // A new set starts from its first chip, wherever the last one was scrolled to.
            key(words) {
                ChipStrip {
                    for (word in words) {
                        NfChip(
                            label = word,
                            selected = false,
                            monospace = true,
                            modifier = Modifier.semantics { contentDescription = "Type $word" },
                            onClick = { put(acceptSuggestion(value.text, word)) },
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = ControlShape,
                placeholder = {
                    Text(
                        "help",
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = Mono,
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = Mono,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    // OrderBlock's inputs: filled and borderless until focused.
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedBorderColor = Color.Transparent,
                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                ),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
            )
            onMarkAllRead?.let {
                IconCircleButton(icon = R.drawable.ic_done_all, contentDescription = "Mark all read", onClick = it, size = 48.dp)
            }
            val canSend = value.text.isNotBlank()
            IconCircleButton(
                icon = R.drawable.ic_send,
                contentDescription = "Send",
                onClick = onSend,
                enabled = canSend,
                size = 48.dp,
                tint = if (canSend) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    Chalk500
                },
                container = if (canSend) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            )
        }
    }
}

/** How far down the reader can be and still be followed: a command adds two rows at once. */
private const val FOLLOW_THRESHOLD = 2

/** Below this a window is a phone on its side; portrait is well over it. */
private val SHORT_WINDOW = 480.dp
