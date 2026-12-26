package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.ScanBars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the scans read from NSE's daily files. Nothing here asks a server for anything. */
class ScanFiles(
    val sessions: SessionFileRepository,
    /** The listed companies; null when the list is not on the phone. */
    private val companies: suspend () -> Set<String>?,
) {
    /** The company shares of the newest file, ETFs and the like left out; null when the company list cannot tell them apart. */
    suspend fun market(): Set<String>? = withContext(Dispatchers.IO) {
        val listed = companies() ?: return@withContext null
        sessions.adopt()
        sessions.days().lastOrNull()?.let(sessions::read)?.rows.orEmpty().mapNotNullTo(LinkedHashSet()) { row -> row.symbol.takeIf { it in listed } }
    }

    suspend fun hasCompanyList(): Boolean = withContext(Dispatchers.IO) { companies() != null }

    suspend fun read(symbols: Set<String>): SessionBars = sessions.bars(SessionFileRepository.KEEP, symbols)
}

/** [stored] with each stock's bars from [files] where the files have the better history. */
fun SessionBars.over(symbols: Set<String>, stored: Map<String, List<Candle>>, events: PriceEvents?, now: Long): Map<String, List<Candle>> =
    ScanBars.merged(symbols, stored, this.symbols, ::bars, events?.let { it::between }, now)

/** Every name the scans cover: the followed ones, plus the chosen list's. */
suspend fun scanSymbols(
    universe: ScanUniverse,
    followed: Set<String>,
    members: suspend (String) -> List<String>,
    files: ScanFiles?,
): Set<String> = followed + when {
    universe == ScanUniverse.ALL -> files?.market().orEmpty()
    else -> universe.index?.let { members(it) }.orEmpty()
}
