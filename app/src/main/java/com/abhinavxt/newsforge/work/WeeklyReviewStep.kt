package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.summary.WeeklyReview
import com.abhinavxt.newsforge.data.WeeklyReviewRepository
import com.abhinavxt.newsforge.di.AppContainer

/** Sends the week's review on Sunday evening, once; see [WeeklyReview.dueWeek] for when. */
internal suspend fun weeklyReview(container: AppContainer) = weeklyReview(
    container.weeklyReviewRepository,
    container.alertPreferences.settings(),
    container.alertPreferences.weeklyNotify,
    System.currentTimeMillis(),
    container.notifier::postWeekly,
)

/** A review with nothing to say, or one [post] refused, is not marked: a later sync in the window tries again. */
internal suspend fun weeklyReview(
    repository: WeeklyReviewRepository,
    settings: AlertSettings,
    weeklyOn: Boolean,
    nowMillis: Long,
    post: (List<String>) -> Boolean,
) {
    repository.noteLogStart()
    // The time first: outside the window no file is read.
    val week = WeeklyReview.dueWeek(nowMillis, null, settings, weeklyOn) ?: return
    if (week == repository.lastSent()) return
    val lines = WeeklyReview.lines(repository.refresh())
    if (lines.isNotEmpty() && post(lines)) repository.markSent(week)
}
