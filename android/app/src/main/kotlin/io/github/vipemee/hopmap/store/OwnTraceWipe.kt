package io.github.vipemee.hopmap.store

/**
 * CR-B2: what "Delete all my trace" removes on the phone. One list, so a new table or stored value that holds the owner's
 * positions is added here and covered by the test. Pure.
 */
object OwnTraceWipe {
    /** Tables of the trace database that hold own positions (trace, summaries, steps, places, parking, upload queue). */
    val TABLES = listOf("trace", "days", "daysteps", "places", "parking", "pending")

    /**
     * Preference keys that hold own coordinates: the cached last position, the point held back by thinning (F4-3), the
     * acceptance gate (last accepted fix, F2) and implied-speed (F11) windows, the last status written (its fix), the days
     * to rebuild on the server.
     */
    val PREF_KEYS = listOf(
        "own_last_position_json", "trace_thin_state", "acceptance_state", "good_fix_window", "last_status_json", "hist_rebuild_pending",
        "still_state", // R2: the place the phone lies still at
        "nongps_ride", // GW4: the last non-GPS position of a possible drive
        "vehicle_walks", // VE3: times only, but they describe the trace that goes
    )
}
