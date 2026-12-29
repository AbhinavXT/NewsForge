@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.abhinavxt.newsforge.ui.desk

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.desk.DeskCommands
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskSchedule
import com.abhinavxt.newsforge.core.desk.DeskSchedules
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.Mono
import com.abhinavxt.newsforge.ui.util.BackgroundStart

private const val DEFAULT_MINUTE = 9 * 60 + 10

/** The add and change form, kept through rotation. */
internal class ScheduleForm(
    openState: MutableState<Boolean>,
    editingState: MutableState<String?>,
    lineState: MutableState<String>,
    minuteState: MutableState<Int>,
    pickingState: MutableState<Boolean>,
) {
    var open by openState

    /** The id of the schedule being changed; null for a new one. */
    var editing by editingState
    var line by lineState
    var minute by minuteState
    var picking by pickingState

    /** Set by [rememberScheduleForm]; called as a save is asked for. */
    var onSave: () -> Unit = {}

    fun show(schedule: DeskSchedule?) {
        editing = schedule?.id
        line = schedule?.line.orEmpty()
        minute = schedule?.minuteOfDay ?: DEFAULT_MINUTE
        open = true
    }

    fun close() {
        open = false
        picking = false
        editing = null
        line = ""
    }
}

/** Whether the one being changed is known to be gone: not while the list is yet to be read, as after process death. */
internal fun isGone(editing: String?, schedules: List<DeskSchedule>?): Boolean =
    editing != null && schedules != null && schedules.none { it.id == editing }

/** [text] with what stands between backticks in the commands' monospace, and the backticks left out. */
internal fun monoCommands(text: String): AnnotatedString = buildAnnotatedString {
    text.split('`').forEachIndexed { i, part ->
        if (i % 2 == 0) append(part) else withStyle(SpanStyle(fontFamily = Mono)) { append(part) }
    }
}

/** What to say once, under the list, of the runs that fall in quiet hours; null when none does. */
internal fun quietNote(schedules: List<DeskSchedule>, quiet: (minuteOfDay: Int) -> Boolean): String? {
    val on = schedules.filter { it.on }
    val held = on.filter { quiet(it.minuteOfDay) }
    if (held.isEmpty()) return null
    val times = held.map { it.minuteOfDay }.distinct().sorted().map(::clock)
    val which = when {
        held.size == on.size -> if (on.size == 1) "it goes" else "they all go"
        held.size == 1 -> "the run at ${times.single()} goes"
        times.size == 1 -> "the runs at ${times.single()} go"
        else -> "the runs at ${times.dropLast(1).joinToString()} and ${times.last()} go"
    }
    return "In your quiet hours: $which to the log without a notification."
}

@Composable
internal fun rememberScheduleForm(schedules: List<DeskSchedule>?): ScheduleForm {
    val open = rememberSaveable { mutableStateOf(false) }
    val editing = rememberSaveable { mutableStateOf<String?>(null) }
    val line = rememberSaveable { mutableStateOf("") }
    val minute = rememberSaveable { mutableIntStateOf(DEFAULT_MINUTE) }
    val picking = rememberSaveable { mutableStateOf(false) }
    val form = remember { ScheduleForm(open, editing, line, minute, picking) }
    // Set once Save is tapped, so that the form closes only when the schedule is there: a save that failed keeps it.
    var saving by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(schedules, saving) {
        val there = schedules.orEmpty().any {
            it.line == form.line.trim() && it.minuteOfDay == form.minute && (form.editing == null || it.id == form.editing)
        }
        if (saving && there) {
            saving = false
            form.close()
        }
        // Removed while it was being changed.
        if (isGone(form.editing, schedules)) form.close()
    }
    form.onSave = { saving = true }
    return form
}

/** What holds scheduled runs back on this phone, re-read on resume as it is mended in system settings. */
internal data class ScheduleNotes(
    val alertsOff: Boolean = false,
    val restricted: Boolean = false,
    val quiet: (minuteOfDay: Int) -> Boolean = { false },
    val allow: () -> Unit = {},
)

@Composable
internal fun rememberScheduleNotes(): ScheduleNotes {
    val context = LocalContext.current
    var notes by remember { mutableStateOf(ScheduleNotes()) }
    LifecycleResumeEffect(Unit) {
        val app = (context.applicationContext as NewsForgeApp).container
        val settings = app.alertPreferences.settings()
        notes = ScheduleNotes(
            alertsOff = !app.notifier.canPostScheduled(),
            restricted = !BackgroundStart.isExempt(context),
            quiet = { NotificationPolicy.isQuiet(DeskSchedules.nextRun(it, System.currentTimeMillis()), settings) },
            allow = { BackgroundStart.request(context) },
        )
        onPauseOrDispose { }
    }
    return notes
}

private fun clock(minute: Int) = "%02d:%02d".format(java.util.Locale.ENGLISH, minute / 60, minute % 60)

private fun isPrivate(line: String) = (DeskCommands.parse(line) as? DeskLine.Run)?.private == true

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Chalk500)

private const val PRIVATE_NOTE = "You get a reminder, not the figures: they are read when you run it."

@Composable
internal fun SectionTitle(text: String) = Text(
    text,
    style = MaterialTheme.typography.labelLarge,
    color = Chalk500,
    modifier = Modifier.padding(top = 6.dp).semantics { heading() },
)

/** "On trading days": the scheduled commands, the form to add or change one, and what may hold them back. */
internal fun LazyListScope.scheduleSection(
    schedules: List<DeskSchedule>?,
    form: ScheduleForm,
    notes: ScheduleNotes,
    onAdd: (line: String, minuteOfDay: Int) -> Unit,
    onChange: (id: String, line: String, minuteOfDay: Int) -> Unit,
    onSwitch: (id: String, on: Boolean) -> Unit,
    onRemove: (id: String) -> Unit,
) {
    item(key = "schedules") {
        Column {
            SectionTitle("On trading days")
            if (schedules?.isEmpty() == true) Note("Nothing scheduled. For example, preopen at 09:10.")
        }
    }
    items(schedules.orEmpty(), key = { "schedule:${it.id}" }) { schedule ->
        val at = clock(schedule.minuteOfDay)
        val said = "${schedule.line} at $at"
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("$at  ${schedule.line}", style = MaterialTheme.typography.bodyMedium, fontFamily = Mono)
                    DeskSchedules.problem(schedule.line)?.let {
                        Text(monoCommands("Does not run: $it"), style = MaterialTheme.typography.bodySmall, color = Chalk500)
                    }
                    if (isPrivate(schedule.line)) Note(PRIVATE_NOTE)
                }
                Switch(
                    checked = schedule.on,
                    onCheckedChange = { onSwitch(schedule.id, it) },
                    modifier = Modifier.semantics { contentDescription = said },
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ form.show(schedule) }, modifier = Modifier.semantics { contentDescription = "Change $said" }) { Text("Change") }
                TextButton({ onRemove(schedule.id) }, modifier = Modifier.semantics { contentDescription = "Remove $said" }) { Text("Remove") }
            }
        }
    }
    item(key = "schedule-form") {
        Column(Modifier.fillMaxWidth()) {
            if (!form.open) {
                val full = schedules.orEmpty().size >= DeskSchedules.MAX
                if (full) Note("${DeskSchedules.MAX} scheduled is the most. Remove one first.")
                TextButton({ form.show(null) }, enabled = schedules != null && !full) { Text("Add a time") }
            } else {
                Form(schedules.orEmpty(), form, notes, onAdd, onChange)
            }
        }
    }
    item(key = "schedule-notes") {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            quietNote(schedules.orEmpty(), notes.quiet)?.let { Note(it) }
            Note(
                "Times are Indian time, on days the market is open. Runs come at about the time set: " +
                    "Android may hold one back, and one over an hour late is skipped.",
            )
            if (notes.alertsOff) Note("Alerts are off, so answers only go to the Desk log.")
            if (notes.restricted) {
                Note("Android can hold these back for hours when the app is rarely opened.")
                TextButton(notes.allow, modifier = Modifier.semantics { contentDescription = "Allow background running" }) { Text("Allow") }
            }
        }
    }
}

@Composable
private fun Form(
    schedules: List<DeskSchedule>,
    form: ScheduleForm,
    notes: ScheduleNotes,
    onAdd: (line: String, minuteOfDay: Int) -> Unit,
    onChange: (id: String, line: String, minuteOfDay: Int) -> Unit,
) {
    val line = form.line.trim()
    val refusal = if (line.isEmpty()) null else DeskSchedules.refusal(schedules, line, form.minute, form.editing)
    val canSave = line.isNotEmpty() && refusal == null
    fun save() {
        if (!canSave) return
        form.onSave()
        val id = form.editing
        if (id == null) onAdd(line, form.minute) else onChange(id, line, form.minute)
    }
    val refused = remember { BringIntoViewRequester() }
    // Counted up by the keyboard's tick on a refused line, which would otherwise seem to do nothing.
    var asked by remember { mutableIntStateOf(0) }
    LaunchedEffect(refusal, asked) {
        if (refusal != null) {
            // Laid out first: there is nothing to bring into view before that.
            withFrameNanos {}
            refused.bringIntoView()
        }
    }
    OutlinedTextField(
        value = form.line,
        onValueChange = { form.line = it },
        isError = refusal != null,
        supportingText = refusal?.let {
            { Text(monoCommands(it), Modifier.bringIntoViewRequester(refused).semantics { liveRegion = LiveRegionMode.Polite }) }
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Command") },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = Mono),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (refusal != null) asked++ else save() }),
    )
    if (canSave && isPrivate(line)) Note(PRIVATE_NOTE)
    if (canSave && notes.quiet(form.minute)) Note("In your quiet hours: it goes to the log without a notification.")
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        NfChip(
            label = "At ${clock(form.minute)}",
            selected = false,
            onClick = { form.picking = true },
            modifier = Modifier.minimumInteractiveComponentSize()
                .semantics { contentDescription = "At ${clock(form.minute)}, change the time" },
        )
        TextButton(::save, enabled = canSave) { Text("Save") }
        TextButton({ form.close() }) { Text("Cancel") }
    }
}
