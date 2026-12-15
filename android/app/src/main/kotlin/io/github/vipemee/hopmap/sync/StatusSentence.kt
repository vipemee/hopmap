package io.github.vipemee.hopmap.sync

/**
 * F10-4: which sentence to show for a status, and with which values (pure, unit-tested). The texts are
 * PROPOSALS (owner decision q3 pending) and live in strings.xml under the keys below; the desktop viewer
 * implements the same rules (docs/STATUS-REPORT.md section 5). Never claims more certainty than the data gives.
 *
 * Argument order per key (positional, as in strings.xml):
 * - `status_here_still`: since (time), checked (time), source (text: GPS, network, fused); `status_here_still_nosrc`: since, checked;
 *   `status_night_quiet`: since, checked; `status_probably_still` (late): since, last check; `status_probably_moving` (own phone, late): last check
 * - `status_moving`: ago (duration)
 * - `status_overdue`: at (time), every (duration), last state (text)
 * - `status_location_off`, `status_permission_missing`, `status_recording_disabled`, `status_battery_saver`,
 *   `status_no_network`, `status_no_gps_fix`, `status_upload_failing`, `status_upload_failing_corrupt`, `status_upload_failing_refused`: since (time)
 * - `status_last_gasp_battery_low`: at (time), percent (number); the other `status_last_gasp_*`: at (time)
 * - `status_own_moving`: seconds (number, 1 or more); `status_own_moving_now`: no argument
 * - `status_unknown_old_phone`: at (time)
 */
object StatusSentence {

    sealed class Arg {
        class Time(val ms: Long) : Arg()
        class Duration(val ms: Long) : Arg()
        class Num(val n: Long) : Arg()
        class Text(val s: String) : Arg()
    }

    class Sentence(val key: String, val args: List<Arg>, val kind: Kind)

    /** Visible difference between "as announced", "overdue" and "reported problem". */
    enum class Kind { ANNOUNCED, OVERDUE, PROBLEM }

    private val PROBLEMS = setOf(
        StatusReport.LOCATION_OFF, StatusReport.PERMISSION_MISSING, StatusReport.RECORDING_DISABLED,
        StatusReport.BATTERY_SAVER, StatusReport.NO_GPS_FIX, StatusReport.NO_NETWORK, StatusReport.UPLOAD_FAILING, StatusReport.LAST_GASP,
    )

    /**
     * [own] = the phone's own screen (it knows its next check, [nextCheckMs], and is never "overdue").
     * [lastNewsMs] = when the reader last got any news (the status `at`, or a newer position).
     */
    fun compose(st: StatusReport.Status, nowMs: Long, own: Boolean = false, nextCheckMs: Long = 0L, checkedMs: Long = 0L, providerHint: String? = null): Sentence {
        val since = if (st.reasonSince > 0L) st.reasonSince else st.at
        if (st.reason in PROBLEMS) {
            return when (st.reason) {
                StatusReport.LAST_GASP -> {
                    val g = st.gasp ?: "shutdown"
                    val pct = st.battery?.pct
                    if (g == "battery_low" && pct != null) Sentence("status_last_gasp_battery_low", listOf(Arg.Time(st.at), Arg.Num(pct.toLong())), Kind.PROBLEM)
                    else if (g == "battery_low") Sentence("status_last_gasp_battery_low_nopct", listOf(Arg.Time(st.at)), Kind.PROBLEM)
                    else Sentence("status_last_gasp_$g", listOf(Arg.Time(st.at)), Kind.PROBLEM)
                }
                // B1-5: upload_failing has a refined wording when the status names the cause (detail corrupt or refused).
                StatusReport.UPLOAD_FAILING -> Sentence(
                    "status_upload_failing" + (st.detail?.takeIf { it == "corrupt" || it == "refused" }?.let { "_$it" } ?: ""),
                    listOf(Arg.Time(since)), Kind.PROBLEM,
                )
                else -> Sentence("status_${st.reason}", listOf(Arg.Time(since)), Kind.PROBLEM)
            }
        }
        // ST1-3: late = past the announced time of the next news (the reader) or of the next check plus the contract slack (own phone).
        // ST2: the real last check when the status carries it (never the write time of the status); an older phone keeps the old rule.
        val checked = if (st.lastCheckTs > 0L) st.lastCheckTs else if (own && checkedMs > 0L) checkedMs else st.at
        val late = if (own) nextCheckMs > 0L && nowMs > nextCheckMs + (st.nextNewsBy - st.at - st.declaredMs).coerceAtLeast(0L) else nowMs > st.nextNewsBy
        if (late) {
            val still = st.stillSince.takeIf { it > 0L } ?: st.at
            return when {
                st.state == "still" -> Sentence("status_probably_still", listOf(Arg.Time(still), Arg.Time(checked)), Kind.OVERDUE)
                own -> Sentence("status_probably_moving", listOf(Arg.Time(checked)), Kind.OVERDUE)
                else -> Sentence("status_overdue", listOf(Arg.Time(st.at), Arg.Duration(st.declaredMs), Arg.Text(st.state)), Kind.OVERDUE)
            }
        }
        if (st.state == "still") {
            val still = st.stillSince.takeIf { it > 0L } ?: st.at
            if (st.reason == StatusReport.NIGHT_QUIET) return Sentence("status_night_quiet", listOf(Arg.Time(still), Arg.Time(checked)), Kind.ANNOUNCED)
            val src = checkLabel(st.lastCheckSrc) ?: if (st.lastCheckSrc != null) null else sourceLabel(st.lastFixSrc ?: providerHint)
            return if (src == null) Sentence("status_here_still_nosrc", listOf(Arg.Time(still), Arg.Time(checked)), Kind.ANNOUNCED)
            else Sentence("status_here_still", listOf(Arg.Time(still), Arg.Time(checked), Arg.Text(src)), Kind.ANNOUNCED)
        }
        if (own) {
            if (nextCheckMs - nowMs < 1_000L) return Sentence("status_own_moving_now", emptyList(), Kind.ANNOUNCED)
            return Sentence("status_own_moving", listOf(Arg.Num(((nextCheckMs - nowMs) + 999L) / 1000L)), Kind.ANNOUNCED)
        }
        return Sentence("status_moving", listOf(Arg.Duration((nowMs - st.at).coerceAtLeast(0L))), Kind.ANNOUNCED)
    }

    /** The words for the position source, or null when it is unknown (the sentence then has no source). */
    fun sourceLabel(provider: String?): String? = when (provider?.lowercase()) {
        null, "" -> null
        "gps" -> "GPS"
        "network" -> "network"
        "fused" -> "fused"
        else -> null
    }

    /** ST2: the words for what the last check got; a coarse check is never called GPS; `none` (no fix) and an unknown value give no source. */
    fun checkLabel(src: String?): String? = when (src) { CheckSource.GPS -> "GPS"; CheckSource.COARSE -> "approximate"; else -> null }

    /** ST1-2: the marker carries a warning badge for a problem reason or a late status, never for a normal one. */
    fun needsBadge(s: Sentence): Boolean = s.kind != Kind.ANNOUNCED

    /** A phone that announces nothing (older version): the reader falls back to "last seen". */
    fun unknownOldPhone(lastSeenMs: Long) = Sentence("status_unknown_old_phone", listOf(Arg.Time(lastSeenMs)), Kind.ANNOUNCED)

}
