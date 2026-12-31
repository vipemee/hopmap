package io.github.vipemee.hopmap.ui

import android.content.Context
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.group.MeetingSync
import io.github.vipemee.hopmap.sync.CheckSource
import io.github.vipemee.hopmap.sync.StatusReport
import io.github.vipemee.hopmap.sync.StatusSentence
import org.json.JSONObject
import java.util.Locale

/** What is said of a member and of the age of a position: the same words on the map and on the direction screen. */
class MemberWords(private val context: Context) {

    /** ST1: the sentence of a group member from the `hopmap_status` of its position (the same rule as the viewer), or null when it has none. */
    fun memberSentence(p: JSONObject?): StatusSentence.Sentence? {
        val o = p?.optJSONObject("hopmap_status") ?: return null
        val st = StatusReport.fromJson(o.toString()) ?: return null
        return StatusSentence.compose(st, System.currentTimeMillis(), providerHint = p.optString("provider", "").ifEmpty { null })
    }

    /** SB: "Here, still for 35 min · checked 2 min ago" for a member at this moment, or null (see [MemberPresence]). */
    fun presenceLine(f: JSONObject): Pair<MemberPresence.Kind, String>? {
        val p = f.optJSONObject("properties") ?: return null
        val st = p.optJSONObject("hopmap_status")?.let { StatusReport.fromJson(it.toString()) } ?: return null
        val sentence = memberSentence(p) ?: return null
        val presence = MemberPresence.of(st, sentence) ?: return null
        val now = System.currentTimeMillis()
        val news = lastSeenLabel(RefreshWait.snapshot(f).stamp)
        val line = when (presence.kind) {
            MemberPresence.Kind.MOVING -> context.getString(R.string.presence_moving, lastSeenLabel(RefreshWait.snapshot(f).placeAt) ?: return null) // FB2: when it was measured, not when it was sent
            MemberPresence.Kind.PROBABLY_STILL -> context.getString(R.string.presence_probably_still, news ?: return null)
            MemberPresence.Kind.STILL -> {
                val since = presence.stillSinceMs
                val longest = (MvSettings.get(context, MvSettings.STILL_SINCE_MIN) * 60_000f).toLong()
                val asTime = MemberPresence.asStartTime(since, now, longest)
                val still = if (!asTime) {
                    val ms = (now - since).coerceAtLeast(0L)
                    if (ms >= 60_000L) context.getString(R.string.dur_min, ms / 60_000L) else context.getString(R.string.dur_sec, ms / 1000L)
                } else {
                    val zone = java.time.ZoneId.systemDefault()
                    fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
                    if (day(since) == day(now)) formatClock(since) else formatLocalMs(since)
                }
                val checked = lastSeenLabel(presence.checkedMs)
                if (checked != null) context.getString(if (asTime) R.string.presence_still_since else R.string.presence_still_for, still, checked)
                else context.getString(if (asTime) R.string.presence_still_since_news else R.string.presence_still_for_news, still, news ?: return null)
            }
        }
        // A check that did not get a GPS position is never passed off as one.
        return presence.kind to line + when (presence.checkSrc) {
            CheckSource.COARSE -> " " + context.getString(R.string.presence_check_coarse)
            CheckSource.NONE -> " " + context.getString(R.string.presence_check_none)
            else -> ""
        }
    }

    /** The word values of a status sentence are contract values: translated only here, for display. */
    private fun statusWord(v: String): String = when (v) {
        "network" -> context.getString(R.string.src_network)
        "fused" -> context.getString(R.string.src_fused)
        "approximate" -> context.getString(R.string.src_approximate)
        "still" -> context.getString(R.string.state_still)
        "moving" -> context.getString(R.string.state_moving)
        else -> v
    }

    fun formatClock(ms: Long): String =
        java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(ms))

    fun renderSentence(s: StatusSentence.Sentence): String {
        val id = context.resources.getIdentifier(s.key, "string", context.packageName)
        if (id == 0) return ""
        val args = s.args.map {
            when (it) {
                is StatusSentence.Arg.Time -> formatClock(it.ms)
                is StatusSentence.Arg.Duration ->
                    if (it.ms >= 60_000L) context.getString(R.string.dur_min, it.ms / 60_000L) else context.getString(R.string.dur_sec, it.ms / 1000L)
                is StatusSentence.Arg.Num -> it.n.toInt()
                is StatusSentence.Arg.Text -> statusWord(it.s)
            }
        }
        return context.getString(id, *args.toTypedArray())
    }

    /** GT5: "Proposed by Bob at 14:05, until 17:05 · Family". */
    fun meetingLine(s: MeetingSync.Shown): String {
        val from = formatClock(s.meeting.at)
        val until = formatClock(s.meeting.until)
        return if (s.own) context.getString(R.string.meet_by_you, from, until, s.group.name) else context.getString(R.string.meet_by, s.name, from, until, s.group.name)
    }

    /** Human-readable age of a point ("5 min ago") from its displayed-datetime epoch ms; null when unknown. */
    fun lastSeenLabel(tsMs: Long): String? {
        if (tsMs <= 0) return null
        val ageS = ((System.currentTimeMillis() - tsMs) / 1000).coerceAtLeast(0)
        return when {
            ageS < 60 -> context.getString(R.string.last_seen_seconds_ago, ageS)
            ageS < 3600 -> context.getString(R.string.last_seen_min_ago, ageS / 60)
            ageS < 86400 -> context.getString(R.string.last_seen_hour_ago, ageS / 3600)
            else -> context.getString(R.string.last_seen_day_ago, ageS / 86400)
        }
    }

    /** UI-A3b: an epoch-ms time in the local format. */
    fun formatLocalMs(ms: Long): String =
        java.text.SimpleDateFormat(context.getString(R.string.fmt_date_time), Locale.getDefault()).apply { timeZone = java.util.TimeZone.getDefault() }.format(java.util.Date(ms))
}
