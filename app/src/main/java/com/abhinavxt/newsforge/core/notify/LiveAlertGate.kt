package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.mute.MuteRules

/** Whether a set-up, pre-open or Board notification may ring. The Desk log is written either way. */
object LiveAlertGate {

    /** False with Alerts off or during quiet hours. */
    fun open(settings: AlertSettings, nowMillis: Long): Boolean =
        settings.enabled && !NotificationPolicy.isQuiet(nowMillis, settings)

    /** False for a company set to Silent, or muted by name or by a word in [title]. */
    fun hears(symbol: String, title: String, mutes: List<MuteRule>, levels: Map<String, CompanyAlertLevel>): Boolean =
        levels[symbol] != CompanyAlertLevel.SILENT && !MuteRules.isMuted("", title, listOf(symbol), mutes)
}
