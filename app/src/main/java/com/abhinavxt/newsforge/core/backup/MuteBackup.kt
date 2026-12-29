package com.abhinavxt.newsforge.core.backup

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import java.util.Locale

/**
 * One mute as the reader set it, as it appears in a backup file.
 *
 * [kind] is kept as written rather than parsed, so that a kind from a newer build is seen
 * for what it is and not taken for another one.
 */
data class MuteRecord(
    val kind: String,
    val value: String,
    val addedAt: Long = 0L,
)

/** What a restore takes of a file's mutes, and what it has to leave. */
data class MuteSelection(
    val missing: List<MuteRecord> = emptyList(),
    /** Mutes this phone lacks that lie past [MuteBackup.MAX_MUTES]. */
    val leftOut: Int = 0,
    /** Kinds in the file that this build does not know. */
    val unknownKinds: List<String> = emptyList(),
)

/** The mutes as text, one per line, and what a restore takes of them. */
object MuteBackup {

    /** Its name in [FeedBackup.BOOKS_KEY]; a build that does not know it passes over it. */
    const val NAME: String = "mutes"

    /** The most mutes one file can bring; far past any list kept by hand. */
    const val MAX_MUTES: Int = 2_000

    fun encode(records: List<MuteRecord>): String = records.joinToString("\n") {
        listOf(it.kind, escape(it.value), it.addedAt.toString()).joinToString("\t")
    }

    /** Lines without a kind or a value are dropped; fields a later build appends are ignored. */
    fun decode(raw: String): List<MuteRecord> = raw.lines().mapNotNull { line ->
        val fields = line.split('\t')
        val kind = fields[0].trim()
        val value = unescape(fields.getOrNull(1).orEmpty()).trim()
        if (kind.isEmpty() || value.isEmpty()) return@mapNotNull null
        MuteRecord(kind, if (kind == MuteKind.SYMBOL.name) SymbolRenames.current(value.uppercase(Locale.US)).takeIf { SymbolRenames.isOld(value.uppercase(Locale.US)) } ?: value else value, fields.getOrNull(2)?.trim()?.toLongOrNull() ?: 0L)
    }

    /** The identity [record] has on a phone, or null for a kind this build does not know. */
    fun keyOf(record: MuteRecord): String? =
        MuteKind.entries.firstOrNull { it.name == record.kind }?.let { MuteRule(it, record.value).key }

    /**
     * What of [restored] this phone lacks, by the keys it already [has][here]. Lines for
     * the same rule are merged into the first of them.
     */
    fun select(restored: List<MuteRecord>, here: Set<String>): MuteSelection {
        val known = LinkedHashMap<String, MuteRecord>()
        val unknown = sortedSetOf<String>()
        for (record in restored) {
            val key = keyOf(record)
            if (key == null) unknown += record.kind else known.putIfAbsent(key, record)
        }
        val entries = known.entries.toList()
        return MuteSelection(
            missing = entries.take(MAX_MUTES).filter { it.key !in here }.map { it.value },
            leftOut = entries.drop(MAX_MUTES).count { it.key !in here },
            unknownKinds = unknown.toList(),
        )
    }

    /** A muted phrase may hold the characters that separate fields and lines. */
    private fun escape(value: String): String = buildString {
        for (c in value) {
            when (c) {
                '\\' -> append("\\\\")
                '\t' -> append("\\t")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                else -> append(c)
            }
        }
    }

    private fun unescape(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c != '\\' || i == text.length) {
                append(c)
                continue
            }
            when (val next = text[i++]) {
                't' -> append('\t')
                'n' -> append('\n')
                'r' -> append('\r')
                else -> append(next)
            }
        }
    }
}
