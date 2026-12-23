package com.abhinavxt.newsforge.core.desk

/**
 * Everything TickerForge knows about one company, as it answers the phone directly.
 *
 * The desk formats; the app draws. Each [DossierCard] arrives with its numbers already
 * written out — "₹1,234.50", "+2.1%", "3 of 5 strategies long" — because the desk is
 * where the knowledge of what a figure means lives, and a card the app has never seen
 * still renders. A new section on the desk needs no app release.
 */
data class Dossier(
    val symbol: String,
    val name: String,
    val atMillis: Long,
    /** False when the desk has no Kite session: live levels and signals are missing. */
    val session: Boolean,
    val cards: List<DossierCard>,
    val alerts: List<DeskAlertRule>,
    val trades: List<DeskTrade>,
    /** Card id to why it is missing, for sections that failed rather than were empty. */
    val errors: Map<String, String>,
)

data class DossierCard(
    val id: String,
    val title: String,
    val headline: String?,
    val tone: Tone,
    val rows: List<Pair<String, String>>,
    val note: String?,
) {
    enum class Tone {
        GOOD, BAD, WARN, NEUTRAL;

        companion object {
            fun of(wire: String?): Tone = when (wire?.trim()?.lowercase()) {
                "good" -> GOOD
                "bad" -> BAD
                "warn" -> WARN
                else -> NEUTRAL
            }
        }
    }
}

/** An alert armed on the desk, which the phone can list and disarm. */
data class DeskAlertRule(val id: Long, val label: String, val kind: String?)

/** An open trade in the desk's journal. */
data class DeskTrade(
    val id: Long,
    val side: String,
    val entry: Double,
    val stop: Double?,
    val target: Double?,
    val quantity: Int,
    val tag: String?,
)

/** The pre-market brief, by section, as the desk would push it. */
data class DeskBrief(
    val atMillis: Long,
    val sections: List<Section>,
    val failed: List<String>,
) {
    data class Section(val id: String, val lines: List<String>) {
        /** The first line is the desk's own heading for the section. */
        val heading: String get() = lines.firstOrNull().orEmpty()
        val body: List<String> get() = lines.drop(1)
    }
}

/** What the desk logged, and what its pre-trade checklist warned about. */
data class DeskLogResult(val tradeId: Long, val warnings: List<String>)
