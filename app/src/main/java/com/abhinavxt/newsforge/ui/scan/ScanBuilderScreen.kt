package com.abhinavxt.newsforge.ui.scan

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.scan.ConditionEdit
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.GroupNames
import com.abhinavxt.newsforge.core.scan.LineFunction
import com.abhinavxt.newsforge.core.scan.MemberEdit
import com.abhinavxt.newsforge.core.scan.Scan
import com.abhinavxt.newsforge.core.scan.ScanDraft
import com.abhinavxt.newsforge.core.scan.ScanEdit
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.scan.ScanSide
import com.abhinavxt.newsforge.core.scan.ScanUnit
import com.abhinavxt.newsforge.core.scan.ScanValues
import com.abhinavxt.newsforge.core.scan.SideEdit
import com.abhinavxt.newsforge.core.scan.ValueChoice
import com.abhinavxt.newsforge.core.scan.ValueStep
import com.abhinavxt.newsforge.core.scan.ValueVariant
import com.abhinavxt.newsforge.core.scan.groupTitle
import com.abhinavxt.newsforge.data.ScanPreferences
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.components.UndoHost
import com.abhinavxt.newsforge.ui.components.rememberUndo
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp

internal val ScanEditSaver = Saver<ScanEdit?, ArrayList<String>>(
    save = { edit -> edit?.let { ArrayList(it.save()) } },
    restore = { ScanEdit.restore(it) },
)

private val ConditionSaver = Saver<ConditionEdit?, ArrayList<String>>(
    save = { c -> c?.let { ArrayList(it.save()) } },
    restore = { ConditionEdit.restore(it) },
)

private val MemberSaver = Saver<MemberEdit?, ArrayList<String>>(
    save = { m -> m?.let { ArrayList(it.save()) } },
    restore = { MemberEdit.restore(it) },
)

private const val LEFT = "left"
private const val RIGHT = "right"
private const val SORT = "sort"

/**
 * A scan built or changed by tapping: the scan itself, one condition, and the list of values, each a
 * full screen, as are the names of a sector or industry. All the rules are in [ScanDraft], [ConditionEdit],
 * [MemberEdit] and [ScanValues].
 */
@Composable
internal fun ScanBuilderScreen(
    edit: ScanEdit,
    onEdit: (ScanEdit) -> Unit,
    count: PreviewCount,
    onPreview: (ScanRule?) -> Unit,
    loadGroups: suspend () -> GroupNames,
    /** Whether the saved scan has announced anything, so that starting its record again is worth saying. */
    hadAlerts: Boolean,
    /** When the scan would be heard of once saved. */
    joins: (ScanRule) -> String,
    onSave: (ScanRule) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var condition by rememberSaveable(stateSaver = ConditionSaver) { mutableStateOf<ConditionEdit?>(null) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    var member by rememberSaveable(stateSaver = MemberSaver) { mutableStateOf<MemberEdit?>(null) }
    // Read again each time the names are opened: pages arrive meanwhile.
    val groups by produceState<GroupNames?>(null, member != null) { value = loadGroups() }
    // A formula that can only be typed opens where it can be.
    var tab by rememberSaveable { mutableStateOf(if (edit.draft.rows == null) 1 else 0) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var restart by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val undo = rememberUndo()
    val latest by rememberUpdatedState(edit)

    fun example(label: String, formula: String) {
        val before = edit
        val after = before.withExample(label, formula)
        onEdit(after)
        if (before.draft.text.isNotBlank() && before.draft.text != formula) {
            undo.offer("Formula replaced") { onEdit(latest.undoExample(before, after)) }
        }
    }

    val rule = edit.rule
    // The name does not change what matches, so typing it does not count again.
    val counted = rule?.copy(name = "preview")
    LaunchedEffect(counted) { onPreview(counted) }

    fun leave() {
        if (edit.changed) discard = true else onClose()
    }

    fun save() {
        val saved = rule ?: return
        if (hadAlerts && edit.restartsRecord) restart = true else onSave(saved)
    }

    BackHandler {
        when {
            picking != null -> picking = null
            condition != null -> condition = null
            member != null -> member = null
            else -> leave()
        }
    }

    val target = picking
    val open = condition
    val names = member
    when {
        target != null -> ValuePicker(
            onBack = { picking = null },
            onPick = { choice, named ->
                val operand = choice.operand
                when (target) {
                    SORT -> (edit.draft.setSort(operand, edit.draft.ascending) as? ScanDraft.Edit.Done)?.let { onEdit(edit.copy(draft = it.draft)) }
                    LEFT -> condition = open?.copy(left = open.left.with(operand, named))
                    else -> condition = open?.copy(right = open.right.with(operand, named))
                }
                picking = null
            },
            // A sector or industry is a whole condition, so only where one is being started.
            onGroup = if (target != LEFT || open == null) null else { industry ->
                member = MemberEdit(industry, open.row, open.group, open.newGroup)
                condition = null
                picking = null
            },
            modifier = modifier,
        )
        names != null -> MemberEditor(
            edit = names,
            held = groups,
            onChange = { member = it },
            onBack = { member = null },
            apply = {
                when (val result = names.apply(edit.draft)) {
                    is ScanDraft.Edit.Done -> {
                        onEdit(edit.copy(draft = result.draft))
                        member = null
                        null
                    }
                    is ScanDraft.Edit.Refused -> result.reason
                }
            },
            modifier = modifier,
        )
        open != null -> ConditionEditor(
            edit = open,
            onChange = { condition = it },
            onPick = { picking = it },
            onBack = { condition = null },
            apply = { c ->
                when (val result = open.apply(edit.draft, c)) {
                    is ScanDraft.Edit.Done -> {
                        onEdit(edit.copy(draft = result.draft))
                        condition = null
                        null
                    }
                    is ScanDraft.Edit.Refused -> result.reason
                }
            },
            modifier = modifier,
        )
        else -> Page(
            title = if (edit.id == null) "New scan" else "Edit scan",
            onBack = ::leave,
            action = "Save",
            actionEnabled = rule != null,
            onAction = ::save,
            modifier = modifier,
            snackbar = { UndoHost(undo) },
        ) {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 32.dp)) {
                Overview(edit, onEdit, count, tab, { tab = it }, { condition = it }, groups ?: GroupNames(), { member = it }, { picking = SORT }, ::example)
                edit.rule?.let { Hint(joins(it)) }
            }
        }
    }

    if (discard) {
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text("Discard changes?") },
            text = { Text("What you changed in this scan will be lost.") },
            confirmButton = { TextButton(onClick = { discard = false; onClose() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { discard = false }) { Text("Keep editing") } },
        )
    }
    if (restart) {
        AlertDialog(
            onDismissRequest = { restart = false },
            title = { Text("Save new conditions?") },
            text = { Text("The conditions changed, so this scan's alert record starts again.") },
            confirmButton = { TextButton(onClick = { restart = false; rule?.let(onSave) }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { restart = false }) { Text("Cancel") } },
        )
    }
}

/** A header with one action, over content that stays clear of the keyboard. */
@Composable
private fun Page(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    action: String? = null,
    actionEnabled: Boolean = true,
    onAction: () -> Unit = {},
    snackbar: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = snackbar,
        topBar = {
            ScreenHeader(title = title, onBack = onBack) {
                if (action != null) TonalButton(action, onAction, enabled = actionEnabled, contentColor = MaterialTheme.colorScheme.primary)
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).imePadding().fillMaxSize(), content = content)
    }
}

private val Gutter = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter)

@Composable
private fun Hint(text: String, modifier: Modifier = Gutter, color: Color = Chalk500) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = modifier.padding(vertical = 4.dp))
}

@Composable
private fun Problem(text: String, modifier: Modifier = Gutter) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = QuoteDown,
        modifier = modifier.padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite; error(text) },
    )
}

/** Text that does something, 48 dp tall. */
@Composable
private fun Action(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp)) { Text(text, color = color) }
}

@Composable
private fun Chip(label: String, selected: Boolean, accent: Color? = null, onClick: () -> Unit) {
    NfChip(label, selected, onClick, Modifier.minimumInteractiveComponentSize().semantics { this.selected = selected }, accent = accent)
}

@Composable
private fun Chips(content: @Composable () -> Unit) {
    FlowRow(Gutter, horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun AllOrAny(any: Boolean, onAny: (Boolean) -> Unit, modifier: Modifier = Gutter) {
    SegmentedControl(listOf("Match all", "Match any"), if (any) 1 else 0, { onAny(it == 1) }, modifier, height = 48.dp)
}

@Composable
private fun Overview(
    edit: ScanEdit,
    onEdit: (ScanEdit) -> Unit,
    count: PreviewCount,
    tab: Int,
    onTab: (Int) -> Unit,
    onCondition: (ConditionEdit) -> Unit,
    groups: GroupNames,
    onMember: (MemberEdit) -> Unit,
    onPickSort: () -> Unit,
    onExample: (String, String) -> Unit,
) {
    val draft = edit.draft

    fun change(result: ScanDraft.Edit) {
        if (result is ScanDraft.Edit.Done) onEdit(edit.copy(draft = result.draft))
    }

    OutlinedTextField(
        value = edit.name,
        onValueChange = { onEdit(edit.copy(name = it.take(ScanPreferences.MAX_NAME))) },
        label = { Text("Name") },
        singleLine = true,
        modifier = Gutter,
    )
    val line = when {
        edit.problem != null -> "Fix the formula to see the count."
        edit.rule == null -> "Add a condition to see how many stocks match."
        else -> count.line.ifEmpty { PreviewCount.Counting.line }
    }
    Text(
        line,
        style = MaterialTheme.typography.titleSmall,
        modifier = Gutter.padding(vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
    SegmentedControl(listOf("Tap", "Text"), tab, onTab, Gutter, height = 48.dp)
    edit.problem?.let { Problem(it) }

    val rows = draft.rows
    if (tab == 1) {
        TextTab(edit, onEdit, onExample)
    } else if (rows == null) {
        Hint(if (edit.problem == null) draft.error.orEmpty() + ". Change it as text." else "The formula has a mistake. Correct it as text.")
        TonalButton("Edit as text", { onTab(1) }, Gutter)
    } else {
        SectionTitle(if (rows.isEmpty()) "Conditions" else groupTitle(draft.any))
        if (rows.isNotEmpty()) AllOrAny(draft.any, { change(draft.setAny(it)) })
        for (row in rows) {
            when (row) {
                is ScanDraft.Test -> ConditionCard(draft, row, Modifier.padding(horizontal = ScreenGutter), { onCondition(ConditionEdit.of(row)) }) { change(draft.remove(row.id)) }
                is ScanDraft.Member -> MemberCard(draft, row, groups, Modifier.padding(horizontal = ScreenGutter), { onMember(MemberEdit.of(row)) }) { change(draft.remove(row.id)) }
                is ScanDraft.Locked -> LockedCard(draft, row, Modifier.padding(horizontal = ScreenGutter), { onTab(1) }) { change(draft.remove(row.id)) }
                is ScanDraft.Group -> NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), contentPadding = PaddingValues(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(groupTitle(row.any), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 6.dp))
                        IconCircleButton(R.drawable.ic_close, "Remove the whole group", { change(draft.remove(row.id)) }, size = 48.dp)
                    }
                    AllOrAny(row.any, { change(draft.setAny(it, row.id)) }, Modifier.fillMaxWidth().padding(top = 6.dp))
                    for (inner in row.rows) {
                        if (inner is ScanDraft.Test) {
                            ConditionCard(draft, inner, Modifier, { onCondition(ConditionEdit.of(inner)) }) { change(draft.remove(inner.id)) }
                        } else if (inner is ScanDraft.Member) {
                            MemberCard(draft, inner, groups, Modifier, { onMember(MemberEdit.of(inner)) }) { change(draft.remove(inner.id)) }
                        } else if (inner is ScanDraft.Locked) {
                            LockedCard(draft, inner, Modifier, { onTab(1) }) { change(draft.remove(inner.id)) }
                        }
                    }
                    Action("+ Condition in this group") { onCondition(ConditionEdit(group = row.id)) }
                }
            }
        }
        FlowRow(Gutter.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TonalButton("+ Condition", { onCondition(ConditionEdit()) })
            TonalButton("+ Group", { onCondition(ConditionEdit(newGroup = true)) })
        }
        if (rows.isEmpty() && edit.steps.isEmpty()) {
            Hint("Or start from an example:")
            Examples(edit, onExample)
        }
        if (rows.isNotEmpty()) {
            SectionTitle("Sort by")
            val sort = draft.sort
            if (sort == null) {
                Action("Choose a value to sort by", Modifier.padding(horizontal = 6.dp), onClick = onPickSort)
            } else {
                NfCard(Modifier.padding(horizontal = ScreenGutter), onClick = onPickSort) {
                    Text(ScanValues.name(sort), style = MaterialTheme.typography.bodyLarge)
                }
                Chips {
                    Chip("High first", !draft.ascending) { change(draft.setSort(sort, false)) }
                    Chip("Low first", draft.ascending) { change(draft.setSort(sort, true)) }
                    Action("Remove sorting", color = QuoteDown) { change(draft.setSort(null)) }
                }
            }
            draft.top?.let { top ->
                Hint("Only the first $top are listed.")
                Action("List every match", Modifier.padding(horizontal = 6.dp)) { change(draft.setTop(null)) }
            }
        }
    }

    Patterns(edit, onEdit)

    // A pattern has its own direction; this is for the rest.
    if (draft.text.isNotBlank() && edit.steps.all { it.side == ScanSide.NEUTRAL }) {
        SectionTitle("Counts as right when the price then")
        Chips {
            Chip("Rises", edit.bias == ScanSide.BULL, QuoteUp) { onEdit(edit.copy(bias = ScanSide.BULL)) }
            Chip("Falls", edit.bias == ScanSide.BEAR, QuoteDown) { onEdit(edit.copy(bias = ScanSide.BEAR)) }
        }
    }
}

/** A row that is one thing to TalkBack: the sentence, with Edit and Remove on it. */
@Composable
private fun RowCard(sentence: String, modifier: Modifier, onEdit: () -> Unit, onRemove: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    NfCard(modifier.padding(vertical = 4.dp), contentPadding = PaddingValues(0.dp)) {
        Row(
            Modifier
                .clickable(onClick = onEdit)
                .clearAndSetSemantics {
                    contentDescription = sentence
                    role = Role.Button
                    onClick("Edit") { onEdit(); true }
                    customActions = listOf(
                        CustomAccessibilityAction("Edit") { onEdit(); true },
                        CustomAccessibilityAction("Remove") { onRemove(); true },
                    )
                }
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp), content = content)
            IconCircleButton(R.drawable.ic_close, "Remove", onRemove, size = 48.dp)
        }
    }
}

@Composable
private fun ConditionCard(draft: ScanDraft, row: ScanDraft.Test, modifier: Modifier, onEdit: () -> Unit, onRemove: () -> Unit) {
    val sentence = draft.sentence(row, ScanValues::name)
    RowCard(sentence, modifier, onEdit, onRemove) { Text(sentence, style = MaterialTheme.typography.bodyLarge) }
}

@Composable
private fun MemberCard(draft: ScanDraft, row: ScanDraft.Member, groups: GroupNames, modifier: Modifier, onEdit: () -> Unit, onRemove: () -> Unit) {
    val sentence = draft.sentence(row, groups::cased, ScanValues::name)
    RowCard(sentence, modifier, onEdit, onRemove) { Text(sentence, style = MaterialTheme.typography.bodyLarge) }
}

/** The names on the company pages held, any number of them ticked. [held] is null while they are read. */
@Composable
private fun MemberEditor(
    edit: MemberEdit,
    held: GroupNames?,
    onChange: (MemberEdit) -> Unit,
    onBack: () -> Unit,
    apply: () -> String?,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var refused by rememberSaveable(edit) { mutableStateOf<String?>(null) }
    val kind = if (edit.industry) "industry" else "sector"
    val counts = held?.of(edit.industry).orEmpty().mapKeys { Formula.groupName(it.key) }
    // A typed name that no page has stays in the list, to be seen and unticked.
    val names = (edit.names.filter { it !in counts } + counts.keys).filter { Formula.groupName(query) in it }
    Page(
        title = kind.replaceFirstChar(Char::uppercase),
        onBack = onBack,
        action = if (edit.row == null) "Add" else "Done",
        actionEnabled = edit.names.isNotEmpty(),
        onAction = { refused = apply() },
        modifier = modifier,
    ) {
        SegmentedControl(listOf("Is", "Is not"), if (edit.not) 1 else 0, { onChange(edit.copy(not = it == 1)) }, Gutter, height = 48.dp)
        Hint("Tick one or more; a stock in any of them counts.")
        refused?.let { Problem(it) }
        if (held == null) {
            Hint("Reading the company pages…")
        } else if (counts.isEmpty()) {
            Hint(
                "No company page on this phone gives its $kind yet. Open a company's page, or pick a screen such as " +
                    "“Debt-free and growing” on the Scans page and leave it open while pages load (followed and Nifty lists only).",
            )
        }
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search") }, singleLine = true, modifier = Gutter)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            items(names, key = { it }) { name ->
                val ticked = name in edit.names
                val n = counts[name]
                Row(
                    Gutter.heightIn(min = 48.dp).toggleable(ticked, role = Role.Checkbox) { onChange(edit.toggle(name)) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = ticked, onCheckedChange = null)
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(held?.cased(edit.industry, name) ?: name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            when (n) {
                                null -> "No company on this phone"
                                1 -> "1 stock"
                                else -> "$n stocks"
                            },
                            style = MaterialTheme.typography.bodySmall, color = Chalk500,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LockedCard(draft: ScanDraft, row: ScanDraft.Locked, modifier: Modifier, onText: () -> Unit, onRemove: () -> Unit) {
    RowCard(draft.sentence(row, ScanValues::name), modifier, onText, onRemove) {
        Text(row.text, style = NumStyle)
        Text("Edit as text", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Examples(edit: ScanEdit, onExample: (String, String) -> Unit) {
    Chips {
        for ((label, text) in Formula.EXAMPLES) {
            Chip(label, edit.draft.text == text) { onExample(label, text) }
        }
    }
}

@Composable
private fun Patterns(edit: ScanEdit, onEdit: (ScanEdit) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    SectionTitle("Chart patterns")
    Hint("A stock must also show every pattern chosen here.")
    fun toggle(scan: Scan) = onEdit(edit.copy(steps = if (scan in edit.steps) edit.steps - scan else edit.steps + scan))
    for (scan in if (open) Scan.entries.toList() else edit.steps) {
        val position = edit.steps.indexOf(scan)
        Row(
            Gutter.heightIn(min = 48.dp).toggleable(position >= 0, role = Role.Checkbox) { toggle(scan) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = position >= 0, onCheckedChange = null)
            Column(Modifier.padding(start = 10.dp)) {
                Text((if (position >= 0) "${position + 1}. " else "") + scan.label, style = MaterialTheme.typography.bodyMedium)
                Text(scan.blurb, style = MaterialTheme.typography.bodySmall, color = Chalk500)
            }
        }
    }
    Action(if (open) "Done with patterns" else "+ Pattern", Modifier.padding(horizontal = 6.dp)) { open = !open }
}

@Composable
private fun TextTab(edit: ScanEdit, onEdit: (ScanEdit) -> Unit, onExample: (String, String) -> Unit) {
    var help by rememberSaveable { mutableStateOf(false) }
    val query = edit.draft.query
    OutlinedTextField(
        value = edit.draft.text,
        onValueChange = { onEdit(edit.copy(draft = edit.draft.withText(it))) },
        label = { Text("Formula") },
        placeholder = { Text("rsi(14) < 30 and close > sma(200)") },
        isError = edit.problem != null,
        textStyle = NumStyle,
        minLines = 3,
        modifier = Gutter.padding(top = 8.dp),
    )
    Hint("${edit.draft.text.length} of ${ScanEdit.MAX_FORMULA} characters. Join conditions with “and”, “or”, “not”.")
    if (query != null && edit.problem == null) {
        Hint(
            "Reads as: ${Formula.format(query)}" + when {
                query.todayOnly -> ". Company figures, results dates, delivery, beta and cagr are today's, so there is no track record for it."
                query.facts.isEmpty() -> ""
                query.facts.all { it in ScanResults.STRENGTH_FACTS } -> ". There is no track record for comparisons with the Nifty."
                else -> ". Company facts are today's, so there is no track record for it."
            },
        )
    }
    Hint("Start from")
    Examples(edit, onExample)
    Action(if (help) "Hide the values" else "Every value you can use", Modifier.padding(horizontal = 6.dp)) { help = !help }
    if (!help) return
    for (series in Formula.Series.entries) {
        Word(series.word + if (series.defaultPeriod != null) "(n)" else "", series.help + series.defaultPeriod?.let { "; n defaults to $it" }.orEmpty())
    }
    for (fact in Formula.Fact.entries - Formula.Fact.AGREE) Word(fact.word, fact.help)
    for ((group, entries) in Formula.COMPANY_HELP) {
        SectionTitle(group)
        for (entry in entries) Word("${entry.word}   e.g. ${entry.example}", entry.help)
    }
    Hint(
        "Compare with > < >= <= or “crosses above” / “crosses below”. Scale with a number: close > 1.02 * ema(21). " +
            "Do maths with + - * / and brackets, like (dayhigh - daylow) / close * 100 > 3, and average a value over sessions with avg(close, 20). " +
            "Use bigger bars with weekly(…) or monthly(…). End with “sort by rs top 10” to rank the list. " +
            "Ranges work: 40 < rsi(14) < 60. Look back with within(5, condition), streak(condition), bars_since(condition) and ago(close, 20).",
    )
}

@Composable
private fun Word(word: String, help: String) {
    Column(Gutter.padding(vertical = 3.dp)) {
        Text(word, style = NumStyle)
        Text(help, style = MaterialTheme.typography.bodySmall, color = Chalk500)
    }
}

private fun opLabel(op: Formula.Op) = when (op) {
    Formula.Op.GT -> "Above"
    Formula.Op.LT -> "Below"
    Formula.Op.GE -> "At least"
    Formula.Op.LE -> "At most"
    Formula.Op.CROSS_ABOVE -> "Crosses above"
    Formula.Op.CROSS_BELOW -> "Crosses below"
}

/** [apply] puts the condition in the scan, or gives back why it cannot. */
@Composable
private fun ConditionEditor(
    edit: ConditionEdit,
    onChange: (ConditionEdit) -> Unit,
    onPick: (String) -> Unit,
    onBack: () -> Unit,
    apply: (Formula.Condition) -> String?,
    modifier: Modifier = Modifier,
) {
    val checked = edit.check()
    var refused by rememberSaveable(edit) { mutableStateOf<String?>(null) }
    // Nothing is wrong with a side that has not been filled in yet.
    fun shown(problem: String?, empty: Boolean) = problem.takeUnless { empty }
    val unit = edit.left.choice?.variant?.unit
    Page(
        title = edit.title,
        onBack = onBack,
        action = if (edit.row == null) "Add" else "Done",
        actionEnabled = checked.condition != null,
        onAction = { refused = checked.condition?.let(apply) },
        modifier = modifier,
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            SideFields("Value", edit.left, onPick = { onPick(LEFT) }) { onChange(edit.copy(left = it)) }
            shown(checked.left, edit.left.value.isEmpty())?.let { Problem(it) }

            SectionTitle("Comparison")
            val cross = edit.canCross
            Chips {
                for (op in Formula.Op.entries) {
                    val crosses = op == Formula.Op.CROSS_ABOVE || op == Formula.Op.CROSS_BELOW
                    if (!crosses || cross || edit.op == op) Chip(opLabel(op), edit.op == op) { onChange(edit.copy(op = op)) }
                }
            }

            SectionTitle("Compared with")
            SegmentedControl(listOf("A number", "A value"), if (edit.useNumber) 0 else 1, { onChange(edit.copy(useNumber = it == 0)) }, Gutter, height = 48.dp)
            if (edit.useNumber) {
                Row(Gutter.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    NumberField(edit.number, "Number", Modifier.weight(1f), unit) { onChange(edit.copy(number = it)) }
                    // The decimal keyboard has no minus sign on many phones.
                    TonalButton("±", { onChange(edit.copy(number = if (edit.number.startsWith("-")) edit.number.drop(1) else "-" + edit.number)) }, Modifier.semantics { contentDescription = "Change between plus and minus" })
                }
                shown(checked.right, edit.number.isEmpty())?.let { Problem(it) }
            } else {
                SideFields(null, edit.right, onPick = { onPick(RIGHT) }) { onChange(edit.copy(right = it)) }
                shown(checked.right, edit.right.value.isEmpty())?.let { Problem(it) }
            }
            refused?.let { Problem(it) }
        }
    }
}

@Composable
private fun NumberField(value: String, label: String, modifier: Modifier, unit: ScanUnit? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        suffix = unit?.suffix?.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier,
    )
}

private fun stepLabel(step: ValueStep, series: Boolean) =
    if (series) mapOf(ValueStep.DAY to "Daily", ValueStep.WEEK to "Weekly", ValueStep.MONTH to "Monthly").getValue(step)
    else when (step) {
        ValueStep.QUARTER -> "Quarterly"
        // A holding's plain figure is today's, not a year's.
        ValueStep.DAY -> "Latest"
        else -> "Yearly"
    }

private fun figureLabel(variant: ValueVariant) = when (variant.function) {
    LineFunction.VALUE -> "Latest"
    LineFunction.AGO -> "Earlier"
    LineFunction.AVERAGE -> "Average"
    LineFunction.MEDIAN -> "Median"
    LineFunction.GROWTH -> "Growth"
    LineFunction.CHANGE -> "Change"
}

private fun countLabel(variant: ValueVariant): String {
    val steps = variant.countStep.word.replaceFirstChar(Char::uppercase) + "s"
    return if (variant.function == LineFunction.AGO) "$steps ago" else "Over how many ${steps.lowercase()}"
}

/** The pick on one side and "which figure" of it. */
@Composable
private fun SideFields(title: String?, side: SideEdit, onPick: () -> Unit, onChange: (SideEdit) -> Unit) {
    title?.let { SectionTitle(it) }
    val choice = side.choice
    if (choice == null && side.value.isNotEmpty()) {
        NfCard(Gutter.padding(top = 4.dp)) {
            Text(ScanDraft.operand(side.value)?.let(ScanValues::name) ?: side.value, style = NumStyle)
            Text("This can only be changed as text.", style = MaterialTheme.typography.bodySmall, color = Chalk500)
        }
        return
    }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = onPick) {
        Text(choice?.let { ScanValues.label(it.value.label, it.variant.step) } ?: "Pick a value", style = MaterialTheme.typography.titleMedium, color = if (choice == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        choice?.let { Text(it.value.help, style = MaterialTheme.typography.bodySmall, color = Chalk500) }
    }
    if (choice == null) return
    val value = choice.value
    val variants = value.variants
    fun take(variant: ValueVariant) = onChange(side.pick(variant))

    val steps = variants.map { it.step }.distinct()
    // A plain figure sits under "Yearly" or "Daily"; with only quarters besides it, there is nothing to choose.
    if (steps.size > 1) {
        Chips {
            for (step in steps) {
                Chip(stepLabel(step, value.series != null), choice.variant.step == step) {
                    take(variants.firstOrNull { it.step == step && it.function == choice.variant.function } ?: variants.first { it.step == step })
                }
            }
        }
    }
    val figures = variants.filter { it.step == choice.variant.step }
    if (figures.size > 1) {
        Chips {
            for (variant in figures) Chip(figureLabel(variant), variant.function == choice.variant.function) { take(variant) }
        }
    }
    val counts = choice.variant.counts
    if (counts.isNotEmpty()) {
        Count(countLabel(choice.variant), counts, side.count) { onChange(side.copy(count = it)) }
    }
    if (value.periods.isNotEmpty()) {
        val label = if (value.series == Formula.Series.CAGR) "Years" else "Length in ${if (choice.variant.step == ValueStep.DAY) "days" else choice.variant.step.word + "s"}"
        Count(label, value.periods, side.period) { onChange(side.copy(period = it)) }
    }
    if (side.showsTimes) {
        NumberField(side.times, "Times (1 leaves it as it is)", Gutter.padding(top = 6.dp)) { onChange(side.copy(times = it)) }
    }
}

/** A few allowed numbers as chips, a long run of them as a field. */
@Composable
private fun Count(label: String, allowed: List<Int>, typed: String, onChange: (String) -> Unit) {
    // What is typed but is no number has no chip, so it stays in a field.
    if (allowed.size <= 6 && (typed.isBlank() || typed.toIntOrNull() != null)) {
        Hint(label)
        Chips {
            // A saved number outside what is offered is shown, never changed.
            for (n in (allowed + listOfNotNull(typed.toIntOrNull())).distinct().sorted()) {
                Chip("$n", typed == "$n") { onChange("$n") }
            }
        }
    } else {
        NumberField(typed, label, Gutter.padding(top = 6.dp), onChange = onChange)
    }
}

@Composable
private fun ValuePicker(onBack: () -> Unit, onPick: (ValueChoice, Boolean) -> Unit, onGroup: ((Boolean) -> Unit)?, modifier: Modifier = Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    val found = ScanValues.search(query)
    Page(title = "Pick a value", onBack = onBack, modifier = modifier) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search") },
            placeholder = { Text("average roce 7") },
            singleLine = true,
            modifier = Gutter,
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            val kinds = if (onGroup == null) emptyList() else listOf("Sector" to false, "Industry" to true)
                .filter { it.first.startsWith(query.trim(), ignoreCase = true) }
            if (found.isEmpty() && kinds.isEmpty()) item { Hint("No value by that name. Try another word.") }
            items(kinds, key = { it.first }) { (label, industry) ->
                PickRow(label, if (industry) "The narrower group, as the company page names it" else "As the company page names it, like Banks") { onGroup?.invoke(industry) }
            }
            if (query.isBlank()) {
                for ((group, choices) in found.groupBy { it.value.group }) {
                    item(key = group.name) { SectionTitle(group.title) }
                    items(choices, key = { it.value.word }) { ChoiceRow(it, it.value.label) { c -> onPick(c, false) } }
                }
            } else {
                items(found, key = { it.value.word }) { ChoiceRow(it, it.name) { c -> onPick(c, true) } }
            }
        }
    }
}

@Composable
private fun ChoiceRow(choice: ValueChoice, label: String, onPick: (ValueChoice) -> Unit) = PickRow(label, choice.value.help) { onPick(choice) }

@Composable
private fun PickRow(label: String, help: String, onPick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onPick).padding(horizontal = ScreenGutter + 2.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Text(help, style = MaterialTheme.typography.bodySmall, color = Chalk500)
    }
}
