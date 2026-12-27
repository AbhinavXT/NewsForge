package com.abhinavxt.newsforge.core.notify

/** The one thing most in the way of alerts arriving, worst first. */
enum class AlertHealth(val line: String, val action: String) {
    BLOCKED("Notifications are blocked, so no alert can reach you.", "Open settings"),
    ALERTS_OFF("All alerts are off, your price and indicator alerts too.", "Turn on"),
    WATCH_OFF("Live watch is off: alerts are checked only about every 15 minutes.", "Turn on"),
    REFUSED("Android refused to start the live watch: alerts are checked only about every 15 minutes.", "Allow"),
    REFUSED_ALLOWED("Android refused to start the live watch this session.", "Try again"),
    BATTERY_LIMITED("Battery optimisation can stop the live watch starting and delay alerts.", "Allow");

    companion object {
        const val SCAN_CHANNEL_BLOCKED = "Scan alerts are blocked in the phone's settings."

        /** Why a scan alert that is on cannot arrive at all; null when it can. */
        fun scanSilence(canPost: Boolean, alertsOn: Boolean, channelBlocked: Boolean): String? =
            of(canPost, alertsOn, watchOn = true, refused = false, batteryExempt = true, sessionActive = false)?.line
                ?: SCAN_CHANNEL_BLOCKED.takeIf { channelBlocked }

        /** Null when nothing is in the way. The live watch is not, for alerts not checked during the session: [live] false. */
        fun of(canPost: Boolean, alertsOn: Boolean, watchOn: Boolean, refused: Boolean, batteryExempt: Boolean, sessionActive: Boolean, live: Boolean = true): AlertHealth? =
            when {
                !canPost -> BLOCKED
                !alertsOn -> ALERTS_OFF
                !live -> null
                !watchOn -> WATCH_OFF
                !batteryExempt -> if (refused) REFUSED else BATTERY_LIMITED
                // Exempt now: an old refusal only matters while the session it cost is still on.
                refused && sessionActive -> REFUSED_ALLOWED
                else -> null
            }
    }
}
