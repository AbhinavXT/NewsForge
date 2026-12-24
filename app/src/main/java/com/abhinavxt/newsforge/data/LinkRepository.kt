package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.links.LinkAlerts
import com.abhinavxt.newsforge.core.links.Material
import com.abhinavxt.newsforge.core.links.MaterialMove
import com.abhinavxt.newsforge.core.links.StockLinks
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant

/** What followed companies use and who they deal with, remembered so news elsewhere can be matched to them. */
class LinkRepository(
    context: Context,
    private val webs: StockWebRepository,
    private val extras: MarketExtrasRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.applicationContext.getSharedPreferences("links", Context.MODE_PRIVATE)

    fun links(): List<StockLinks> = LinkAlerts.decode(prefs.getString(KEY_LINKS, null))

    /** The day material moves were last checked, so they are looked at once a day. */
    var lastMaterialDay: Long
        get() = prefs.getLong(KEY_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_DAY, value).apply()

    /** Rebuilds the one followed company whose links are oldest: a sync can afford one web, not thirty. */
    suspend fun refreshOldest(followed: Set<String>) {
        val held = links().associateBy { it.symbol }
        val next = followed.minByOrNull { held[it]?.atMillis ?: 0L } ?: return
        if (clock() - (held[next]?.atMillis ?: 0L) < MAX_AGE_MS) return
        val web = webs.quick(next)
        // A source that did not answer must not wipe out links it gave last week.
        val fresh = if (web.missing.isEmpty() || held[next] == null) LinkAlerts.of(web, clock()) else held.getValue(next).copy(atMillis = clock())
        val all = held.filterKeys { it in followed } + (next to fresh)
        prefs.edit().putString(KEY_LINKS, LinkAlerts.encode(all.values.toList())).apply()
    }

    /** Unusual weekly moves among the materials [links] use. */
    suspend fun materialMoves(links: List<StockLinks>): List<MaterialMove> {
        val today = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()
        return links.flatMap { l -> l.materials.map { it.material } }.distinct()
            .mapNotNull { m: Material -> m.code?.let { extras.dailyCloses(it) }?.let { LinkAlerts.move(m, it, today) } }
    }

    private companion object {
        const val KEY_LINKS = "links"
        const val KEY_DAY = "material_day"
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    }
}
