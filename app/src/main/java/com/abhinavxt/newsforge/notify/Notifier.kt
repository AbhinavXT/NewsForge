package com.abhinavxt.newsforge.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.abhinavxt.newsforge.MainActivity
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.notify.Alert
import com.abhinavxt.newsforge.core.notify.AlertAction
import com.abhinavxt.newsforge.core.notify.AlertActionButton
import com.abhinavxt.newsforge.core.notify.AlertReasons
import com.abhinavxt.newsforge.core.notify.AlertType
import com.abhinavxt.newsforge.core.notify.AlertDigests
import com.abhinavxt.newsforge.core.notify.AlertLevel
import com.abhinavxt.newsforge.core.notify.EventAlert
import com.abhinavxt.newsforge.core.notify.NotificationActions
import com.abhinavxt.newsforge.core.notify.ShadeAlert
import com.abhinavxt.newsforge.core.quote.PriceAlertHit
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.data.model.ArticleSummary

/**
 * Posts alerts.
 *
 * Two channels rather than one, because Android lets a user silence a channel
 * individually — someone who mutes market-wide noise should not thereby mute stories
 * about their own holdings.
 */
class Notifier(
    private val context: Context,
    private val alertsOn: () -> Boolean,
    /** Told of each notification once it is posted: its kind, stocks and title. */
    private val log: (AlertType, List<String>, String) -> Unit = { _, _, _ -> },
) {

    fun ensureChannels() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_HIGH,
                "Watchlist and regulatory",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Companies you follow, and regulator action"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_DESK,
                "Board set-ups",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Traps and reversals the Board flags on stocks you follow"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PRICE,
                "Price alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Levels you set on a company"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_NOTES, "Your notes' conditions", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "What you asked a note on a stock to watch for"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_NORMAL,
                "Market-wide",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Large deals, orders and policy across the market"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_WORDS, "Words in filings", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Filings that hold a word you asked for"
            }
        )
        // World news was removed; without this its channel stays in the system settings.
        manager.deleteNotificationChannel("world_news")
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SCANS,
                "Scan digests",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Set-ups before the open and scan results after the close"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SETUPS,
                "Live set-ups",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Opening-range breaks and scans a followed stock just entered"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SCAN_ALERTS,
                "Scan alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Stocks newly entering a scan you chose"
            }
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SCHEDULED, "Scheduled commands", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Answers to the Desk commands you set a time for"
            }
        )
    }

    /** Whether a scheduled command's answer would be shown: alerts on, permission held, channel not blocked. */
    fun canPostScheduled(): Boolean = canPost() && !channelBlocked(CHANNEL_SCHEDULED)

    /**
     * A scheduled command's answer, or the [reminder] to run one that is not read in the background.
     * A null [text] says only that it was answered. The lock screen gets neither title nor text.
     * One notice for each schedule [id], so a new day replaces the old one.
     */
    fun postScheduled(id: String, line: String, text: String?, reminder: Boolean): Boolean {
        if (!canPost() || channelBlocked(CHANNEL_SCHEDULED)) return false
        ensureChannels()
        val key = "scheduled#$id"
        val title = if (reminder) "$line is due" else line
        val body = when {
            reminder -> "Tap to open Desk and run it."
            text == null -> "Answered. Tap to read it."
            else -> text
        }
        val hidden = NotificationCompat.Builder(context, CHANNEL_SCHEDULED)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle("Scheduled command")
            .setContentText("Tap to open Desk")
            .build()
        val notification = NotificationCompat.Builder(context, CHANNEL_SCHEDULED)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(body.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(deskIntent(key))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(hidden)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(key.hashCode(), notification)
            log(AlertType.SCHEDULED, emptyList(), title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Scheduled answer refused", e)
            false
        }
    }

    /**
     * A live set-up on a followed name: an opening-range break or a scan it just entered.
     *
     * Its own channel at high importance, apart from the digests: these are the ones worth
     * a sound, and a reader who wants only the summaries can silence them separately.
     */
    fun postSetup(type: AlertType, key: String, symbol: String, title: String, detail: String): Boolean {
        if (!canPost()) return false
        ensureChannels()
        val id = key.hashCode()
        val notification = NotificationCompat.Builder(context, CHANNEL_SETUPS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(symbolIntent(symbol, key))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setGroup(GROUP_SETUPS)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            log(type, listOf(symbol), title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Set-up alert refused", e)
            false
        }
    }

    /** [canPost], and the reader has not blocked the scan alerts' own channel, which the system would swallow silently. */
    fun canPostScanAlerts(): Boolean = canPost() && !scanAlertsBlocked()

    /** Whether the reader turned the scan alerts' own channel off in the system's settings. */
    fun scanAlertsBlocked(): Boolean = context.getSystemService(NotificationManager::class.java)
        ?.getNotificationChannel(CHANNEL_SCAN_ALERTS)?.importance == NotificationManager.IMPORTANCE_NONE

    /** Whether the reader turned this channel off in the system's settings. */
    fun channelBlocked(id: String): Boolean = context.getSystemService(NotificationManager::class.java)
        ?.getNotificationChannel(id)?.importance == NotificationManager.IMPORTANCE_NONE

    /** A note's condition has come true. The reader's words are kept off the lock screen. */
    fun postNoteCondition(symbol: String, title: String, text: String): Boolean {
        if (!canPost() || channelBlocked(CHANNEL_NOTES)) return false
        ensureChannels()
        val key = "note#$symbol"
        val notification = NotificationCompat.Builder(context, CHANNEL_NOTES)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(text.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(symbolIntent(symbol, key))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(key.hashCode(), notification)
            log(AlertType.NOTE, listOf(symbol), title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Note alert refused", e)
            false
        }
    }

    /**
     * The stocks that newly entered one scan on one list. A later one of the same [session] replaces it.
     * Tapping opens Scans on that scan and list.
     */
    fun postScanAlert(ruleId: String, list: String, session: Long, title: String, text: String): Boolean {
        if (!canPostScanAlerts()) return false
        ensureChannels()
        val key = "scanalert#$ruleId#$list"
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_SCAN, ruleId)
            putExtra(MainActivity.EXTRA_SCAN_LIST, list)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_SCAN_ALERTS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(context, key.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setGroup(GROUP_SCAN_ALERTS)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify("$key#$session".hashCode(), notification)
            log(AlertType.SCAN_ALERT, emptyList(), title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Scan alert refused", e)
            false
        }
    }

    /** Filings that hold the reader's words: one notification for all a sync found. The words stay off the lock screen. */
    fun postWords(matches: List<com.abhinavxt.newsforge.core.notify.WordMatch>): Boolean {
        if (matches.isEmpty() || !canPost() || channelBlocked(CHANNEL_WORDS)) return false
        ensureChannels()
        val (title, lines) = com.abhinavxt.newsforge.core.notify.WordAlerts.notice(matches)
        // A new one does not replace an unread one before it.
        val key = "words#${matches.first().id}"
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_WORDS, true)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_WORDS)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(lines.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(PendingIntent.getActivity(context, key.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(key.hashCode(), notification)
            log(AlertType.WORDS, matches.mapNotNull { it.symbol }, title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Words in filings refused", e)
            false
        }
    }

    /** The morning's reminder that Zerodha needs today's login; tapping it opens the login page. */
    fun postLoginReminder(): Boolean {
        if (!canPost()) return false
        ensureChannels()
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_LOGIN, true)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_SCANS)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle("Log in to Zerodha")
            .setContentText("Today's login is needed for live prices and the Board.")
            .setContentIntent(
                PendingIntent.getActivity(context, LOGIN_ID, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(LOGIN_ID, notification)
            log(AlertType.LOGIN, emptyList(), "Log in to Zerodha")
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Login reminder refused", e)
            false
        }
    }

    fun cancelLoginReminder() = NotificationManagerCompat.from(context).cancel(LOGIN_ID)

    /**
     * Buy-strength band changes from the after-close sweep: one stock opens its page,
     * several come as one inbox-style list. On the scan channel: an evening read.
     */
    fun postStrengthChanges(changes: List<com.abhinavxt.newsforge.core.research.StrengthChange>): Boolean {
        if (changes.isEmpty() || !canPost()) return false
        ensureChannels()
        val first = changes.first()
        val builder = NotificationCompat.Builder(context, CHANNEL_SCANS)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
        if (changes.size == 1) {
            builder.setContentTitle(first.title)
                .setContentText(first.detail)
                .setStyle(NotificationCompat.BigTextStyle().bigText(first.detail))
                .setContentIntent(symbolIntent(first.symbol, "strength#${first.symbol}"))
        } else {
            val ups = changes.count { it.upgrade }
            val title = "Buy strength: %d up, %d down".format(java.util.Locale.US, ups, changes.size - ups)
            val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
            changes.take(MAX_STRENGTH_LINES).forEach { style.addLine(it.title) }
            if (changes.size > MAX_STRENGTH_LINES) style.setSummaryText("+${changes.size - MAX_STRENGTH_LINES} more")
            builder.setContentTitle(title)
                .setContentText(changes.joinToString(" · ") { it.symbol })
                .setStyle(style)
                .setContentIntent(feedIntent("strength-changes"))
        }
        return try {
            val notification = builder.build()
            NotificationManagerCompat.from(context).notify(STRENGTH_ID, notification)
            log(AlertType.STRENGTH, changes.map { it.symbol }, notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Strength alert refused", e)
            false
        }
    }

    /** The morning brief: the stocks to look at, one a line. It sounds, because it is timed for the open. */
    fun postMorningBrief(lines: List<String>): Boolean =
        postBrief(AlertType.MORNING_BRIEF, if (lines.size == 1) "1 stock to focus on today" else "${lines.size} stocks to focus on today", lines, MORNING_BRIEF_ID, silent = false)

    /** How the day went. Silent: there is nothing to act on until tomorrow. */
    fun postEveningWrap(lines: List<String>): Boolean = postBrief(AlertType.EVENING_WRAP, "How today went", lines, EVENING_WRAP_ID, silent = true)

    /** The week behind and the one ahead; tapping it opens the weekly review. */
    fun postWeekly(lines: List<String>): Boolean = postBrief(AlertType.WEEKLY, "Your week", lines, WEEKLY_ID, silent = false, open = MainActivity.EXTRA_OPEN_REVIEW, onceOnly = true)

    /** A followed or held company has filed its quarter. A revised filing replaces the earlier notice. */
    fun postResults(symbol: String, title: String, text: String): Boolean {
        if (!canPost()) return false
        ensureChannels()
        val key = "results#$symbol"
        val notification = NotificationCompat.Builder(context, CHANNEL_HIGH)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(text.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(symbolIntent(symbol, key))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(key.hashCode(), notification)
            log(AlertType.RESULTS, listOf(symbol), title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Results notice refused", e)
            false
        }
    }

    /** News on a holding beside the reader's own reason for owning it. Silent, and private on the lock screen. */
    fun postThesis(nudge: com.abhinavxt.newsforge.core.research.ThesisNudge): Boolean {
        if (!canPost()) return false
        ensureChannels()
        val notification = NotificationCompat.Builder(context, CHANNEL_SCANS)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(nudge.title)
            .setContentText(nudge.detail.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(nudge.detail))
            .setContentIntent(symbolIntent(nudge.symbol, nudge.key))
            .setAutoCancel(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(nudge.key.hashCode(), notification)
            log(AlertType.THESIS, listOf(nudge.symbol), nudge.title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Thesis nudge refused", e)
            false
        }
    }

    private fun postBrief(
        type: AlertType,
        title: String,
        lines: List<String>,
        id: Int,
        silent: Boolean,
        /** The extra that tells the activity which screen to open. */
        open: String = MainActivity.EXTRA_OPEN_BRIEF,
        /** Posted again while still in the shade, it changes without ringing. */
        onceOnly: Boolean = false,
    ): Boolean {
        if (lines.isEmpty() || !canPost()) return false
        ensureChannels()
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        // The shade shows no more than this many.
        for (line in lines.take(6)) style.addLine(line)
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(open, true)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_SCANS)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(lines.first())
            .setStyle(style)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, open.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setSilent(silent)
            .setOnlyAlertOnce(onceOnly)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            log(type, emptyList(), title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Brief refused", e)
            false
        }
    }

    /**
     * One scan digest: a line per symbol, in the shade's inbox style.
     *
     * Silent: a list to read over coffee, not a signal to act on.
     */
    fun postScanDigest(type: AlertType, title: String, lines: List<String>, morning: Boolean, id: Int = if (morning) SCAN_MORNING_ID else SCAN_CLOSE_ID, openDesk: Boolean = false): Boolean {
        if (lines.isEmpty() || !canPost()) return false
        ensureChannels()
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        for (line in lines) style.addLine(line)
        val notification = NotificationCompat.Builder(context, CHANNEL_SCANS)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(lines.first())
            .setStyle(style)
            .setContentIntent(if (openDesk) deskIntent("scan-digest#$id") else feedIntent("scan-digest#$id"))
            .setAutoCancel(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            log(type, emptyList(), title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Scan digest refused", e)
            false
        }
    }

    /**
     * @return the alerts that actually reached the shade.
     *
     * Reported rather than assumed, because the caller marks what it posts as notified
     * and must not mark what it did not. A refusal partway through the loop used to end
     * the method while the caller went on to record every alert in the batch — so the
     * stories after the failing one were suppressed permanently, having never been shown
     * once.
     */
    fun post(alerts: List<Alert>): List<Alert> {
        if (alerts.isEmpty()) return emptyList()
        if (!canPost()) {
            Log.i(TAG, "Alerts off or not permitted; dropping ${alerts.size} alerts")
            return emptyList()
        }
        ensureChannels()
        val manager = NotificationManagerCompat.from(context)
        val posted = ArrayList<Alert>(alerts.size)
        // Counted before posting: whether a story rings on itself or leaves it to the
        // summary is fixed when it is built, so the decision cannot wait for the loop.
        val batchSize = alerts.groupingBy { it.level }.eachCount()

        for (alert in alerts) {
            val article = alert.candidate
            val channel = channelFor(alert.level)
            val subtitle = buildString {
                // Exposure leads: "why am I being told this" is the first question a
                // notification has to answer.
                alert.tier?.let { append(it.label).append(" · ") }
                append(article.category.label)
                if (article.symbols.isNotEmpty()) {
                    append(" · ")
                    append(article.symbols.take(3).joinToString(" "))
                }
                append(" · ")
                append(article.sourceName)
            }

            // Derived from the cluster so a repeat for the same story replaces rather
            // than stacks. Computed here because the action buttons need it too: each
            // one dismisses the notification it was tapped on.
            val notificationId = article.clusterId.hashCode()

            val builder = NotificationCompat.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_stat_newsforge)
                .setContentTitle(article.title)
                .setContentText(subtitle)
                // Why it rang, in the header where it is read first, and in full once
                // expanded — see AlertReasons.
                .setSubText(AlertReasons.short(alert))
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText("${article.title}\n\nWhy: ${AlertReasons.long(alert)}")
                )
                .setContentIntent(openIntent(article.link, article.clusterId, article.id))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                // Grouped per level so a burst collapses under one summary rather than
                // filling the shade — during results season a batch of four is normal.
                // Per level because a summary belongs to one channel, and the two
                // channels exist to be silenced separately.
                .setGroup(groupFor(alert.level))
                .setGroupAlertBehavior(
                    if (AlertDigests.ringsOnSummary(batchSize[alert.level] ?: 0)) {
                        NotificationCompat.GROUP_ALERT_SUMMARY
                    } else {
                        NotificationCompat.GROUP_ALERT_CHILDREN
                    }
                )
                // Read back by the summary, which only has the shade to go on.
                .addExtras(
                    Bundle().apply {
                        putStringArray(EXTRA_ALERT_SYMBOLS, article.symbols.toTypedArray())
                        putBoolean(EXTRA_ALERT_FOLLOWED, alert.tier != null)
                        putString(EXTRA_ALERT_CLUSTER, article.clusterId)
                    }
                )

            for (button in NotificationActions.forAlert(
                symbols = article.symbols,
                sourceName = article.sourceName,
                // A Watch button on a name already followed would at best be a no-op
                // wearing a label, and on a silenced holding would reset its tier.
                followed = alert.followed,
            )) {
                builder.addAction(actionButton(button, article.id, notificationId))
            }

            val notification = builder.build()

            try {
                manager.notify(notificationId, notification)
                posted += alert
                log(AlertType.STORY, article.symbols, article.title)
            } catch (e: SecurityException) {
                Log.w(TAG, "Notification refused", e)
                break
            }
        }

        // After the loop, so the summary counts this batch alongside whatever earlier
        // syncs left in the shade. Only for levels that gained something: a summary
        // re-rung for a group nothing was added to would be a buzz about old news.
        for (level in posted.mapTo(LinkedHashSet()) { it.level }) {
            postSummary(level, ring = AlertDigests.ringsOnSummary(batchSize[level] ?: 0))
        }
        return posted
    }

    /**
     * Brings the summaries in line with the shade after a story was dismissed in code.
     *
     * The system clears a summary when the user swipes away its last child, but not
     * reliably when the app cancels it — and an action button cancels in code. Silent: a
     * group shrinking is not news.
     *
     * @param dismissedId a story just cancelled. Excluded by hand because the cancel is
     *   queued, and the shade read straight after it can still list the story.
     */
    fun refreshSummaries(dismissedId: Int? = null) {
        for (level in AlertLevel.entries) postSummary(level, ring = false, dismissedId)
    }

    /**
     * Posts, updates or clears the summary for one level.
     *
     * Posted even over a single story. Android draws a group of one as that story, so
     * the summary costs nothing there, and having it already in place is what lets the
     * next story join a group rather than start a second loose entry.
     */
    private fun postSummary(level: AlertLevel, ring: Boolean, dismissedId: Int? = null) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val group = groupFor(level)
        val summaryId = summaryIdFor(level)
        val children = try {
            manager.activeNotifications
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not read the shade", e)
            return
        }.filter { sbn ->
            sbn.id != dismissedId &&
                sbn.notification.group == group &&
                sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        }

        val digest = AlertDigests.of(
            level,
            children.map { sbn ->
                val extras = sbn.notification.extras
                ShadeAlert(
                    title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
                    symbols = extras.getStringArray(EXTRA_ALERT_SYMBOLS)?.toList().orEmpty(),
                    followed = extras.getBoolean(EXTRA_ALERT_FOLLOWED, false),
                    postedAt = sbn.postTime,
                )
            },
        )
        if (digest == null) {
            manager.cancel(summaryId)
            return
        }
        // Clearing an empty group is fine with Alerts off; posting it again is not.
        if (!canPost()) return

        val style = NotificationCompat.InboxStyle().setBigContentTitle(digest.title)
        digest.lines.forEach { style.addLine(it) }
        if (digest.more > 0) style.setSummaryText("+${digest.more} more")

        val summary = NotificationCompat.Builder(context, channelFor(level))
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(digest.title)
            .setContentText(digest.lines.firstOrNull())
            .setStyle(style)
            .setContentIntent(feedIntent(group))
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setGroup(group)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
            .setSilent(!ring)
            // Clearing the pile from the shade, once the summary has said what is in it.
            .addAction(
                R.drawable.ic_done_all,
                "Mark all read",
                markAllReadIntent(
                    clusterIds = children.mapNotNull {
                        it.notification.extras.getString(EXTRA_ALERT_CLUSTER)
                    },
                    notificationIds = children.map { it.id } + summaryId,
                    requestKey = "mark-all#$group",
                ),
            )
            .build()
        try {
            NotificationManagerCompat.from(context).notify(summaryId, summary)
        } catch (e: SecurityException) {
            Log.w(TAG, "Summary refused", e)
        }
    }

    private fun channelFor(level: AlertLevel): String = when (level) {
        AlertLevel.HIGH -> CHANNEL_HIGH
        AlertLevel.NORMAL -> CHANNEL_NORMAL
    }

    private fun groupFor(level: AlertLevel): String = when (level) {
        AlertLevel.HIGH -> GROUP_HIGH
        AlertLevel.NORMAL -> GROUP_NORMAL
    }

    private fun summaryIdFor(level: AlertLevel): Int = "summary#${groupFor(level)}".hashCode()

    /**
     * Posts reminders for scheduled events.
     *
     * Separate from [post] because these are not stories: there is no link to open and no
     * cluster to mark read. Tapping one opens the company's timeline, which is where the
     * date, the exposure and the coverage all sit together.
     */
    fun postEvents(alerts: List<EventAlert>): List<EventAlert> {
        if (alerts.isEmpty()) return emptyList()
        if (!canPost()) {
            Log.i(TAG, "Alerts off or not permitted; dropping ${alerts.size} reminders")
            return emptyList()
        }
        ensureChannels()
        val manager = NotificationManagerCompat.from(context)
        val posted = ArrayList<EventAlert>(alerts.size)

        for (alert in alerts) {
            val notification = NotificationCompat.Builder(context, channelFor(alert.level))
                .setSmallIcon(R.drawable.ic_stat_newsforge)
                .setContentTitle(alert.headline())
                .setContentText("${alert.tier.label} · ${alert.event.title}")
                .setContentIntent(symbolIntent(alert.event.symbol, alert.key))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                // Apart from the stories, so a reminder never inflates a summary's count
                // of things to read.
                .setGroup(GROUP_EVENTS)
                .build()
            try {
                manager.notify(alert.key.hashCode(), notification)
                posted += alert
                log(AlertType.EVENT, listOf(alert.event.symbol), alert.headline())
            } catch (e: SecurityException) {
                Log.w(TAG, "Reminder refused", e)
                return posted
            }
        }
        return posted
    }

    /**
     * Announces an order-block setup on a name you follow: a liquidity trap, or a reversal
     * building at the block.
     *
     * On the Desk channel, and with the newest headline on the
     * name as the body, because that is what this app adds to the board: the flag says
     * something is happening at a level, the headline is often why.
     *
     * @param headlines the latest story title per symbol, where there is one.
     */
    fun postBoard(
        alerts: List<com.abhinavxt.newsforge.core.notify.BoardAlerts.Alert>,
        headlines: Map<String, String>,
    ): List<com.abhinavxt.newsforge.core.notify.BoardAlerts.Alert> {
        if (alerts.isEmpty()) return emptyList()
        if (!canPost()) {
            Log.i(TAG, "Alerts off or not permitted; dropping ${alerts.size} board alerts")
            return emptyList()
        }
        ensureChannels()
        val manager = NotificationManagerCompat.from(context)
        val posted = ArrayList<com.abhinavxt.newsforge.core.notify.BoardAlerts.Alert>(alerts.size)

        for (alert in alerts) {
            val row = alert.row
            val zone = if (row.orderBlockBottom != null && row.orderBlockTop != null) {
                String.format(java.util.Locale.US, "Zone %,.2f–%,.2f", row.orderBlockBottom, row.orderBlockTop)
            } else {
                null
            }
            val facts = listOfNotNull(
                "${row.side.label} · score ${row.score}",
                row.changePercent?.let { String.format(java.util.Locale.US, "%+.2f%%", it) },
                zone,
            ).joinToString(" · ")
            val headline = headlines[row.symbol]
            val notification = NotificationCompat.Builder(context, CHANNEL_DESK)
                .setSmallIcon(R.drawable.ic_stat_newsforge)
                .setContentTitle(alert.title)
                .setContentText(headline ?: facts)
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(listOfNotNull(facts, headline).joinToString("\n"))
                )
                .setContentIntent(symbolIntent(row.symbol, alert.key))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setGroup(GROUP_DESK)
                .build()
            try {
                manager.notify(alert.key.hashCode(), notification)
                posted += alert
                log(AlertType.BOARD, listOf(alert.row.symbol), alert.title)
            } catch (e: SecurityException) {
                Log.w(TAG, "Board alert refused", e)
                return posted
            }
        }
        return posted
    }

    /**
     * Builds one action button.
     *
     * Everything but [AlertAction.CHART] goes to a receiver, because the value of these
     * buttons is acting without a cold start. Chart is the exception by definition: it
     * exists to open the app, at the research screen rather than the article, which is a
     * different destination from the one a tap on the body goes to.
     */
    private fun actionButton(
        button: AlertActionButton,
        articleId: String,
        notificationId: Int,
    ): NotificationCompat.Action {
        val icon = when (button.action) {
            AlertAction.WATCH -> R.drawable.ic_star
            AlertAction.CHART -> R.drawable.ic_chart
            AlertAction.MUTE_SOURCE -> R.drawable.ic_close
            AlertAction.SAVE -> R.drawable.ic_bookmark
            AlertAction.MARK_ALL_READ -> R.drawable.ic_done_all
            AlertAction.REARM_PRICE -> R.drawable.ic_refresh
        }
        val intent = if (button.action == AlertAction.CHART) {
            symbolIntent(button.symbol.orEmpty(), requestTag(articleId, button))
        } else {
            broadcast(button, articleId, notificationId)
        }
        return NotificationCompat.Action.Builder(icon, button.label, intent).build()
    }

    private fun broadcast(
        button: AlertActionButton,
        articleId: String,
        notificationId: Int,
    ): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.intentAction(button.action)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(NotificationActionReceiver.EXTRA_ARTICLE_ID, articleId)
            button.symbol?.let { putExtra(NotificationActionReceiver.EXTRA_SYMBOL, it) }
            button.source?.let { putExtra(NotificationActionReceiver.EXTRA_SOURCE, it) }
        }
        return PendingIntent.getBroadcast(
            context,
            requestKey(articleId, button),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Unique per story *and* per action.
     *
     * PendingIntent equality ignores extras, so two buttons sharing a request code and
     * differing only in what they carry are the same pending intent to the system —
     * which means the second one silently reuses the first one's payload, and Mute
     * quietly becomes Watch.
     */
    private fun requestTag(articleId: String, button: AlertActionButton): String =
        articleId + "#" + button.action.name

    private fun requestKey(articleId: String, button: AlertActionButton): Int =
        requestTag(articleId, button).hashCode()

    /**
     * Announces price alerts that have just fired.
     *
     * Their own channel: a level you set yourself is a different kind of interruption from
     * a story, and someone who silences the news channel should not thereby silence their stops.
     * The main Alerts switch silences these too.
     */
    fun postPriceAlerts(hits: List<PriceAlertHit>): List<PriceAlertHit> {
        if (hits.isEmpty()) return emptyList()
        if (!canPost()) {
            Log.i(TAG, "Alerts off or not permitted; dropping ${hits.size} price alerts")
            return emptyList()
        }
        ensureChannels()
        val manager = NotificationManagerCompat.from(context)
        val posted = ArrayList<PriceAlertHit>(hits.size)
        for (hit in hits) {
            val id = "price#${hit.rule.id}".hashCode()
            val notification = NotificationCompat.Builder(context, CHANNEL_PRICE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setSmallIcon(R.drawable.ic_stat_newsforge)
                .setContentTitle(PriceAlerts.headline(hit))
                .setContentText(PriceAlerts.detail(hit))
                .setStyle(NotificationCompat.BigTextStyle().bigText(PriceAlerts.detail(hit)))
                .setContentIntent(symbolIntent(hit.rule.symbol, "price#${hit.rule.id}"))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setGroup(GROUP_PRICE)
                .addAction(
                    R.drawable.ic_refresh,
                    "Re-arm",
                    PendingIntent.getBroadcast(
                        context,
                        "rearm#${hit.rule.id}".hashCode(),
                        Intent(context, NotificationActionReceiver::class.java).apply {
                            action = NotificationActionReceiver.intentAction(AlertAction.REARM_PRICE)
                            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, id)
                            putExtra(NotificationActionReceiver.EXTRA_PRICE_ALERT_ID, hit.rule.id)
                        },
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                .build()
            try {
                manager.notify(id, notification)
                posted += hit
                log(AlertType.PRICE, listOf(hit.rule.symbol), PriceAlerts.headline(hit))
            } catch (e: SecurityException) {
                Log.w(TAG, "Price alert refused", e)
                return posted
            }
        }
        return posted
    }

    /** Indicator alerts that just fired, on the price channel: levels and crosses you set yourself. */
    fun postIndicatorAlerts(hits: List<com.abhinavxt.newsforge.core.scan.IndicatorAlertHit>): Int {
        if (hits.isEmpty() || !canPost()) return 0
        ensureChannels()
        val manager = NotificationManagerCompat.from(context)
        var posted = 0
        for (hit in hits) {
            val key = "indicator#${hit.alert.id}#${hit.alert.lastFiredMillis ?: 0}"
            val detail = com.abhinavxt.newsforge.core.scan.IndicatorAlerts.detail(hit)
            val notification = NotificationCompat.Builder(context, CHANNEL_PRICE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setSmallIcon(R.drawable.ic_stat_newsforge)
                .setContentTitle(com.abhinavxt.newsforge.core.scan.IndicatorAlerts.headline(hit))
                .setContentText(detail.substringBefore('\n'))
                .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setContentIntent(symbolIntent(hit.alert.symbol, key))
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setGroup(GROUP_PRICE)
                .build()
            try {
                manager.notify("indicator#${hit.alert.id}".hashCode(), notification)
                posted++
                log(AlertType.INDICATOR, listOf(hit.alert.symbol), com.abhinavxt.newsforge.core.scan.IndicatorAlerts.headline(hit))
            } catch (e: SecurityException) {
                Log.w(TAG, "Indicator alert refused", e)
                return posted
            }
        }
        return posted
    }

    /**
     * The night's held-back stories, as one notification.
     *
     * Silent unless something on it is about a followed company: a summary of the night
     * is read with coffee, not rung for, but a holding in it is still worth the sound it
     * would have made at the time.
     *
     * @return whether it reached the shade.
     */
    fun postDigest(alerts: List<Alert>): Boolean {
        if (alerts.isEmpty() || !canPost()) return false
        ensureChannels()
        val followed = alerts.any { it.tier != null }
        val title = "While you were away: ${alerts.size} " +
            if (alerts.size == 1) "story" else "stories"
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        for (alert in alerts.take(AlertDigests.MAX_LINES)) {
            val symbols = alert.candidate.symbols.take(2).joinToString(" ")
            style.addLine(if (symbols.isEmpty()) alert.candidate.title else "$symbols · ${alert.candidate.title}")
        }
        if (alerts.size > AlertDigests.MAX_LINES) {
            style.setSummaryText("+${alerts.size - AlertDigests.MAX_LINES} more")
        }
        val id = DIGEST_ID
        val notification = NotificationCompat.Builder(context, if (followed) CHANNEL_HIGH else CHANNEL_NORMAL)
            .setSmallIcon(R.drawable.ic_stat_newsforge)
            .setContentTitle(title)
            .setContentText(alerts.first().candidate.title)
            .setStyle(style)
            .setContentIntent(feedIntent("digest"))
            .setAutoCancel(true)
            .setSilent(!followed)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .addAction(
                R.drawable.ic_done_all,
                "Mark all read",
                markAllReadIntent(
                    clusterIds = alerts.map { it.candidate.clusterId },
                    notificationIds = listOf(id),
                    requestKey = "mark-all#digest",
                ),
            )
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            log(AlertType.QUIET_DIGEST, alerts.flatMap { it.candidate.symbols }, title)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Digest refused", e)
            false
        }
    }

    /** Marks a group's stories read and clears it, without opening the app. */
    private fun markAllReadIntent(
        clusterIds: List<String>,
        notificationIds: List<Int>,
        requestKey: String,
    ): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.intentAction(AlertAction.MARK_ALL_READ)
            putExtra(NotificationActionReceiver.EXTRA_CLUSTER_IDS, clusterIds.toTypedArray())
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_IDS, notificationIds.toIntArray())
        }
        return PendingIntent.getBroadcast(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Opens the app at the feed, for a summary that is about several stories at once. */
    private fun feedIntent(requestKey: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Opens the Desk log rather than a story: the notice is not about an article. */
    private fun deskIntent(requestKey: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_OPEN_DESK, true)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun symbolIntent(symbol: String, requestKey: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_SYMBOL, symbol)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Routes through [MainActivity] rather than firing ACTION_VIEW directly.
     *
     * Two reasons: the app opens the link in Custom Tabs, matching what tapping the same
     * story in the feed does, and it can mark the story read — a story you read from a
     * notification should not still be bold in the list afterwards.
     */
    private fun openIntent(url: String, clusterId: String, requestKey: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
            putExtra(MainActivity.EXTRA_STORY_LINK, url)
            putExtra(MainActivity.EXTRA_STORY_CLUSTER, clusterId)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            requestKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * On API 33+ posting requires a runtime grant; below that it is implicit. Either way
     * the user can disable the channel, which [NotificationManagerCompat] also reports.
     */
    /** False with the main Alerts switch off, so no post function sends anything. */
    fun canPost(): Boolean = alertsOn() && hasPermission()

    /** What the system allows, whatever the app's own switch says. */
    fun hasPermission(): Boolean {
        val granted = if (android.os.Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return granted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    companion object {
        private const val TAG = "Notifier"
        const val CHANNEL_HIGH = "alerts_high"
        const val CHANNEL_NORMAL = "alerts_normal"
        const val CHANNEL_DESK = "alerts_desk"
        const val CHANNEL_PRICE = "alerts_price"
        const val CHANNEL_NOTES = "note_conditions"
        private const val DIGEST_ID = 4301
        private const val SCAN_MORNING_ID = 4303
        private const val SCAN_CLOSE_ID = 4304
        private const val MORNING_BRIEF_ID = 4305
        private const val EVENING_WRAP_ID = 4306
        const val FLIPS_ID = 4307
        const val NOTABLES_ID = 4302
        private const val STRENGTH_ID = 4310
        private const val LOGIN_ID = 4311
        private const val WEEKLY_ID = 4312
        private const val MAX_STRENGTH_LINES = 6
        const val CHANNEL_WORDS = "filing_words"
        const val CHANNEL_SCANS = "scan_digests"
        const val CHANNEL_SETUPS = "live_setups"
        const val CHANNEL_SCAN_ALERTS = "scan_alerts"
        const val CHANNEL_SCHEDULED = "scheduled_commands"
        private const val GROUP_SCAN_ALERTS = "newsforge_scan_alerts"
        private const val GROUP_SETUPS = "newsforge_setups"
        private const val GROUP_PRICE = "newsforge_price"
        private const val EXTRA_ALERT_CLUSTER = "newsforge.alert.cluster"
        private const val GROUP_HIGH = "newsforge_alerts_high"
        private const val GROUP_NORMAL = "newsforge_alerts_normal"
        private const val GROUP_EVENTS = "newsforge_events"
        private const val EXTRA_ALERT_SYMBOLS = "newsforge.alert.symbols"
        private const val EXTRA_ALERT_FOLLOWED = "newsforge.alert.followed"
        private const val GROUP_DESK = "newsforge_desk"
    }
}
