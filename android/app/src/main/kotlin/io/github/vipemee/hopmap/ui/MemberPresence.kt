package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.sync.CheckSource
import io.github.vipemee.hopmap.sync.StatusReport
import io.github.vipemee.hopmap.sync.StatusSentence

/**
 * SB: what the map says first about a group member: that their phone keeps reporting, not how old its last position is (a phone
 * that does not move keeps one position for hours). Which case applies is decided by [StatusSentence.compose] and its late rule,
 * so stillness is only what their phone said, never guessed from silence. Null = keep the age of the position and the warnings
 * as they are (a reported problem, a late moving phone, an unknown movement, a phone that sends no status). Pure, unit-tested.
 */
object MemberPresence {

    enum class Kind { STILL, PROBABLY_STILL, MOVING }

    class Presence(
        val kind: Kind,
        /** Still since then (their clock). */
        val stillSinceMs: Long,
        /** The last check of their phone, 0 when it does not say (then the time of its last news is shown). */
        val checkedMs: Long,
        /** What that check got: [CheckSource], or null. */
        val checkSrc: String?,
    )

    fun of(st: StatusReport.Status, sentence: StatusSentence.Sentence): Presence? {
        val kind = when (sentence.key) {
            "status_here_still", "status_here_still_nosrc", "status_night_quiet" -> Kind.STILL
            "status_probably_still" -> Kind.PROBABLY_STILL
            "status_moving" -> if (st.state == "walking" || st.state == "vehicle") Kind.MOVING else return null
            else -> return null
        }
        return Presence(kind, st.stillSince.takeIf { it > 0L } ?: st.at, st.lastCheckTs, st.lastCheckSrc.takeIf { st.lastCheckTs > 0L })
    }

    /** A long stillness is told by its start ("since 14:05"), a short one by its length ("for 35 min"). */
    fun asStartTime(stillSinceMs: Long, nowMs: Long, longestDurationMs: Long): Boolean = nowMs - stillSinceMs > longestDurationMs
}
