package io.github.vipemee.hopmap.location

/** BF1: pure decisions about "recording switched off", unit-tested. */
object RecordingPolicy {
    /** Causes written to the diagnostic log with every start and stop. */
    const val CAUSE_BUTTON = "button"
    const val CAUSE_NOTIFICATION = "notification"
    const val CAUSE_AUTO_START = "auto_start"
    const val CAUSE_PERMISSION = "permission_lost"
    const val CAUSE_UNDO = "undo"
    const val CAUSE_REMINDER = "reminder"
    const val CAUSE_ACCOUNT = "account_change"

    /** The banner is shown while recording is off (offSince > 0). */
    fun bannerVisible(sharingActive: Boolean): Boolean = !sharingActive

    /** A reminder is due when recording is off for at least `hours` (0 = reminders disabled). */
    fun reminderDue(sharingActive: Boolean, offSinceMs: Long, nowMs: Long, hours: Int): Boolean =
        !sharingActive && hours > 0 && offSinceMs > 0 && nowMs - offSinceMs >= hours * 3_600_000L

    /** Delay before the first reminder check, from the moment recording was switched off. */
    fun reminderDelayMs(hours: Int): Long = hours * 3_600_000L
}
