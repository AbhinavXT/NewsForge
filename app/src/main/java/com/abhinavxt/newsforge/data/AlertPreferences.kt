package com.abhinavxt.newsforge.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalTime
import com.abhinavxt.newsforge.core.mute.AlertSensitivity
import com.abhinavxt.newsforge.core.notify.AlertSettings

/**
 * Alert settings, on SharedPreferences.
 *
 * Not DataStore: this is four scalars read once per sync from a background worker, which
 * is exactly the case SharedPreferences handles well, and DataStore would add a
 * dependency and a coroutine boundary to save nothing.
 */
class AlertPreferences(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("alerts", Context.MODE_PRIVATE)

    private val state = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))

    /** What the screens draw from, so a change made on one reaches the others. */
    val enabledState: StateFlow<Boolean> = state.asStateFlow()

    /** The main switch: off silences every notification the app sends as an alert. */
    var enabled: Boolean
        get() = state.value
        set(value) {
            // Turning on releases no backlog: older stories and the night's digest count as done.
            if (value && !state.value) {
                armedAt = System.currentTimeMillis()
                lastDigestFor = armedAt
            }
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
            state.value = value
        }

    var sensitivity: AlertSensitivity
        get() = AlertSensitivity.parse(prefs.getString(KEY_SENSITIVITY, null))
        set(value) = prefs.edit().putString(KEY_SENSITIVITY, value.name).apply()

    /**
     * When alerting first looked at the store, or 0 before it has.
     *
     * Nothing stored before this is ever alerted on. Without it the first scan on a
     * fresh install — or the first after an update — would find a store full of
     * unread stories, every one of them new to the alerter.
     */
    var armedAt: Long
        get() = prefs.getLong(KEY_ARMED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_ARMED_AT, value).apply()

    /** Set once old desk rows are follows. In this file because it is backed up with the database. */
    var oldDeskAdopted: Boolean
        get() = prefs.getBoolean("oldDeskAdopted", false)
        set(value) = prefs.edit().putBoolean("oldDeskAdopted", value).apply()

    /** When a full background sync last succeeded, or 0 after one that did not; see `syncTurn`. */
    var lastSyncSucceededAt: Long
        get() = prefs.getLong("lastSyncSucceededAt", 0L)
        set(value) = prefs.edit().putLong("lastSyncSucceededAt", value).apply()

    /** Where the insider checks' turn through the followed names has got to. */
    var insiderCursor: Int
        get() = prefs.getInt("insiderCursor", 0)
        set(value) = prefs.edit().putInt("insiderCursor", value).apply()

    /** The close whose insider trades have been looked at, and the one whose delivery figures have. */
    var insiderDay: Long
        get() = prefs.getLong("insiderDay", 0L)
        set(value) = prefs.edit().putLong("insiderDay", value).apply()

    var deliveryDay: Long
        get() = prefs.getLong("deliveryDay", 0L)
        set(value) = prefs.edit().putLong("deliveryDay", value).apply()

    /**
     * Thresholds come from the chosen sensitivity level.
     *
     * The raw numbers stay in the code rather than the UI: a score is meaningless to
     * anyone who has not read the ranker, and exposing it as a slider would invite
     * settings that quietly turn alerting off or into a firehose.
     */
    /** Whether alerts hold off overnight at all. On by default, as before it was a choice. */
    var quietEnabled: Boolean
        get() = prefs.getBoolean(KEY_QUIET_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_QUIET_ENABLED, value).apply()

    /** Minutes after midnight, so a time survives without a format to parse. */
    var quietFrom: LocalTime
        get() = LocalTime.ofSecondOfDay(prefs.getInt(KEY_QUIET_FROM, DEFAULT_FROM) * 60L)
        set(value) = prefs.edit().putInt(KEY_QUIET_FROM, value.toSecondOfDay() / 60).apply()

    var quietUntil: LocalTime
        get() = LocalTime.ofSecondOfDay(prefs.getInt(KEY_QUIET_UNTIL, DEFAULT_UNTIL) * 60L)
        set(value) = prefs.edit().putInt(KEY_QUIET_UNTIL, value.toSecondOfDay() / 60).apply()

    /** One notification after quiet hours with what they held back. */
    var digestEnabled: Boolean
        get() = prefs.getBoolean(KEY_DIGEST, true)
        set(value) = prefs.edit().putBoolean(KEY_DIGEST, value).apply()

    /** One notification after the close when a followed stock or holding changes buy-strength band. */
    var strengthAlerts: Boolean
        get() = prefs.getBoolean(KEY_STRENGTH, true)
        set(value) = prefs.edit().putBoolean(KEY_STRENGTH, value).apply()

    /** One notification on a trading morning while there is no Zerodha login for the day. */
    var loginReminder: Boolean
        get() = prefs.getBoolean("loginReminder", true)
        set(value) = prefs.edit().putBoolean("loginReminder", value).apply()

    /** The day that reminder last went out, and the day the Markets login card was dismissed. */
    var loginRemindedDay: Long
        get() = prefs.getLong("loginRemindedDay", 0L)
        set(value) = prefs.edit().putLong("loginRemindedDay", value).apply()

    var loginCardDismissedDay: Long
        get() = prefs.getLong("loginCardDismissedDay", 0L)
        set(value) = prefs.edit().putLong("loginCardDismissedDay", value).apply()

    /** One notification when a followed or held company files its quarter. */
    var resultsNotify: Boolean
        get() = prefs.getBoolean("resultsNotify", true)
        set(value) = prefs.edit().putBoolean("resultsNotify", value).apply()

    /** The Sunday evening review of the week. */
    var weeklyNotify: Boolean
        get() = prefs.getBoolean("weeklyNotify", true)
        set(value) = prefs.edit().putBoolean("weeklyNotify", value).apply()

    /** Alerts when a material or a partner of a followed company makes news. */
    var linkAlerts: Boolean
        get() = prefs.getBoolean(KEY_LINKS, true)
        set(value) = prefs.edit().putBoolean(KEY_LINKS, value).apply()

    /** End of the last quiet period a digest was sent for, so one night gives one digest. */
    var lastDigestFor: Long
        get() = prefs.getLong(KEY_LAST_DIGEST, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_DIGEST, value).apply()

    fun settings(): AlertSettings {
        val level = sensitivity
        val from = quietFrom
        return AlertSettings().copy(
            enabled = enabled,
            minScore = level.minScore,
            maxPerSync = level.maxPerSync,
            quietFrom = from,
            // Equal ends mean "never quiet" to the policy, which is what off is.
            quietUntil = if (quietEnabled) quietUntil else from,
        )
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_SENSITIVITY = "sensitivity"
        const val KEY_ARMED_AT = "armedAt"
        const val KEY_QUIET_ENABLED = "quietEnabled"
        const val KEY_QUIET_FROM = "quietFrom"
        const val KEY_QUIET_UNTIL = "quietUntil"
        const val KEY_DIGEST = "digest"
        const val KEY_STRENGTH = "strength_changes"
        const val KEY_LINKS = "link_alerts"
        const val KEY_LAST_DIGEST = "lastDigestFor"
        const val DEFAULT_FROM = 22 * 60
        const val DEFAULT_UNTIL = 6 * 60 + 30
    }
}
