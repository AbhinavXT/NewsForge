package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.CategoryGroup
import com.abhinavxt.newsforge.core.research.StrengthSnapshot
import com.abhinavxt.newsforge.core.scan.FallStory
import com.abhinavxt.newsforge.core.tag.HeadlineKind
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.core.tag.Tones
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

/** A company story as the brief weighs it. */
data class BriefStory(
    val clusterId: String,
    val title: String,
    val summary: String?,
    val source: String,
    val link: String,
    val atMillis: Long,
    val category: Category,
    val outlets: Int,
    /** Straight from the exchange, with no newspaper having picked it up. */
    val filing: Boolean,
) {
    val tone: Tone get() = Tones.of(title, category)
}

/** One stock worth attention today, and the reasons in the order a reader asks for them. */
data class FocusStock(
    val symbol: String,
    /** The last session's move, per cent. */
    val change: Double?,
    /** Overnight stories, the weightiest first. */
    val stories: List<BriefStory>,
    /** Results, a record date or a board meeting, today or the next day. */
    val event: UpcomingEvent?,
    val held: Boolean,
    val followed: Boolean,
    val snapshot: StrengthSnapshot?,
    val weight: Double,
    /** Points from the coverage of the main story, when there is more than its headline. */
    val points: List<String> = emptyList(),
    /** Why it moved, searched for when no overnight story says. Null when not searched. */
    val why: List<FallStory>? = null,
    val effects: List<String> = emptyList(),
)

data class MorningBrief(
    val day: LocalDate,
    val builtAtMillis: Long,
    val market: List<String>,
    val focus: List<FocusStock>,
)

object MorningBriefs {
    const val MAX_FOCUS = 8
    /** A move worth explaining, per cent. */
    const val MOVE_PERCENT = 3.0

    /**
     * The stocks to look at first: overnight company news, the last session's big moves and
     * results due, with the reader's own stocks pulled up the list.
     */
    fun focus(
        universe: Set<String>,
        followed: Set<String>,
        held: Set<String>,
        stories: Map<String, List<BriefStory>>,
        moves: Map<String, Double>,
        events: Map<String, UpcomingEvent>,
        scores: Map<String, StrengthSnapshot>,
    ): List<FocusStock> = (universe + followed + held).mapNotNull { symbol ->
        val own = stories[symbol].orEmpty().filter { weigh(it) > 0 }.sortedByDescending(::weigh)
        val move = moves[symbol]
        val event = events[symbol]
        val news = own.firstOrNull()?.let(::weigh) ?: 0.0
        val moved = if (move != null && abs(move) >= MOVE_PERCENT) (abs(move) / 4).coerceAtMost(2.5) else 0.0
        val due = when (event?.type) {
            null -> 0.0
            EventType.RESULTS -> 1.5
            else -> 0.4
        }
        val total = news + moved + due
        // Paperwork alone is not a reason to look, even on a stock the reader holds.
        if (total < MIN_WEIGHT) return@mapNotNull null
        val mine = if (symbol in held) 1.8 else if (symbol in followed) 1.5 else 1.0
        FocusStock(symbol, move, own.take(2), event, symbol in held, symbol in followed, scores[symbol], total * mine)
    }.sortedByDescending { it.weight }.take(MAX_FOCUS)

    private const val MIN_WEIGHT = 0.8

    internal fun weigh(s: BriefStory): Double {
        val kind = when (s.category.group) {
            // A routine payout is on the calendar; it rarely decides the day.
            CategoryGroup.MOVERS, CategoryGroup.RESULTS -> s.category.weight * if (s.category == Category.DIVIDEND) 0.5 else 1.0
            CategoryGroup.VIEWS -> s.category.weight * 0.5
            else -> return 0.0
        }
        // Every small tax or penalty order is filed; one no newspaper repeats is usually routine.
        val routine = s.category == Category.REGULATORY && s.filing && s.outlets <= 1
        return kind * (if (s.tone == Tone.NEUTRAL) 0.6 else 1.0) * (if (routine) 0.4 else 1.0) +
            0.25 * ln(s.outlets.coerceAtLeast(1).toDouble())
    }

    /**
     * What could follow, from the kind of news, the move already made and what is due.
     *
     * @param bounce the chance of a 3% bounce next session, for a stock that fell hard.
     * @param links what the news means for a followed company that deals with this one.
     */
    fun effects(f: FocusStock, bounce: Double?, links: String?): List<String> = listOfNotNull(
        f.stories.firstOrNull()?.let { mechanism(it.title, it.category, it.tone) }
            ?: f.why?.firstNotNullOfOrNull { w -> HeadlineKind.of(w.title, null, namesCompany = true).let { mechanism(w.title, it, Tones.of(w.title, it)) } },
        f.event?.takeIf { it.type == EventType.RESULTS }
            ?.let { "Results can gap the price either way, and a stop does not protect against a gap. Decide the size before, not after." },
        f.change?.let { move ->
            when {
                bounce != null -> "After a fall like this, about %.0f%% trade 3%% higher the next session.".format(Locale.US, bounce * 100)
                move >= 9 -> "After a rise this big the next day is wild both ways: 39% ran 3% higher, 33% fell 3%."
                move >= 4 -> "After a rise like this the next day is close to a coin toss: 22% ran 3% higher, 18% fell 3%."
                else -> null
            }
        },
        links,
        f.snapshot?.let { s -> "Buy strength ${s.score}, ${s.verdict.label}" + (s.topAgainst?.let { ". Against it: $it" } ?: "") },
    )

    private val SHARE_COUNT = Regex("\\b(bonus|split)\\b", RegexOption.IGNORE_CASE)
    private val BUYBACK = Regex("\\bbuy-?back\\b", RegexOption.IGNORE_CASE)

    private fun mechanism(title: String, category: Category, tone: Tone): String? = when {
        category == Category.OTHER -> null
        SHARE_COUNT.containsMatchIn(title) ->
            "A bonus or split changes the number of shares, not what the company is worth. Buyers who came for it often leave after the record date."
        BUYBACK.containsMatchIn(title) -> "The company buying its own shares can support the price up to the offer, and leaves fewer shares to split the profit."
        else -> byKind(category, tone)
    }

    private fun byKind(category: Category, tone: Tone): String? = when (category) {
        Category.RESULTS -> when (tone) {
            Tone.POSITIVE -> "Brokers may raise their estimates and targets, which can keep buyers coming for days."
            Tone.NEGATIVE -> "Brokers may cut their estimates and targets, which can keep sellers coming for days."
            Tone.NEUTRAL -> "The first move often follows what management says about the next quarters, not the headline profit."
        }
        Category.ORDER_WIN -> "Adds to future sales. How much it matters depends on its size against a year of the company's sales."
        Category.MERGER -> "The target tends to move toward the price offered; the buyer can slip if it overpays or borrows to do it."
        Category.DIVIDEND -> "The price drops by about the dividend on the ex-date, so it is income rather than a gain."
        Category.BLOCK_DEAL -> "A large holder is changing. A seller can cap the price until the shares are absorbed; a strong buyer can support it."
        Category.REGULATORY -> if (tone == Tone.POSITIVE) {
            "Removes a worry that was holding buyers back, if nothing else is pending."
        } else {
            "Can mean a fine, a curb on business or more selling until the size is known. Small tax and penalty orders usually fade."
        }
        Category.RATING -> if (tone == Tone.NEGATIVE) "Borrowing gets dearer, which hurts most where debt is high." else "A better rating makes borrowing cheaper, which helps most where debt is high."
        Category.MANAGEMENT -> "An unplanned exit can unsettle buyers until a successor and a reason are named; a planned change rarely moves the price."
        Category.FUNDRAISE -> "New shares spread the profit thinner; the price they are sold at often acts as a magnet."
        Category.PRICE_TARGET -> "One broker's opinion, not an event. It can move the price for a day; it changes nothing at the company."
        else -> null
    }

    /** What the world overnight points to for the open, in lines. */
    fun market(cue: Double?, cues: List<GlobalCue>, fiiCrore: Double?, diiCrore: Double?, vix: Double?, today: List<UpcomingEvent>): List<String> {
        val crude = cues.firstOrNull { it.code == "@LCO.1" }?.changePercent
        return listOfNotNull(
            cue?.let {
                "Gift Nifty %+.2f%%: points to a %s open.".format(Locale.US, it, if (it >= 0.3) "higher" else if (it <= -0.3) "lower" else "flat")
            },
            GlobalCues.read(cues)?.let { "$it." },
            crude?.takeIf { abs(it) >= 1.5 }?.let {
                if (it > 0) "Dearer crude squeezes fuel retailers, airlines, paints and tyres, and helps oil producers."
                else "Cheaper crude helps fuel retailers, airlines, paints and tyres, and hurts oil producers."
            },
            fiiCrore?.let { f ->
                "Foreign funds %s ₹%,.0f cr last session".format(Locale.US, if (f < 0) "sold" else "bought", abs(f)) +
                    (diiCrore?.let { ", domestic funds %s ₹%,.0f cr".format(Locale.US, if (it < 0) "sold" else "bought", abs(it)) } ?: "") + "."
            },
            vix?.takeIf { it >= 18 }?.let { "India VIX is %.1f: expect wide swings.".format(Locale.US, it) },
            today.takeIf { it.isNotEmpty() }?.joinToString("; ", "Today: ", ".") { it.title },
        )
    }

    /** One line per stock for the notification. */
    fun lines(brief: MorningBrief): List<String> = brief.focus.map { f ->
        val reason = f.stories.firstOrNull()?.title ?: f.event?.title ?: f.why?.firstOrNull()?.title
        listOfNotNull(f.symbol, f.change?.takeIf { abs(it) >= MOVE_PERCENT }?.let { "%+.1f%%".format(Locale.US, it) }, reason).joinToString(" · ")
    }

    /** The brief as plain text, for the assistant to reason over; [showHeld] says which stocks the reader owns. */
    fun text(brief: MorningBrief, showHeld: Boolean): String = buildString {
        appendLine("Morning brief for ${brief.day}")
        brief.market.forEach { appendLine("- $it") }
        // One picked only because it is held would give that away by being here.
        for (f in brief.focus.filter { showHeld || !it.held || it.followed }) {
            appendLine()
            appendLine(f.symbol + (if (f.held && showHeld) " (held)" else if (f.followed) " (followed)" else "") + (f.change?.let { " last session %+.1f%%".format(Locale.US, it) } ?: ""))
            f.stories.forEach { appendLine("- News: ${it.title} (${it.source}). ${it.summary.orEmpty().take(400)}") }
            f.points.forEach { appendLine("- $it") }
            f.why?.forEach { appendLine("- Reported reason: ${it.title}") }
            f.event?.let { appendLine("- Due: ${it.title}") }
            f.effects.forEach { appendLine("- App's note: $it") }
        }
    }
}
