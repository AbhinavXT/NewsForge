package com.abhinavxt.newsforge.core.news

import kotlin.math.abs

/** A row of the list: an item's key and how far its top is below the top of the view, negative above it. */
data class RowPlace(val key: String, val offset: Int)

/**
 * Which entry to hold still when a new list replaces the one on screen, and where.
 *
 * The first entry in view that did not move: the same key with the same latest story. If all of them moved or went
 * into others, the entry nearest in time to the first. Null leaves the list alone, when nothing in view is an entry.
 *
 * @param shown the rows in view, from the top; rows that are not entries are passed over.
 */
fun keepPlace(before: List<NewsEvent>, after: List<NewsEvent>, shown: List<RowPlace>): RowPlace? {
    val old = before.associateBy { it.key }
    val new = after.associateBy { it.key }
    val entries = shown.filter { it.key in old }
    entries.firstOrNull { new[it.key]?.latestAt == old.getValue(it.key).latestAt }?.let { return it }
    val first = entries.firstOrNull() ?: return null
    val at = old.getValue(first.key).latestAt
    val nearest = after.minByOrNull { abs(it.latestAt - at) } ?: return null
    // How far one entry was read into says nothing about another: it starts no higher than the top.
    return RowPlace(nearest.key, first.offset.coerceAtLeast(0))
}

/** The stored stories of an entry that are saved, by cluster. */
fun NewsEvent.savedStories(): List<String> = versions.filter { it.saved }.mapNotNull { it.clusterId }.distinct()
