package com.abhinavxt.newsforge.core.home

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** A part of the home page; [id] is what is stored. */
enum class HomeSection(val id: String) { INDICES("indices"), PINS("pins"), ACCOUNT("account"), LISTS("lists"), EVENTS("events") }

/** A tab of the calendars section. The economy one shows expected dates only and the dividend one is opt-in, so they start hidden. */
enum class HomeEvent(val id: String, val shownAtFirst: Boolean) { IPOS("ipos", true), EARNINGS("earnings", true), ECONOMY("economy", false), DIVIDENDS("dividends", false) }

/** One row of something the reader can order and switch off. */
data class HomeItem(val id: String, val visible: Boolean = true)

/** The stocks the home lists are drawn from. */
sealed interface HomeUniverse {
    /** An NSE index, by NSE's own name for it. */
    data class Index(val name: String) : HomeUniverse
    data object Followed : HomeUniverse
    /** A list of the reader's own, by [com.abhinavxt.newsforge.core.lists.NamedList.id] so a rename keeps it. */
    data class Named(val id: String) : HomeUniverse

    /** A choice this build cannot read, kept as [stored] so saving does not erase it; shown as [DEFAULT]. */
    data class Unknown(val stored: String) : HomeUniverse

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
    val chartButton: Boolean = false,
    /** The shortcuts, in order; changed with the rules in [HomePins]. */
    val pins: List<HomePin> = emptyList(),
    /** List tabs that appeared since the layout was saved: hidden, and to be marked "New". Not stored. */
    val newIds: Set<String> = emptySet(),
    /** As [newIds], for calendar tabs that start hidden. */
    val newEventIds: Set<String> = emptySet(),
) {
    /** [universe] as this build can draw it. */
    val shownUniverse: HomeUniverse
        get() = if (universe is HomeUniverse.Unknown) HomeUniverse.DEFAULT else universe

    val shownSections: List<HomeSection>
        get() = visible(sections, SECTION_IDS).mapNotNull { id -> HomeSection.entries.firstOrNull { it.id == id } }

    val shownEvents: List<HomeEvent>
        get() = visible(events, EVENT_IDS).mapNotNull { id -> HomeEvent.entries.firstOrNull { it.id == id } }

    fun encode(): String {
        fun items(list: List<HomeItem>) = JSONArray(list.map { JSONArray().put(it.id).put(it.visible) })
        val chosen = when (universe) {
            is HomeUniverse.Index -> JSONObject().put("index", universe.name)
            HomeUniverse.Followed -> JSONObject().put("followed", true)
            is HomeUniverse.Named -> JSONObject().put("list", universe.id)
            is HomeUniverse.Unknown -> JSONObject(universe.stored)
        }
        return JSONObject().put("v", VERSION)
            .put("sections", items(sections)).put("lists", items(lists)).put("events", items(events))
            .put("universe", chosen).put("indices", JSONArray(indices))
            .put("chart", chartSymbol).put("chartButton", chartButton)
            .put("pins", HomePins.encode(pins))
            .toString()
    }

    companion object {
        const val VERSION = 1
        val DEFAULT_INDICES = listOf("NIFTY 50", "NIFTY BANK")
        /** No stock: the button is off until the reader picks one, as the chart draws stocks only. */
        const val DEFAULT_CHART = ""

        val SECTION_IDS = HomeSection.entries.map { it.id }
        val EVENT_IDS = HomeEvent.entries.map { it.id }

        /** Also "Reset to default". [listIds] are the list tabs this build has, in their default order. */
        fun default(listIds: List<String>) = HomeLayout(
            sections = SECTION_IDS.map { HomeItem(it) },
            lists = listIds.distinct().map { HomeItem(it) },
            events = HomeEvent.entries.map { HomeItem(it.id, it.shownAtFirst) },
        )

        /**
         * The stored layout, or the default when there is none or it cannot be read. A header index not
         * in [knownIndices] is dropped, and the default two return when none is left.
         */
        fun decode(raw: String?, listIds: List<String>, knownIndices: Collection<String>): HomeLayout {
            val default = default(listIds)
            val json = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return default
            val chosen = json.optJSONObject("universe")
            val universe = when {
                chosen == null -> default.universe
                chosen.optBoolean("followed") -> HomeUniverse.Followed
                else -> chosen.string("list")?.let { HomeUniverse.Named(it) }
                    ?: chosen.string("index")?.takeIf { it in HomeUniverse.INDICES }?.let { HomeUniverse.Index(it) }
                    ?: HomeUniverse.Unknown(chosen.toString())
            }
            val header = json.optJSONArray("indices")
            val indices = (0 until (header?.length() ?: 0))
                .mapNotNull { header!!.string(it) }
                .filter { it in knownIndices }
                .distinct()
                .take(DEFAULT_INDICES.size)
            // A list tab the store lacks goes last and hidden, unlike a new section or calendar.
            val lists = rows(json.optJSONArray("lists"))
            val new = if (lists.isEmpty()) emptyList() else default.lists.filter { item -> lists.none { it.id == item.id } }
            val events = rows(json.optJSONArray("events"))
            val newEvents = if (events.isEmpty()) emptyList() else default.events.filter { item -> !item.visible && events.none { it.id == item.id } }
            return HomeLayout(
                sections = items(json.optJSONArray("sections"), default.sections),
                lists = if (lists.isEmpty()) default.lists else lists + new.map { it.copy(visible = false) },
                events = items(json.optJSONArray("events"), default.events),
                universe = universe,
                indices = indices.ifEmpty { DEFAULT_INDICES },
                chartSymbol = json.string("chart")?.uppercase(Locale.US)?.let(SymbolRenames::current) ?: DEFAULT_CHART,
                chartButton = json.optBoolean("chartButton", default.chartButton),
                pins = HomePins.decode(json.optJSONArray("pins")),
                newIds = new.map { it.id }.toSet(),
                newEventIds = newEvents.map { it.id }.toSet(),
            )
        }

        // Android's optString gives the word "null" for a JSON null.
        private fun JSONObject.string(key: String): String? =
            if (isNull(key)) null else optString(key).trim().ifEmpty { null }

        private fun JSONArray.string(at: Int): String? =
            if (isNull(at)) null else optString(at).trim().ifEmpty { null }

        private fun rows(stored: JSONArray?): List<HomeItem> =
            (0 until (stored?.length() ?: 0)).mapNotNull { i ->
                val row = stored!!.optJSONArray(i) ?: return@mapNotNull null
                val id = row.string(0) ?: return@mapNotNull null
                HomeItem(id, row.optBoolean(1, true))
            }.distinctBy { it.id }

        /** Stored rows in their order, with each one the store lacks placed after its neighbour in [defaults]. */
        private fun items(stored: JSONArray?, defaults: List<HomeItem>): List<HomeItem> {
            val read = rows(stored).toMutableList()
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
