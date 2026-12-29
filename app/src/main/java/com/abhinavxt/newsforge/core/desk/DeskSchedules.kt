package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.desk.DeskCommand.*

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Which commands may run with nobody watching, and when they are due. All times are Indian. */
object DeskSchedules {
    const val MAX = 8
    const val LATE_MILLIS = 60 * 60_000L

    /** A background run is given ten minutes in all, so no command that may take longer than this. */
    const val MAX_RUN_MILLIS = 180_000L

    private const val NOT_A_COMMAND = "That is not a command."

    /** Only these are run unattended. A new command is refused until someone adds it here. */
    private val allowed: Set<DeskCommand> = setOf(
        PRICE, LEVELS, IND, CONF, CHART, EXIT, VAL, FUND, RESULTS, DIV, PE, SEGMENTS, HOLDERS, INVESTOR, TARGETS,
        SCORE, NEWS, SEARCH, INSIDER, DELIV, OB, BOARD, SCAN, QUERY, SIGNALS, COMPARE, WF, HEATMAP, MC, PREOPEN,
        BRIEF, MARKET, MOVERS, SECTORS, FLOWS, OPTIONS, CALENDAR, HOLIDAYS, IPO, HEALTH, ALERTS, WATCHLIST, MUTES,
        SIZE, JOURNAL, PORTFOLIO, SIPS, AUTO, HELP,
    )

    /** Why [line] cannot be scheduled, or null. */
    fun problem(line: String): String? {
        if (line.trim().lines().size > 1 || DeskPins.tooLong(line)) return NOT_A_COMMAND
        return when (val parsed = DeskCommands.parse(line)) {
            DeskLine.Empty, is DeskLine.Unknown -> NOT_A_COMMAND
            is DeskLine.Refused -> parsed.message
            is DeskLine.Run -> problem(parsed.command)
        }
    }

    private fun problem(command: DeskCommand): String? {
        val word = "`${command.word}`"
        return when {
            command == DeskCommand.PAPER -> "$word can place practice trades, so it cannot be scheduled."
            command.changes -> "$word can change your data, so it cannot be scheduled."
            command.timeoutMillis > MAX_RUN_MILLIS -> "$word takes too long to run in the background."
            command !in allowed -> "$word cannot be scheduled."
            else -> null
        }
    }

    /** Whether [schedule] may be queued. A stored one that may not is kept, and left alone. */
    fun valid(schedule: DeskSchedule): Boolean =
        schedule.id.isNotBlank() && schedule.minuteOfDay in 0 until 24 * 60 && problem(schedule.line) == null

    /** [schedules] with [schedule] under a new id. Unchanged when it is not [valid], already there, or there is no room. */
    fun add(schedules: List<DeskSchedule>, schedule: DeskSchedule): List<DeskSchedule> {
        val line = schedule.line.trim()
        val there = schedules.any { it.line.trim() == line && it.minuteOfDay == schedule.minuteOfDay }
        if (there || schedules.size >= MAX || !valid(schedule)) return schedules
        return schedules + schedule.copy(id = UUID.randomUUID().toString(), line = line)
    }

    /** Why [line] at [minuteOfDay] cannot be saved among [schedules], or null. [id] is the one being changed. */
    fun refusal(schedules: List<DeskSchedule>, line: String, minuteOfDay: Int, id: String? = null): String? {
        problem(line)?.let { return it }
        val there = schedules.any { it.id != id && it.line.trim() == line.trim() && it.minuteOfDay == minuteOfDay }
        return when {
            there -> "That is already scheduled for that time."
            id == null && schedules.size >= MAX -> "$MAX scheduled is the most. Remove one first."
            else -> null
        }
    }

    /** [schedules] with the one of [id] given a new line and time, on or off as it was. Unchanged when [refusal] has a reason. */
    fun change(schedules: List<DeskSchedule>, id: String, line: String, minuteOfDay: Int): List<DeskSchedule> =
        if (minuteOfDay !in 0 until 24 * 60 || refusal(schedules, line, minuteOfDay, id) != null) {
            schedules
        } else {
            schedules.map { if (it.id == id) it.copy(line = line.trim(), minuteOfDay = minuteOfDay) else it }
        }

    /** The first trading-day moment strictly after [afterMillis]. */
    fun nextRun(minuteOfDay: Int, afterMillis: Long): Long {
        var day = day(afterMillis)
        while (true) {
            if (MarketClock.isTradingDay(day)) {
                val at = day.atTime(minuteOfDay / 60, minuteOfDay % 60).atZone(MarketClock.ZONE).toInstant().toEpochMilli()
                if (at > afterMillis) return at
            }
            day = day.plusDays(1)
        }
    }

    /** SHUT when the due day turned out to be a holiday. */
    enum class Due { RUN, LATE, SHUT }

    fun due(dueMillis: Long, nowMillis: Long): Due = when {
        !MarketClock.isTradingDay(day(dueMillis)) -> Due.SHUT
        nowMillis - dueMillis > LATE_MILLIS -> Due.LATE
        else -> Due.RUN
    }

    /** The newest due moment to run for a run that was due at [dueMillis]: a later one, if one fell within the last hour. */
    fun newest(minuteOfDay: Int, dueMillis: Long, nowMillis: Long): Long =
        nextRun(minuteOfDay, nowMillis - LATE_MILLIS - 1).takeIf { it > dueMillis && it <= nowMillis } ?: dueMillis

    fun minuteOf(millis: Long): Int =
        Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).let { it.hour * 60 + it.minute }

    /**
     * Whose text may be put in a notification. An answer that can name the reader's trades, holdings,
     * followed stocks or alerts is not here, and neither is a command until someone adds it.
     */
    private val shown: Set<DeskCommand> = setOf(
        PRICE, LEVELS, IND, CONF, CHART, VAL, FUND, PE, SEGMENTS, HOLDERS, INVESTOR, TARGETS, SCORE, NEWS, SEARCH,
        OB, BOARD, WF, HEATMAP, MC, MARKET, MOVERS, SECTORS, FLOWS, OPTIONS, HOLIDAYS, IPO, HEALTH, MUTES, HELP,
    )

    /** These answer for the reader's own stocks when none is named, and only for the named one otherwise. */
    private val shownForAStock: Set<DeskCommand> = setOf(RESULTS, DIV, INSIDER, DELIV, SIGNALS, CALENDAR)

    /** Text for the shade; null = say only that it was answered. */
    fun shadeText(line: DeskLine.Run, answer: DeskAnswer): String? {
        val stock = line.args.firstOrNull()
        val public = line.command in shown ||
            line.command in shownForAStock && stock != null && !stock.equals("latest", ignoreCase = true)
        if (line.private || answer.private) return null
        return if (public) answer.text else answer.shade
    }

    private fun day(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
}
