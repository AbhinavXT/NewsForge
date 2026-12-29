package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.tag.HeadlineKind

/**
 * The kind the News tab shows for a story: [HeadlineKind] again, for rows stored before intake read them that
 * way. On a row stored since, it changes nothing. A filing and a story stored as General keep their kind.
 *
 * For display after grouping: what is stored, notified and scored is untouched.
 */
internal fun displayKind(v: NewsVersion): Category {
    if (v.feedKind.isNse || v.category == Category.OTHER) return v.category
    return HeadlineKind.of(v.title, v.category, v.named.isNotEmpty())
}

internal fun NewsVersion.asShown(): NewsVersion = displayKind(this).let { if (it == category) this else copy(category = it) }
