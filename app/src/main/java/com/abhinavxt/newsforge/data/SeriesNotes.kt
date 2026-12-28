package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.NseSeries
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/**
 * What NSE's history has shown of the series stocks trade in: which are in BE, and where BE was asked for
 * missing sessions. Kept in [file] between processes, which often end between two syncs; null keeps it in memory only.
 */
internal class SeriesNotes(private val file: File?, private val today: () -> LocalDate) {
    private data class Note(val day: LocalDate, val found: Boolean)

    /** By symbol and [IN_BE], [NOW], or the day the missing sessions came before. */
    private val notes by lazy { ConcurrentHashMap(load()) }

    fun inBe(symbol: String): Boolean = age("$symbol $IN_BE") in 0 until KEEP_DAYS

    /** The day BE was last noted for a stock still taken to be in it. */
    fun beNotedOn(symbol: String): LocalDate? = notes["$symbol $IN_BE"]?.day?.takeIf { inBe(symbol) }

    /** The series of the newest session NSE gave. */
    fun newest(symbol: String, series: String) {
        if (series == NseSeries.BE) notes["$symbol $IN_BE"] = Note(today(), true) else notes.remove("$symbol $IN_BE")
    }

    /**
     * Whether to look in the other series for sessions missing before [before], or up to now for null.
     * Not where it lately had none, nor, for a [topUp], where what it had is [stored].
     */
    fun mayAsk(symbol: String, before: LocalDate?, topUp: Boolean, fromBe: Boolean): Boolean {
        val key = key(symbol, before)
        val note = notes[key] ?: return true
        if (note.found) return before == null || !topUp
        // Sessions still to come can be in the other series, so now is looked at again sooner.
        return age(key) !in 0 until if (before != null) KEEP_DAYS else if (fromBe) 1 else NOW_DAYS
    }

    /** An answer; what was found counts only once it is [stored]. */
    fun asked(symbol: String, before: LocalDate?, found: Boolean) {
        if (!found) notes[key(symbol, before)] = Note(today(), false)
        else notes.computeIfPresent(key(symbol, before)) { _, note -> note.takeIf { it.found } }
    }

    /** The sessions found missing before [before], and all else that came with them, are written down. */
    fun stored(symbol: String, before: LocalDate) {
        notes[key(symbol, before)] = Note(today(), true)
    }

    fun isStored(symbol: String, before: LocalDate): Boolean = notes[key(symbol, before)]?.found == true

    private fun key(symbol: String, before: LocalDate?) = "$symbol ${before ?: NOW}"

    private fun age(key: String): Long = notes[key]?.let { ChronoUnit.DAYS.between(it.day, today()) } ?: -1

    /** A missing or damaged file is an empty one. */
    private fun load(): Map<String, Note> = try {
        file?.readLines().orEmpty().associate { line ->
            val (symbol, what, day, found) = line.split(' ')
            "$symbol $what" to Note(LocalDate.parse(day), found.toBooleanStrict())
        }
    } catch (_: IOException) {
        emptyMap()
    } catch (_: RuntimeException) {
        emptyMap()
    }

    /** Written aside and renamed into place, without the notes too old to use. */
    @Synchronized
    fun save() {
        // What was found lies in a top-up's reach for some time after; the rest is asked again.
        notes.entries.removeIf { (key, note) -> age(key) !in 0 until if (note.found) FOUND_DAYS else KEEP_DAYS }
        val to = file ?: return
        try {
            val part = File(to.path + ".part")
            part.writeText(notes.entries.joinToString("\n") { (key, note) -> "$key ${note.day} ${note.found}" })
            if (!part.renameTo(to)) part.delete()
        } catch (_: IOException) {
            // Held in memory all the same.
        }
    }

    private companion object {
        const val IN_BE = "BE"
        const val NOW = "now"
        const val KEEP_DAYS = 30L
        const val NOW_DAYS = 7L
        const val FOUND_DAYS = 120L
    }
}
