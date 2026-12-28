package com.abhinavxt.newsforge.core.home

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** A part of the home page; [id] is what is stored. */
enum class HomeSection(val id: String) { INDICES("indices"), ACCOUNT("account"), LISTS("lists"), EVENTS("events") }

/** A tab of the calendars section. The economy one shows expected dates only, so it starts hidden. */
enum class HomeEvent(val id: String, val shownAtFirst: Boolean) { IPOS("ipos", true), EARNINGS("earnings", true), ECONOMY("economy", false) }

/** One row of something the reader can order and switch off. */
data class HomeItem(val id: String, val visible: Boolean = true)

/** The stocks the home lists are drawn from. */
sealed interface HomeUniverse {
    /** An NSE index, by NSE's own name for it. */
    data class Index(val name: String) : HomeUniverse
    data object Followed : HomeUniverse
    data class Named(val name: String) : HomeUniverse

    companion object {
        val INDICES = listOf("NIFTY 50", "NIFTY 100", "NIFTY 200", "NIFTY 500")
        val DEFAULT: HomeUniverse = Index("NIFTY 500")
    }
}

/**
 * What the reader has chosen to see on the home page.
 *
 * Ids this version does not know stay in the stored order, so a newer or older build loses
 * nothing; [visible] and [move] pass over them.
 */
data class HomeLayout(
    val sections: List<HomeItem>,
    val lists: List<HomeItem>,
    val events: List<HomeItem>,
    val universe: HomeUniverse = HomeUniverse.DEFAULT,
    /** The two indices in the header, in order. */
    val indices: List<String> = DEFAULT_INDICES,
    val chartSymbol: String = DEFAULT_CHART,
    val chartButton: Boolean = true,
) {
    val shownSections: List<HomeSection>
        get() = visible(sections, SECTION_IDS).mapNotNull { id -> HomeSection.entries.firstOrNull { it.id == id } }

    val shownEvents: List<HomeEvent>
        get() = visible(events, EVENT_IDS).mapNotNull { id -> HomeEvent.entries.firstOrNull { it.id == id } }

    fun encode(): String {
        fun items(list: List<HomeItem>) = JSONArray(list.map { JSONArray().put(it.id).put(it.visible) })
        val chosen = when (universe) {
            is HomeUniverse.Index -> JSONObject().put("index", universe.name)
            HomeUniverse.Followed -> JSONObject().put("followed", true)
            is HomeUniverse.Named -> JSONObject().put("list", universe.name)
        }
        return JSONObject().put("v", VERSION)
            .put("sections", items(sections)).put("lists", items(lists)).put("events", items(events))
            .put("universe", chosen).put("indices", JSONArray(indices))
            .put("chart", chartSymbol).put("chartButton", chartButton)
            .toString()
    }

    companion object {
        const val VERSION = 1
        val DEFAULT_INDICES = listOf("NIFTY 50", "NIFTY BANK")
        const val DEFAULT_CHART = "NIFTY 50"

        val SECTION_IDS = HomeSection.entries.map { it.id }
        val EVENT_IDS = HomeEvent.entries.map { it.id }

        /** Also "Reset to default". [listIds] are the list tabs this build has, in their default order. */
        fun default(listIds: List<String>) = HomeLayout(
            sections = SECTION_IDS.map { HomeItem(it) },
            lists = listIds.distinct().map { HomeItem(it) },
            events = HomeEvent.entries.map { HomeItem(it.id, it.shownAtFirst) },
        )

        /** The stored layout, or the default when there is none or it cannot be read. */
        fun decode(raw: String?, listIds: List<String>): HomeLayout {
            val default = default(listIds)
            val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return default
            val chosen = json.optJSONObject("universe")
            val universe = when {
                chosen == null -> null
                chosen.optBoolean("followed") -> HomeUniverse.Followed
                chosen.optString("list").isNotBlank() -> HomeUniverse.Named(chosen.optString("list"))
                chosen.optString("index") in HomeUniverse.INDICES -> HomeUniverse.Index(chosen.optString("index"))
                else -> null
            }
            val header = json.optJSONArray("indices")
            return HomeLayout(
                sections = items(json.optJSONArray("sections"), default.sections),
                lists = items(json.optJSONArray("lists"), default.lists),
                events = items(json.optJSONArray("events"), default.events),
                universe = universe ?: default.universe,
                indices = DEFAULT_INDICES.mapIndexed { i, fallback -> header?.optString(i)?.takeIf { it.isNotBlank() } ?: fallback },
                chartSymbol = json.optString("chart").trim().uppercase(Locale.US).ifEmpty { DEFAULT_CHART },
                chartButton = json.optBoolean("chartButton", true),
            )
        }

        /** Stored rows in their order, with each one the store lacks placed after its neighbour in [defaults]. */
        private fun items(stored: JSONArray?, defaults: List<HomeItem>): List<HomeItem> {
            val read = (0 until (stored?.length() ?: 0)).mapNotNull { i ->
                val row = stored!!.optJSONArray(i) ?: return@mapNotNull null
                val id = row.optString(0).takeIf { it.isNotBlank() } ?: return@mapNotNull null
                HomeItem(id, row.optBoolean(1, true))
            }.distinctBy { it.id }.toMutableList()
            defaults.forEachIndexed { at, item ->
                if (read.any { it.id == item.id }) return@forEachIndexed
                // The ones before it in [defaults] are all in [read] by now.
                val after = if (at == 0) -1 else read.indexOfFirst { it.id == defaults[at - 1].id }
                read.add(after + 1, item)
            }
            return read
        }

        /** The ids to show, in order. */
        fun visible(items: List<HomeItem>, known: Collection<String>): List<String> =
            items.filter { it.visible && it.id in known }.map { it.id }

        /** [id] swapped with the known row above or below it; unchanged at either end. */
        fun move(items: List<HomeItem>, id: String, up: Boolean, known: Collection<String>): List<HomeItem> {
            val from = items.indexOfFirst { it.id == id }
            if (from < 0) return items
            val beyond = if (up) (from - 1 downTo 0) else (from + 1 until items.size)
            val to = beyond.firstOrNull { items[it].id in known } ?: return items
            return items.toMutableList().also { it[from] = items[to]; it[to] = items[from] }
        }

        fun show(items: List<HomeItem>, id: String, visible: Boolean): List<HomeItem> =
            items.map { if (it.id == id) it.copy(visible = visible) else it }
    }
}
