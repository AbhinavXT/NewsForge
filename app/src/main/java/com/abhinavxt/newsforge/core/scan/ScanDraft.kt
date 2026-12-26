package com.abhinavxt.newsforge.core.scan

/**
 * A formula being edited, as text and, where it can be tapped, as rows of the parsed query's own
 * nodes. An edit swaps one node, so what was not touched is written back as it was.
 *
 * [text] is what the reader sees and saves. Opening it changes nothing; the first tapped edit
 * rewrites it in [Formula.format]'s standard form. Every edit returns a new draft.
 */
class ScanDraft private constructor(
    val text: String,
    /** Null when the formula can only be edited as text; [error] then says why. */
    val rows: List<Row>?,
    val error: String?,
    /** Whether the top rows are joined by "or" rather than "and". */
    val any: Boolean,
    val sort: Formula.Operand?,
    val ascending: Boolean,
    val top: Int?,
    private val nextId: Long,
) {
    sealed interface Row {
        /** Kept through edits of the row, for a list on screen. */
        val id: Long
    }

    /** One condition, [written] as in the formula; [left], [op] and [right] put the value first. */
    data class Test(override val id: Long, val written: Formula.Condition) : Row {
        /** `40 < rsi(14)` is shown as "RSI above 40", and written back in its own order. */
        val flipped: Boolean get() = constant(written.left)
        val left: Side get() = Side(if (flipped) written.right else written.left)
        val op: Formula.Op get() = if (flipped) mirror(written.op) else written.op
        val right: Side get() = Side(if (flipped) written.left else written.right)

        /** Whether the parser takes "crosses" between these two values. */
        val canCross: Boolean get() = checked(written.copy(op = Formula.Op.CROSS_ABOVE)) is Checked.Ok
    }

    /** `not`, `within()` or deeper nesting: shown as [text], to be removed or edited as text. */
    data class Locked(override val id: Long, val node: Formula.Node) : Row {
        val text: String get() = written(node)
    }

    /** `sector()` or `industry()`, or with [not], not in it. */
    data class Member(override val id: Long, val member: Formula.Node.Member, val not: Boolean) : Row

    /** One level of brackets; [rows] are [Test]s, [Member]s and [Locked]s. */
    data class Group(override val id: Long, val any: Boolean, val rows: List<Row>) : Row

    /** One side of a condition. */
    data class Side(val operand: Formula.Operand) {
        /** The figure, when this side is a plain number. */
        val number: Double? get() = (operand as? Formula.Operand.Const)?.value
        val factor: Double
            get() = when (operand) {
                is Formula.Operand.Of -> operand.factor
                is Formula.Operand.Known -> operand.factor
                is Formula.Operand.Line -> operand.factor
                else -> 1.0
            }

        /** The value without its "times". */
        val value: Formula.Operand get() = if (scalable) scaled(operand, 1.0) else operand

        /** False for maths, streak() and bars_since(): one value, changed only as text. */
        val editable: Boolean get() = operand !is Formula.Operand.Maths && operand !is Formula.Operand.Count

        /** Whether it has a "times" field. */
        val scalable: Boolean get() = operand is Formula.Operand.Of || operand is Formula.Operand.Known || operand is Formula.Operand.Line
    }

    enum class Place { LEFT, RIGHT }

    sealed interface Edit {
        data class Done(val draft: ScanDraft) : Edit
        data class Refused(val reason: String) : Edit
    }

    /** The formula as it stands, or null while it is empty or does not parse. */
    val query: Formula.Query? get() = (Formula.parse(text) as? Formula.Parsed.Ok)?.query

    /** What was typed. The same text gives this draft back, so switching tabs changes nothing. */
    fun withText(typed: String): ScanDraft = if (typed == text) this else open(typed, nextId)

    /** Adds [condition] at the end of the top rows, or of [group]. */
    fun add(condition: Formula.Condition, group: Long? = null): Edit = check(condition) { node ->
        val row = Test(nextId, node)
        if (group == null) return@check done(rows.orEmpty() + row, nextId = nextId + 1)
        if (rows.orEmpty().none { it is Group && it.id == group }) return@check Edit.Refused(GONE)
        done(rows.orEmpty().map { if (it is Group && it.id == group) it.copy(rows = it.rows + row) else it }, nextId = nextId + 1)
    }

    /** A new group, holding [first]: an empty one would not be there. */
    fun addGroup(any: Boolean, first: Formula.Condition): Edit =
        check(first) { done(rows.orEmpty() + Group(nextId, any, listOf(Test(nextId + 1, it))), nextId = nextId + 2) }

    /** A sector or industry condition: in place of the row [row], or added as [add] or [addGroup] would. */
    fun put(member: Formula.Node.Member, not: Boolean, row: Long? = null, group: Long? = null, newGroup: Boolean = false, any: Boolean = false): Edit {
        if (rows == null) return Edit.Refused(TEXT_ONLY)
        if ((Formula.parse(written(member)) as? Formula.Parsed.Ok)?.query?.root != member) return Edit.Refused("This name cannot be written in a formula")
        if (row != null) return change(row) { if (it is Group) null else Member(row, member, not) }
        val new = Member(nextId, member, not)
        if (newGroup) return done(rows + Group(nextId + 1, any, listOf(new)), nextId = nextId + 2)
        if (group == null) return done(rows + new, nextId = nextId + 1)
        if (rows.none { it is Group && it.id == group }) return Edit.Refused(GONE)
        return done(rows.map { if (it is Group && it.id == group) it.copy(rows = it.rows + new) else it }, nextId = nextId + 1)
    }

    fun replace(id: Long, condition: Formula.Condition): Edit = check(condition) { node ->
        change(id) { if (it is Group) null else Test(id, node) }
    }

    /** The row [id] as the builder shows it, value first; a row typed number-first stays so while its number does. */
    fun rewrite(id: Long, shown: Formula.Condition): Edit = test(id) { row ->
        if (row.flipped && constant(shown.right)) Formula.Condition(shown.right, mirror(shown.op), shown.left) else shown
    }

    /** Removes a row, a row of a group, or a whole group. */
    fun remove(id: Long): Edit {
        if (find(id) == null) return Edit.Refused(GONE)
        return done(rows.orEmpty().mapNotNull { row ->
            when {
                row.id == id -> null
                row is Group -> row.copy(rows = row.rows.filter { it.id != id }).takeIf { it.rows.isNotEmpty() }
                else -> row
            }
        })
    }

    /** All or any, for the top rows or for [group]. */
    fun setAny(any: Boolean, group: Long? = null): Edit {
        if (rows == null) return Edit.Refused(TEXT_ONLY)
        if (group == null) return done(rows, any = any)
        val found = find(group) as? Group ?: return Edit.Refused(GONE)
        return done(rows.map { if (it.id == group) found.copy(any = any) else it })
    }

    /** [op] as shown, so with the value first. */
    fun setOp(id: Long, op: Formula.Op): Edit = test(id) { row ->
        row.written.copy(op = if (row.flipped) mirror(op) else op)
    }

    /** The right side becomes a plain number. */
    fun setNumber(id: Long, number: Double): Edit {
        if (!number.isFinite()) return Edit.Refused(NOT_A_NUMBER)
        return put(id, Place.RIGHT) { side -> Formula.Operand.Const(number).takeIf { side.editable } }
    }

    /** A new value on one side. A "times" already there stays, where the new value takes one. */
    fun setValue(id: Long, place: Place, value: Formula.Operand): Edit = put(id, place) { side ->
        if (!side.editable) null
        else if (side.factor != 1.0 && Side(value).scalable && Side(value).factor == 1.0) scaled(value, side.factor)
        else value
    }

    fun setFactor(id: Long, place: Place, factor: Double): Edit {
        if (!factor.isFinite()) return Edit.Refused(NOT_A_NUMBER)
        return put(id, place) { side -> if (side.scalable) scaled(side.operand, factor) else null }
    }

    /** Null [value] takes "sort by" away. */
    fun setSort(value: Formula.Operand?, ascending: Boolean = false): Edit {
        if (rows == null) return Edit.Refused(TEXT_ONLY)
        if (value == null) return done(rows, sort = null, ascending = false)
        val probe = "close > 0 sort by ${Formula.format(value)}"
        return when (val parsed = Formula.parse(probe)) {
            is Formula.Parsed.Error -> Edit.Refused(parsed.message)
            is Formula.Parsed.Ok -> done(rows, sort = parsed.query.sort, ascending = ascending)
        }
    }

    fun setTop(top: Int?): Edit = when {
        rows == null -> Edit.Refused(TEXT_ONLY)
        top != null && top < 1 -> Edit.Refused("“top” needs at least 1")
        else -> done(rows, top = top)
    }

    /** One plain sentence for a screen reader; [name] gives a value's name. */
    fun sentence(row: Row, name: (Formula.Operand) -> String): String = sentence(row, { _, typed -> typed }, name)

    /** As the other, with a sector's or industry's name written by [cased]. */
    fun sentence(row: Row, cased: (Boolean, String) -> String, name: (Formula.Operand) -> String): String = when (row) {
        is Member -> "${row.member.word.replaceFirstChar(Char::uppercase)} is ${if (row.not) "not " else ""}" +
            row.member.names.joinToString(" or ") { cased(row.member.industry, it) }
        is Locked -> "Advanced condition, edit as text: ${row.text}"
        is Group -> "${if (row.any) "Any" else "All"} of: ${row.rows.joinToString("; ") { sentence(it, cased, name) }}"
        is Test -> {
            val unit = ScanValues.choice(row.left.operand)?.variant?.unit
            fun say(side: Side): String {
                if (side.number != null) return Formula.format(side.operand).let { unit?.said(it) ?: it }
                if (!side.editable) return Formula.format(side.operand)
                val times = if (side.factor == 1.0) "" else "${Formula.format(Formula.Operand.Const(side.factor))} times "
                return times + name(side.value)
            }
            val op = when (row.op) {
                Formula.Op.GT -> "above"
                Formula.Op.LT -> "below"
                Formula.Op.GE -> "at least"
                Formula.Op.LE -> "at most"
                Formula.Op.CROSS_ABOVE -> "crosses above"
                Formula.Op.CROSS_BELOW -> "crosses below"
            }
            "${say(row.left)} $op ${say(row.right)}"
        }
    }

    /** For saved state: the rows with their ids, then [text] as typed. [restore] reads it. */
    fun encode(): String {
        if (rows == null) return "T $nextId\n$text"
        fun line(row: Row): List<String> = when (row) {
            is Test -> listOf("R ${row.id} ${Formula.format(row.written)}")
            is Locked -> listOf("R ${row.id} ${row.text}")
            is Member -> listOf("R ${row.id} ${written(node(row))}")
            is Group -> listOf("G ${row.id} ${row.any}") + row.rows.flatMap(::line).map { "M" + it.drop(1) }
        }
        val head = "S $nextId $any $ascending ${top ?: 0} ${sort?.let(Formula::format).orEmpty()}"
        return (listOf(head) + rows.flatMap(::line) + "" + text).joinToString("\n")
    }

    private fun find(id: Long): Row? =
        rows.orEmpty().flatMap { if (it is Group) listOf(it) + it.rows else listOf(it) }.firstOrNull { it.id == id }

    /** Runs [then] with [condition] as the parser reads it, or says why it cannot be used. */
    private fun check(condition: Formula.Condition, then: (Formula.Condition) -> Edit): Edit {
        if (rows == null) return Edit.Refused(TEXT_ONLY)
        return when (val checked = checked(condition)) {
            is Checked.Ok -> then(checked.condition)
            is Checked.No -> Edit.Refused(checked.reason)
        }
    }

    private fun test(id: Long, edit: (Test) -> Formula.Condition?): Edit {
        if (rows == null) return Edit.Refused(TEXT_ONLY)
        val row = find(id) as? Test ?: return Edit.Refused(GONE)
        val next = edit(row) ?: return Edit.Refused("This value can only be changed as text")
        return replace(id, next)
    }

    private fun put(id: Long, place: Place, edit: (Side) -> Formula.Operand?): Edit = test(id) { row ->
        val written = row.written
        // The left as shown is the written right when the row is flipped.
        if ((place == Place.LEFT) != row.flipped) edit(Side(written.left))?.let { written.copy(left = it) }
        else edit(Side(written.right))?.let { written.copy(right = it) }
    }

    /** Swaps the row [id] for what [swap] gives; null refuses. */
    private fun change(id: Long, swap: (Row) -> Row?): Edit {
        val found = find(id) ?: return Edit.Refused(GONE)
        val next = swap(found) ?: return Edit.Refused(GONE)
        fun at(row: Row): Row = when {
            row.id == id -> next
            row is Group -> row.copy(rows = row.rows.map(::at))
            else -> row
        }
        return done(rows.orEmpty().map(::at))
    }

    private fun done(
        rows: List<Row>,
        any: Boolean = this.any,
        sort: Formula.Operand? = this.sort,
        ascending: Boolean = this.ascending,
        top: Int? = this.top,
        nextId: Long = this.nextId,
    ): Edit {
        // An edit that changes nothing must not rewrite what was typed.
        if (rows == this.rows && any == this.any && sort == this.sort && ascending == this.ascending && top == this.top) return Edit.Done(this)
        val text = if (rows.isEmpty()) "" else Formula.format(build(rows, any, sort, ascending, top))
        // Never one that Save would then refuse.
        if (text.length > ScanEdit.MAX_FORMULA && text.length > this.text.length) {
            return Edit.Refused("That would make the formula longer than ${ScanEdit.MAX_FORMULA} characters")
        }
        return Edit.Done(ScanDraft(text, rows, null, any, sort, ascending, top, nextId))
    }

    private sealed interface Checked {
        data class Ok(val condition: Formula.Condition) : Checked
        data class No(val reason: String) : Checked
    }

    companion object {
        private const val GONE = "That row is no longer there"
        private const val TEXT_ONLY = "This formula can only be edited as text"
        private const val NOT_A_NUMBER = "That is not a number"

        fun of(text: String): ScanDraft = open(text, 1)

        /** Why the parser will not take [condition], or null. */
        fun problem(condition: Formula.Condition): String? = (checked(condition) as? Checked.No)?.reason

        /** The value written as [text], or null. */
        fun operand(text: String): Formula.Operand? = (Formula.parse("$text > 0") as? Formula.Parsed.Ok)?.query?.conditions?.singleOrNull()?.left

        /** Why [o] cannot be used, or null. */
        fun problem(o: Formula.Operand): String? = when (val result = Formula.parse("${Formula.format(o)} > 0")) {
            is Formula.Parsed.Error -> result.message.removePrefix("Condition 1: ")
            is Formula.Parsed.Ok -> "This value cannot be used".takeIf { result.query.conditions.singleOrNull()?.left != o }
        }

        fun restore(saved: String): ScanDraft {
            val lines = saved.split("\n")
            val head = lines.first().split(" ", limit = 6)
            if (head[0] == "T") return open(saved.substringAfter('\n'), head[1].toLong())
            val end = lines.indexOf("")
            val rows = ArrayList<Row>()
            for (line in lines.subList(1, end)) {
                val (kind, id, rest) = line.split(" ", limit = 3)
                if (kind == "G") {
                    rows += Group(id.toLong(), rest.toBoolean(), emptyList())
                    continue
                }
                val row = row(id.toLong(), parsed(rest).root)
                if (kind == "M") (rows.last() as Group).let { rows[rows.lastIndex] = it.copy(rows = it.rows + row) } else rows += row
            }
            val sort = head[5].takeIf { it.isNotEmpty() }?.let { parsed("close > 0 sort by $it").sort }
            val text = lines.drop(end + 1).joinToString("\n")
            return ScanDraft(text, rows, null, head[2].toBoolean(), sort, head[3].toBoolean(), head[4].toInt().takeIf { it > 0 }, head[1].toLong())
        }

        private fun parsed(text: String) = (Formula.parse(text) as Formula.Parsed.Ok).query

        private fun open(text: String, firstId: Long): ScanDraft {
            fun textOnly(why: String) = ScanDraft(text, null, why, false, null, false, null, firstId)
            if (text.isBlank()) return ScanDraft(text, emptyList(), null, false, null, false, null, firstId)
            val typed = when (val result = Formula.parse(text)) {
                is Formula.Parsed.Error -> return textOnly(result.message)
                is Formula.Parsed.Ok -> result.query
            }
            // Rows come from the standard form, so brackets that change nothing are gone at every depth.
            val standard = Formula.format(typed)
            val query = (Formula.parse(standard) as? Formula.Parsed.Ok)?.query ?: return textOnly(TEXT_ONLY)
            var id = firstId
            val any = query.root is Formula.Node.Either
            val rows = parts(query.root, any).map { node ->
                if (node is Formula.Node.All || node is Formula.Node.Either) {
                    val inner = node is Formula.Node.Either
                    Group(id++, inner, parts(node, inner).map { row(id++, it) })
                } else {
                    row(id++, node)
                }
            }
            // The safety test: rows that would not write the same formula back are not offered.
            if (Formula.format(build(rows, any, query.sort, query.ascending, query.top)) != standard) return textOnly(TEXT_ONLY)
            return ScanDraft(text, rows, null, any, query.sort, query.ascending, query.top, id)
        }

        /** The parts of [node] joined one way, brackets that change nothing taken out. */
        private fun parts(node: Formula.Node, any: Boolean): List<Formula.Node> = when {
            any && node is Formula.Node.Either -> node.parts.flatMap { parts(it, true) }
            !any && node is Formula.Node.All -> node.parts.flatMap { parts(it, false) }
            else -> listOf(node)
        }

        private fun row(id: Long, node: Formula.Node): Row = when {
            node is Formula.Node.Test -> Test(id, node.condition)
            node is Formula.Node.Member -> Member(id, node, false)
            node is Formula.Node.Not && node.part is Formula.Node.Member -> Member(id, node.part, true)
            else -> Locked(id, node)
        }

        private fun joined(parts: List<Formula.Node>, any: Boolean): Formula.Node =
            parts.singleOrNull() ?: if (any) Formula.Node.Either(parts) else Formula.Node.All(parts)

        private fun node(row: Row): Formula.Node = when (row) {
            is Test -> Formula.Node.Test(row.written)
            is Locked -> row.node
            is Member -> if (row.not) Formula.Node.Not(row.member) else row.member
            is Group -> joined(row.rows.map(::node), row.any)
        }

        private fun build(rows: List<Row>, any: Boolean, sort: Formula.Operand?, ascending: Boolean, top: Int?) =
            Formula.Query(joined(rows.map(::node), any), sort, ascending, top)

        private fun written(node: Formula.Node) = Formula.format(Formula.Query(node))

        /** The condition as the parser reads it back, or its reason for refusing it. */
        private fun checked(condition: Formula.Condition): Checked =
            when (val result = Formula.parse(Formula.format(condition))) {
                is Formula.Parsed.Error -> Checked.No(result.message.removePrefix("Condition 1: "))
                is Formula.Parsed.Ok -> (result.query.root as? Formula.Node.Test)?.let { Checked.Ok(it.condition) }
                    ?: Checked.No("This is not one condition")
            }

        private fun constant(o: Formula.Operand): Boolean =
            o is Formula.Operand.Const || o is Formula.Operand.Maths && constant(o.left) && constant(o.right)

        private fun mirror(op: Formula.Op): Formula.Op = when (op) {
            Formula.Op.GT -> Formula.Op.LT
            Formula.Op.LT -> Formula.Op.GT
            Formula.Op.GE -> Formula.Op.LE
            Formula.Op.LE -> Formula.Op.GE
            Formula.Op.CROSS_ABOVE -> Formula.Op.CROSS_BELOW
            Formula.Op.CROSS_BELOW -> Formula.Op.CROSS_ABOVE
        }

        internal fun scaled(o: Formula.Operand, factor: Double): Formula.Operand = when (o) {
            is Formula.Operand.Of -> o.copy(factor = factor)
            is Formula.Operand.Known -> o.copy(factor = factor)
            is Formula.Operand.Line -> o.copy(factor = factor)
            else -> o
        }
    }
}
