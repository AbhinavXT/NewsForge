package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.VolumeProfile
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.core.tag.Tones

/** A name trading unusually heavily with a story of its own behind it. */
data class NewsMover(
    val symbol: String,
    val relativeVolume: Double,
    val changePercent: Double?,
    val headline: String,
    val publishedAt: Long,
    val clusterId: String,
    val tone: Tone,
)

/**
 * PKScreener's "News Outlook", in this app's terms: volume gainers that have news.
 *
 * Volume says the market is paying attention; the story says to what; the tone says which
 * way the news cuts. Together they separate the headlines being acted on from the ones
 * being ignored, which neither the feed nor the price can do alone.
 */
object NewsMovers {

    /** The badge's own "active" line, so this list and the cards agree. */
    const val MIN_RATIO = VolumeProfile.ACTIVE_RATIO

    /** Only stories this recent can be what the volume is about. */
    const val WINDOW_MS = 24L * 60 * 60 * 1000

    const val MAX = 20

    data class Story(
        val clusterId: String,
        val title: String,
        val category: Category,
        val publishedAt: Long,
        val symbols: List<String>,
    )

    fun select(
        stories: List<Story>,
        relativeVolumes: Map<String, Double>,
        changes: Map<String, Double?>,
        nowMillis: Long,
        minRatio: Double = MIN_RATIO,
    ): List<NewsMover> {
        val newest = HashMap<String, Story>()
        for (story in stories) {
            if (nowMillis - story.publishedAt > WINDOW_MS) continue
            for (symbol in story.symbols) {
                val held = newest[symbol]
                if (held == null || story.publishedAt > held.publishedAt) newest[symbol] = story
            }
        }
        return newest.mapNotNull { (symbol, story) ->
            val ratio = relativeVolumes[symbol] ?: return@mapNotNull null
            if (ratio < minRatio) return@mapNotNull null
            NewsMover(
                symbol = symbol,
                relativeVolume = ratio,
                changePercent = changes[symbol],
                headline = story.title,
                publishedAt = story.publishedAt,
                clusterId = story.clusterId,
                tone = Tones.of(story.title, story.category),
            )
        }.sortedByDescending { it.relativeVolume }.take(MAX)
    }
}
