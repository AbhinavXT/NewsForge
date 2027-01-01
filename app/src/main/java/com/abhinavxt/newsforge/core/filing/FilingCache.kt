package com.abhinavxt.newsforge.core.filing

/** Which of the downloaded PDFs to keep. */
object FilingCache {
    const val MOST_FILES = 30
    const val MOST_BYTES = 100L * 1024 * 1024

    data class Entry(val name: String, val bytes: Long, val usedAt: Long)

    /**
     * The names to delete: everything past the newest [MOST_FILES], or past the newest that fit in
     * [MOST_BYTES]. The newest always stays, being the one on the screen.
     */
    fun excess(entries: List<Entry>, mostFiles: Int = MOST_FILES, mostBytes: Long = MOST_BYTES): List<String> {
        var count = 0
        var bytes = 0L
        var full = false
        return entries.sortedByDescending { it.usedAt }.filter { entry ->
            full = full || count > 0 && (count >= mostFiles || bytes + entry.bytes > mostBytes)
            if (!full) {
                count++
                bytes += entry.bytes
            }
            full
        }.map { it.name }
    }
}
