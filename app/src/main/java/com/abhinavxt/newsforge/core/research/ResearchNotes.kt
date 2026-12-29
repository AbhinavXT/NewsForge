package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceAlertRule
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the reader wrote about one stock, and what the app knows about the condition they asked it to watch.
 * Days are epoch days of the session judged.
 */
data class ResearchNote(
    val symbol: String,
    val why: String = "",
    val exitIf: String = "",
    val target: Double? = null,
    /** The price alert made for [target]. */
    val alertId: Long? = null,
    /** A formula; empty when nothing is watched. */
    val condition: String = "",
    /** The last session it was judged and did not hold. */
    val checked: Long? = null,
    /** The first session it held; kept until the reader watches it again. */
    val happened: Long? = null,
    /** Held already when saved, or at the first check after it: not rung. */
    val atSave: Boolean = false,
    /** Told, or not to be told. */
    val rung: Boolean = false,
    /** Why the last try could not judge it; empty when it could. */
    val cannot: String = "",
    val tried: Long? = null,
    /** Which figures it held on. */
    val detail: String = "",
    /** The oldest session still to be judged. */
    val from: Long? = null,
    /** The session of a save whose check could not answer. */
    val saved: Long? = null,
) {
    val hasText: Boolean get() = why.isNotBlank() || exitIf.isNotBlank()
    val isEmpty: Boolean get() = !hasText && target == null && condition.isEmpty()

    /** As never checked. */
    fun unchecked() = copy(checked = null, happened = null, atSave = false, rung = false, cannot = "", tried = null, detail = "", from = null, saved = null)
}

/** The editor's text before it is saved; [kind] is a [NotePreset] name, [FORMULA] or empty. */
data class NoteDraft(
    val why: String = "",
    val exitIf: String = "",
    val target: String = "",
    val kind: String = "",
    val value: String = "",
    /** The saved text the editing began from. */
    val baseWhy: String = "",
    val baseExit: String = "",
) {
    fun sameAs(other: NoteDraft) = copy(baseWhy = "", baseExit = "") == other.copy(baseWhy = "", baseExit = "")

    fun targetNumber(): Double? = ResearchNotes.number(target)

    /** This draft with [older]'s words added, and its other fields where this one has none. */
    fun with(older: NoteDraft) = copy(
        why = ResearchNotes.join(why, older.why), exitIf = ResearchNotes.join(exitIf, older.exitIf),
        target = target.ifBlank { older.target },
        kind = kind.ifEmpty { older.kind }, value = if (kind.isEmpty()) older.value else value,
    )

    /** The formula this asks to watch; null when a preset still lacks its number. */
    fun condition(): String? = when (kind) {
        "" -> ""
        FORMULA -> value.trim()
        else -> ResearchNotes.number(value, signed = true)?.let { n -> NotePreset.entries.first { it.name == kind }.formula(n) }
    }

    companion object {
        const val FORMULA = "FORMULA"

        fun of(n: ResearchNote): NoteDraft {
            val preset = NotePreset.of(n.condition)
            return NoteDraft(
                n.why, n.exitIf, n.target?.let(ResearchNotes::plain).orEmpty(),
                preset?.first?.name ?: if (n.condition.isEmpty()) "" else FORMULA,
                preset?.second ?: n.condition, n.why, n.exitIf,
            )
        }
    }
}

enum class NotePreset(val label: String, private val left: String, private val op: String, val unit: String) {
    PRICE("Price closes below", "close", "<", "₹"),
    DEBT("Debt to equity above", "debtequity", ">", "times"),
    MARGIN("Operating margin below", "opm", "<", "%"),
    PROMOTER("Promoter holding below", "promoter", "<", "%"),
    SALES("Quarterly sales growth below", "salesyoy", "<", "%");

    fun formula(n: Double) = "$left $op ${ResearchNotes.plain(n)}"

    fun words(number: String) = when (unit) {
        "₹" -> "$label ${ResearchNotes.number(number, signed = true)?.let(PriceAlerts::rupees) ?: "₹$number"}"
        "%" -> "$label $number%"
        else -> "$label $number times"
    }

    companion object {
        fun of(formula: String): Pair<NotePreset, String>? = entries.firstNotNullOfOrNull { p ->
            Regex("${p.left} \\${p.op} (-?\\d+(\\.\\d+)?)").matchEntire(formula)?.let { p to it.groupValues[1] }
        }
    }
}

object ResearchNotes {

    const val MAX_TEXT = 2000

    /** How many missed sessions are judged late. */
    private const val MAX_LATE = 10

    /**
     * What an edit of [old] into [new] leaves: all of it, or as much of what was put in as fits. What was
     * already there stays, a longer joined text included.
     */
    fun typed(old: String, new: String): String {
        if (new.length <= MAX_TEXT || new.length <= old.length) return new
        val head = old.commonPrefixWith(new).length
        val tail = old.substring(head).commonSuffixWith(new.substring(head)).length
        val replaced = old.length - head - tail
        var put = new.substring(head, new.length - tail).take(maxOf(MAX_TEXT - head - tail, replaced))
        if (put.lastOrNull()?.isHighSurrogate() == true) put = put.dropLast(1)
        return old.take(head) + put + old.takeLast(tail)
    }

    /** Whether [other] holds words that would be lost were [own] kept alone. */
    fun differs(own: String, other: String): Boolean = own.isNotBlank() && other.isNotBlank() && !own.contains(other)

    /** The sessions up to [current] still to be judged, oldest first. */
    fun due(n: ResearchNote, current: LocalDate): List<LocalDate> {
        val from = n.from ?: n.checked?.plus(1) ?: current.toEpochDay()
        return generateSequence(current) { day -> generateSequence(day.minusDays(1)) { it.minusDays(1) }.first(MarketClock::isTradingDay) }
            .take(MAX_LATE).takeWhile { it == current || it.toEpochDay() >= from }.toList().asReversed()
    }

    private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

    fun day(epochDay: Long): String = DAY.format(LocalDate.ofEpochDay(epochDay))

    fun plain(n: Double): String = java.math.BigDecimal.valueOf(n).stripTrailingZeros().toPlainString()

    /** A typed number, commas allowed; a price is above zero. */
    fun number(text: String, signed: Boolean = false): Double? =
        text.replace(",", "").trim().toDoubleOrNull()?.takeIf { it.isFinite() && (signed || it > 0) }

    fun words(condition: String): String = NotePreset.of(condition)?.let { (p, n) -> p.words(n) } ?: condition

    fun rule(condition: String): ScanRule? = (Formula.parse(condition) as? Formula.Parsed.Ok)
        ?.let { ScanRule("note", "Note", emptyList(), formula = it.query) }

    /** Why [condition] cannot be watched for one stock; null when it can. */
    fun refusal(condition: String): String? {
        val query = when (val parsed = Formula.parse(condition)) {
            is Formula.Parsed.Error -> return parsed.message
            is Formula.Parsed.Ok -> parsed.query
        }
        return when {
            query.top != null || query.sort != null -> "“sort by” and “top” order a list of stocks, and a note watches one stock."
            Formula.Fact.STRENGTH in query.facts -> "rs ranks a stock among a list of stocks, and a note watches one stock."
            Formula.Fact.SECTOR_PE in query.facts || Formula.Fact.INDUSTRY_PE in query.facts ->
                "Sector and industry P/E are worked out from a list of companies, and a note watches one stock."
            Formula.Fact.AGREE in query.facts -> "agree needs prices during the day, and a note is checked after the close."
            Formula.Fact.LEAD in query.facts || query.uses(Formula.Series.BETA) ->
                "lead and beta compare with the Nifty, whose prices only other screens load, so the condition could go unchecked."
            query.uses(Formula.Series.DELIVERY) ->
                "delivery reads NSE's daily files, which only the scans load, so the condition could go unchecked."
            else -> null
        }
    }

    /** Nothing but prices is read, so a session gone by can still be judged. */
    fun onPricesAlone(condition: String): Boolean = rule(condition)?.let { !it.needsAccounts && it.formula?.facts.orEmpty().isEmpty() } == true

    /**
     * [note] after a try that answered; [atSave] for the check made by the save itself. Where that one
     * could not answer, the save's own session still counts as at the save. For company figures, which
     * nobody knew then, the first answer does.
     */
    fun answered(note: ResearchNote, holds: Boolean, session: Long, atSave: Boolean, detail: String = ""): ResearchNote {
        if (note.happened != null) return note
        val prices = onPricesAlone(note.condition)
        return if (holds) {
            val already = atSave || note.saved != null && (!prices || session == note.saved)
            note.copy(happened = session, atSave = already, rung = already, cannot = "", tried = session, detail = detail, from = null)
        } else {
            val waits = note.saved.takeIf { prices && session != it }
            note.copy(checked = session, cannot = "", tried = session, from = null, saved = waits)
        }
    }

    /** [note] after a try that could not judge it: nothing already known is reset. */
    fun unknown(note: ResearchNote, session: Long, why: String, atSave: Boolean = false): ResearchNote =
        if (note.happened != null) note else note.copy(cannot = why, tried = session, saved = if (atSave) session else note.saved)

    /** What an import says of the stocks in [symbols], whose words from the file it did not all take. */
    fun notTaken(symbols: List<String>): String {
        if (symbols.isEmpty()) return ""
        val named = symbols.take(5).joinToString() + if (symbols.size > 5) " and ${symbols.size - 5} more" else ""
        return "Some of your words for $named differ from the file's: where they differ, this phone's were kept and the file's were not taken"
    }

    fun state(n: ResearchNote): String {
        val happened = n.happened
        return when {
            happened != null && n.atSave && n.saved != null && !onPricesAlone(n.condition) ->
                "Already true at the first check, on the close of ${day(happened)}. It will not ring unless you choose “Watch again” and it turns true later."
            happened != null && n.atSave -> "Already true when you saved it, on the close of ${day(happened)}. It will not ring unless you choose “Watch again” and it turns true later."
            happened != null && !n.rung -> "Happened on ${day(happened)}. You have not been told yet: it rings at the next check that can, with notifications on and outside quiet hours."
            happened != null -> "Happened on ${day(happened)}. It will not ring again until you choose “Watch again”."
            n.cannot.isNotEmpty() -> "Cannot be checked: ${n.cannot}. Tried for ${day(n.tried!!)}." +
                n.checked?.let { " Last checked ${day(it)}: not so far." }.orEmpty()
            n.checked != null -> "Not so far, checked ${day(n.checked)}"
            else -> "Not checked yet"
        }
    }

    fun alertKind(target: Double, last: Double): PriceAlertKind = if (target > last) PriceAlertKind.ABOVE else PriceAlertKind.BELOW

    /** Whether [rule] is the alert this note made: the id alone may be another phone's. */
    fun isItsAlert(n: ResearchNote, rule: PriceAlertRule): Boolean =
        rule.id == n.alertId && rule.symbol.equals(n.symbol, ignoreCase = true) && rule.threshold == n.target

    /** Both texts, neither lost. */
    fun join(own: String, other: String): String = when {
        other.isBlank() || own.contains(other) -> own
        own.isBlank() -> other
        else -> "$own\n$other"
    }

    /** When the note on a backup [line] was written; 0 when it does not say. */
    fun writtenAt(line: String): Long = runCatching { JSONObject(line).optLong("written") }.getOrDefault(0)

    /** [written] goes into the backup only; 0 leaves it out. */
    fun encode(n: ResearchNote, written: Long = 0): String = JSONObject()
        .putOpt("written", written.takeIf { it > 0 })
        .put("symbol", n.symbol).put("why", n.why).put("exit", n.exitIf)
        .putOpt("target", n.target).putOpt("alert", n.alertId).put("condition", n.condition)
        .putOpt("checked", n.checked).putOpt("happened", n.happened).put("atSave", n.atSave).put("rung", n.rung)
        .put("cannot", n.cannot).putOpt("tried", n.tried).put("detail", n.detail).putOpt("from", n.from).putOpt("saved", n.saved)
        .toString()

    /** Null for a line that does not read, which the store keeps as it is. */
    fun decode(line: String): ResearchNote? = runCatching {
        val o = JSONObject(line)
        fun long(key: String) = if (o.has(key)) o.getLong(key) else null
        ResearchNote(
            symbol = SymbolRenames.current(o.getString("symbol").also { require(it.isNotBlank()) }),
            why = o.optString("why"), exitIf = o.optString("exit"),
            target = if (o.has("target")) o.getDouble("target") else null, alertId = long("alert"),
            condition = o.optString("condition"), checked = long("checked"), happened = long("happened"),
            atSave = o.optBoolean("atSave"), rung = o.optBoolean("rung"),
            cannot = o.optString("cannot"), tried = long("tried"), detail = o.optString("detail"), from = long("from"), saved = long("saved"),
        ).also { require(it.cannot.isEmpty() || it.tried != null) }
    }.getOrNull()

    /**
     * The notes on [lines], one a stock, and the lines that do not read. A share noted under both its
     * names keeps the new name's note, with the old one's words and whatever it says differently.
     */
    fun decodeAll(lines: List<String>): Pair<List<ResearchNote>, List<String>> {
        val read = lines.map { it to decode(it) }
        val notes = read.mapNotNull { (line, note) -> note?.let { storedUnderOld(line) to it } }
        val one = notes.groupBy { it.second.symbol }.values.map { same ->
            val (old, new) = same.partition { it.first }
            val kept = new.firstOrNull()?.second ?: return@map old.first().second
            old.firstOrNull()?.let { merged(kept, it.second) } ?: kept
        }
        return one to read.filter { it.second == null }.map { it.first }
    }

    private fun storedUnderOld(line: String): Boolean =
        runCatching { SymbolRenames.isOld(JSONObject(line).getString("symbol")) }.getOrDefault(false)

    private fun merged(new: ResearchNote, old: ResearchNote): ResearchNote {
        // What can be watched only once is the new note's; the old one's is put in words beside it.
        val target = old.target?.takeIf { new.target != null && it != new.target }?.let { "Old symbol's target: ${plain(it)}" }
        val condition = old.condition.takeIf { it.isNotEmpty() && new.condition.isNotEmpty() && it != new.condition }
            ?.let { "Old symbol's watch: ${words(it)}" }
        val base = if (new.condition.isEmpty() && old.condition.isNotEmpty()) {
            old.copy(symbol = new.symbol, target = new.target, alertId = new.alertId)
        } else {
            new
        }
        return base.copy(
            why = listOfNotNull(old.why, target, condition).fold(new.why, ::join),
            exitIf = join(new.exitIf, old.exitIf),
            target = new.target ?: old.target,
            alertId = if (new.target != null) new.alertId else old.alertId,
        )
    }

    fun encodeDeleted(n: ResearchNote, draft: NoteDraft?, at: Long): String = JSONObject()
        .put("note", encode(n)).putOpt("draft", draft?.let(::encodeDraft)).put("at", at).toString()

    /** The note, the unsaved text deleted with it, and when. */
    fun decodeDeleted(text: String): Triple<ResearchNote, NoteDraft?, Long>? = runCatching {
        val o = JSONObject(text)
        Triple(decode(o.getString("note"))!!, if (o.has("draft")) decodeDraft(o.getString("draft")) else null, o.getLong("at"))
    }.getOrNull()

    fun encodeDraft(d: NoteDraft): String = JSONObject()
        .put("why", d.why).put("exit", d.exitIf).put("target", d.target).put("kind", d.kind).put("value", d.value)
        .put("baseWhy", d.baseWhy).put("baseExit", d.baseExit).toString()

    fun decodeDraft(text: String): NoteDraft? = runCatching {
        val o = JSONObject(text)
        NoteDraft(
            o.optString("why"), o.optString("exit"), o.optString("target"),
            o.optString("kind").takeIf { k -> k == NoteDraft.FORMULA || NotePreset.entries.any { it.name == k } }.orEmpty(),
            o.optString("value"), o.optString("baseWhy"), o.optString("baseExit"),
        )
    }.getOrNull()
}
