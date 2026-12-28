package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.tag.IndustrySectors
import com.abhinavxt.newsforge.core.tag.Sector
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Each stock's sector from what the phone holds: the app's own list first, else the industry on
 * an already saved company page. It never asks the network.
 */
class HoldingSectors(
    private val listed: (String) -> Sector?,
    /** The saved page of a symbol; null when there is none. Must not fetch. */
    private val saved: (String) -> Fundamentals?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** A symbol neither names is left out: not classified. */
    suspend fun of(symbols: Collection<String>): Map<String, Sector> = withContext(io) {
        symbols.mapNotNull { symbol ->
            val sector = listed(symbol) ?: saved(symbol)?.let { IndustrySectors.sectorOf(it.industry, it.broadIndustry) }
            sector?.let { symbol to it }
        }.toMap()
    }
}
