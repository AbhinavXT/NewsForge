package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.desk.deskNumber

/**
 * A scan open in the builder. [id] is null until it has been saved once.
 *
 * [start] is what was opened, so that leaving can tell whether anything changed.
 */
data class ScanEdit(
    val id: String?,
    val name: String,
    val draft: ScanDraft,
    val steps: List<Scan>,
    val bias: ScanSide,
    private val start: Start,
) {
    data class Start(val name: String, val formula: String, val steps: List<Scan>, val bias: ScanSide)

    val changed: Boolean
        get() = name != start.name || steps != start.steps || bias != start.bias || standard(draft.text) != standard(start.formula)

    fun withExample(label: String, formula: String): ScanEdit = copy(name = name.ifBlank { label }, draft = draft.withText(formula))

    /** Takes back the example that turned [before] into [after]; nothing once the formula has changed since. */
    fun undoExample(before: ScanEdit, after: ScanEdit): ScanEdit = if (draft.text != after.draft.text) this
    else copy(name = if (name == after.name) before.name else name, draft = before.draft)

    /** Why the formula cannot be saved, or null. It is never cut to fit. */
    val problem: String?
        get() {
            val text = draft.text
            if (text.isBlank()) return null
            if (text.length > MAX_FORMULA) return "The formula is ${text.length} characters long; the limit is $MAX_FORMULA. Remove a condition or shorten it."
            return when (val parsed = Formula.parse(text)) {
                is Formula.Parsed.Error -> parsed.message
                // The agreement of the short timeframes is only worked out for alerts.
                is Formula.Parsed.Ok -> "“agree” works in a stock's indicator alerts, not in scans".takeIf { Formula.Fact.AGREE in parsed.query.facts }
            }
        }

    /** What Save would store, or null while there is nothing to save or the formula is wrong. */
    val rule: ScanRule?
        get() {
            if (problem != null || draft.text.isBlank() && steps.isEmpty()) return null
            val fallback = if (draft.text.isBlank()) steps.joinToString(" + ") { it.label } else "My scan"
            return rule(name.trim().ifEmpty { fallback }, draft.text, steps, bias)
        }

    /** Whether saving changes what a saved scan matches, which starts its alert record again. */
    val restartsRecord: Boolean
        get() {
            val now = rule ?: return false
            return id != null && !rule(start.name, start.formula, start.steps, start.bias).sameConditions(now)
        }

    private fun rule(name: String, text: String, steps: List<Scan>, bias: ScanSide): ScanRule {
        val query = if (text.isBlank()) null else (Formula.parse(text) as? Formula.Parsed.Ok)?.query
        return ScanRule(
            id ?: "${ScanRule.CUSTOM_PREFIX}new", name, steps, custom = true, formula = query,
            bias = if (query == null) ScanSide.NEUTRAL else bias, unreadable = text.takeIf { it.isNotBlank() && query == null },
        )
    }

    private fun standard(text: String): String = (Formula.parse(text) as? Formula.Parsed.Ok)?.let { Formula.format(it.query) } ?: text

    /** For saved state; [restore] reads it. */
    fun save(): List<String> = listOf(
        id.orEmpty(), name, draft.encode(), steps.joinToString(",") { it.name }, bias.name,
        start.name, start.formula, start.steps.joinToString(",") { it.name }, start.bias.name,
    )

    companion object {
        /**
         * Only stops pasted junk: nothing stored or notified depends on it. It is far above what the
         * old 400 typed characters can grow to when spaced out, and tapping stops at it too.
         */
        const val MAX_FORMULA = 4000

        private fun opened(id: String?, name: String, formula: String, steps: List<Scan>, bias: ScanSide) =
            ScanEdit(id, name, ScanDraft.of(formula), steps, bias, Start(name, formula, steps, bias))

        fun new() = opened(null, "", "", emptyList(), ScanSide.BULL)

        /** A saved scan. One that cannot be read keeps its text. */
        fun of(rule: ScanRule) = opened(rule.id, rule.name, text(rule), rule.steps, rule.bias)

        /** An unsaved copy of a ready-made scan. */
        fun copy(rule: ScanRule) = opened(
            null, "My ${rule.name}".take(40), text(rule), rule.steps,
            if (rule.side == ScanSide.NEUTRAL) ScanSide.BULL else rule.side,
        )

        private fun text(rule: ScanRule) = rule.unreadable ?: rule.formula?.let(Formula::format).orEmpty()

        fun restore(saved: List<String>): ScanEdit {
            fun steps(s: String) = s.split(",").mapNotNull(Scan::parse)
            return ScanEdit(
                saved[0].ifEmpty { null }, saved[1], ScanDraft.restore(saved[2]), steps(saved[3]), ScanSide.valueOf(saved[4]),
                Start(saved[5], saved[6], steps(saved[7]), ScanSide.valueOf(saved[8])),
            )
        }
    }
}

/**
 * What saving a scan makes it part of, going by the reader's settings. [paper] trades are only
 * made for scans that expect a rise.
 */
fun savedScanNote(morning: Boolean, close: Boolean, live: Boolean, paper: Boolean, rises: Boolean, alerts: Boolean): String {
    val joins = listOfNotNull(
        "the 08:30 digest".takeIf { morning },
        "the 17:00 digest".takeIf { close },
        "live scan alerts on followed stocks".takeIf { live },
        "paper trades".takeIf { paper && rises },
    )
    val what = if (joins.isEmpty()) "Digests, live scan alerts and paper trades leave this scan alone as set now."
    else "Saving adds this scan to ${joins.joinToString(", ")}." + if (alerts) "" else " Alerts are off, so nothing is notified."
    return "$what Change this under Digests on the Scans page, and Live scan alerts on Today."
}

/**
 * One side of a condition while it is being edited. [value] is the formula text of the pick, or of a
 * value the picker cannot show; the rest are the number fields as typed.
 */
data class SideEdit(val value: String = "", val count: String = "", val period: String = "", val times: String = "1") {
    val choice: ValueChoice? get() = ScanDraft.operand(value)?.let(ScanValues::choice)

    data class Built(val operand: Formula.Operand?, val problem: String?)

    fun build(): Built {
        if (value.isEmpty()) return Built(null, "Pick a value")
        val fixed = ScanDraft.operand(value) ?: return Built(null, "This value cannot be read")
        val choice = ScanValues.choice(fixed) ?: return Built(fixed, null)
        fun whole(typed: String) = typed.trim().toIntOrNull()?.takeIf { it > 0 }
        val n = if (choice.variant.counts.isEmpty()) null else whole(count) ?: return Built(null, "Enter a whole number of 1 or more")
        val length = if (choice.value.periods.isEmpty()) choice.period else whole(period) ?: return Built(null, "Enter a whole number for the length")
        var operand = choice.value.operand(choice.variant, n, length)
        if (ScanDraft.Side(operand).scalable) {
            val factor = deskNumber(times.trim()) ?: return Built(null, "Enter a number in “times”")
            operand = ScanDraft.scaled(operand, factor)
        } else if (deskNumber(times.trim()) != 1.0) {
            return Built(null, "“times” does not work with this value. Set it to 1, or pick another figure.")
        }
        return ScanDraft.problem(operand)?.let { Built(null, it) } ?: Built(operand, null)
    }

    /** Another "which figure" of the same value. */
    fun pick(variant: ValueVariant): SideEdit {
        val value = choice?.value ?: return this
        return take(of(value.operand(variant, variant.defaultCount, value.defaultPeriod)))
    }

    /** Another value on this side. A number the pick itself asks for, as a search for "ema 50" does, wins over a typed one. */
    fun with(operand: Formula.Operand): SideEdit {
        val asked = of(operand)
        val next = take(asked)
        val choice = asked.choice ?: return next
        return next.copy(
            count = if (choice.count != choice.variant.defaultCount) asked.count else next.count,
            period = if (choice.period != choice.value.defaultPeriod) asked.period else next.period,
        )
    }

    /** [next], keeping "times" and whatever was typed here; only an untouched number follows the new pick. */
    private fun take(next: SideEdit): SideEdit {
        val old = choice
        fun typed(now: String, hadField: Boolean, filled: Int?) = now.takeIf { if (hadField) it != filled?.toString() else it.isNotEmpty() }
        return next.copy(
            count = typed(count, old != null && old.variant.counts.isNotEmpty(), old?.variant?.defaultCount) ?: next.count,
            period = typed(period, old != null && old.value.periods.isNotEmpty(), old?.value?.defaultPeriod) ?: next.period,
            times = times,
        )
    }

    /** Whether "times" has a field: on every value that takes one, and while one is typed on a value that does not. */
    val showsTimes: Boolean get() = choice?.let { ScanDraft.Side(it.operand).scalable || times.trim() != "1" } == true

    companion object {
        fun of(operand: Formula.Operand): SideEdit {
            val choice = ScanValues.choice(operand) ?: return SideEdit(Formula.format(operand))
            return SideEdit(
                Formula.format(choice.operand),
                choice.count?.toString().orEmpty(),
                choice.period?.toString().orEmpty(),
                Formula.format(Formula.Operand.Const(ScanDraft.Side(operand).factor)),
            )
        }
    }
}

/**
 * A condition while it is being edited: the row [row], or a new one for the top rows, for [group], or
 * for a new group when [newGroup].
 */
data class ConditionEdit(
    val row: Long? = null,
    val group: Long? = null,
    val newGroup: Boolean = false,
    val left: SideEdit = SideEdit(),
    val op: Formula.Op = Formula.Op.GT,
    val useNumber: Boolean = true,
    val number: String = "",
    val right: SideEdit = SideEdit(),
) {
    /** The condition, or why it cannot be added, beside the side at fault. */
    data class Checked(val condition: Formula.Condition?, val left: String?, val right: String?)

    private fun rightSide(): SideEdit.Built {
        if (!useNumber) return right.build()
        if (number.isBlank()) return SideEdit.Built(null, "Enter a number")
        val typed = deskNumber(number.trim()) ?: return SideEdit.Built(null, "That is not a number")
        return SideEdit.Built(Formula.Operand.Const(typed), null)
    }

    fun check(): Checked {
        val a = left.build()
        val b = rightSide()
        if (a.operand == null || b.operand == null) return Checked(null, a.problem, b.problem)
        val condition = Formula.Condition(a.operand, op, b.operand)
        return ScanDraft.problem(condition)?.let { Checked(null, null, it) } ?: Checked(condition, null, null)
    }

    /** Whether the parser takes "crosses" between the two sides. */
    val canCross: Boolean
        get() {
            val a = left.build().operand ?: return false
            val b = rightSide().operand ?: return false
            return ScanDraft.problem(Formula.Condition(a, Formula.Op.CROSS_ABOVE, b)) == null
        }

    fun apply(draft: ScanDraft, condition: Formula.Condition): ScanDraft.Edit = when {
        row != null -> draft.rewrite(row, condition)
        // The opposite of the scan's own, since the same kind would read as plain rows.
        newGroup -> draft.addGroup(!draft.any, condition)
        else -> draft.add(condition, group)
    }

    fun save(): List<String> = listOf(
        row?.toString().orEmpty(), group?.toString().orEmpty(), newGroup.toString(), op.name, useNumber.toString(), number,
        left.value, left.count, left.period, left.times, right.value, right.count, right.period, right.times,
    )

    companion object {
        fun of(test: ScanDraft.Test): ConditionEdit {
            val number = test.right.number
            return ConditionEdit(
                row = test.id,
                left = SideEdit.of(test.left.operand),
                op = test.op,
                useNumber = number != null,
                number = number?.let { Formula.format(Formula.Operand.Const(it)) }.orEmpty(),
                right = if (number == null) SideEdit.of(test.right.operand) else SideEdit(),
            )
        }

        fun restore(s: List<String>) = ConditionEdit(
            s[0].toLongOrNull(), s[1].toLongOrNull(), s[2].toBoolean(), SideEdit(s[6], s[7], s[8], s[9]),
            Formula.Op.valueOf(s[3]), s[4].toBoolean(), s[5], SideEdit(s[10], s[11], s[12], s[13]),
        )
    }
}
