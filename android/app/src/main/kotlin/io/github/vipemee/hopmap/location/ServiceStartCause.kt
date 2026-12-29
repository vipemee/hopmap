package io.github.vipemee.hopmap.location

/**
 * N1: why the location foreground service was started, and which notification channel that cause deserves (pure, unit-tested).
 * Android requires a notification while the service runs, so it cannot be removed; but only the owner's own (re)activation of
 * recording should be a visible event. Every other start uses the quiet channel (importance MIN: no sound, no heads-up, no
 * status-bar icon). A channel's importance cannot be raised by the app after creation, hence two channels.
 */
enum class ServiceStartCause(val id: String) {
    /** The owner switched recording on (or granted the permission that switches it on). */
    USER("user"),
    /** The map screen was opened while recording is active and the service was not running. */
    APP_OPEN("app_open"),
    /** The system restarted the service (START_STICKY, null intent) after killing it. */
    SYSTEM_RESTART("system_restart"),
    /** R1: the phone started. */
    BOOT("boot"),
    /** R1: the app was just updated, which ends its process and the service. */
    APP_UPDATED("app_updated"),
    /** R1: the sync alarm found the service not running. */
    ALARM("alarm"),
    /** Anything else not started by the owner. */
    OTHER("other");

    companion object {
        const val CHANNEL_USER = "hopmap_sharing"
        const val CHANNEL_QUIET = "hopmap_sharing_quiet"

        fun fromId(id: String?): ServiceStartCause = values().firstOrNull { it.id == id } ?: OTHER

        /** The cause of a start command: a null intent is the system restarting a sticky service. */
        fun of(hasIntent: Boolean, extra: String?): ServiceStartCause = if (!hasIntent) SYSTEM_RESTART else fromId(extra)

        /** The channel the notification is posted in for this cause. */
        fun channelFor(cause: ServiceStartCause): String = if (cause == USER) CHANNEL_USER else CHANNEL_QUIET
    }
}