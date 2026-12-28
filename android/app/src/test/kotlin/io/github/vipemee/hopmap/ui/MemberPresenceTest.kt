package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.sync.StatusReport
import io.github.vipemee.hopmap.sync.StatusSentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemberPresenceTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L

    private fun status(
        state: String = "still", reason: String = "still", at: Long = now - 2 * min, nextBy: Long = now + 5 * min,
        checked: Long = now - 2 * min, src: String? = "gps",
    ) = StatusReport.Status(
        1, at, "x", state, if (state == "still") now - 35 * min else 0L, now - 35 * min, 10.0, 5 * min, nextBy, "normal", reason, 0L,
        null, null, null, null, lastCheckTs = checked, lastCheckSrc = src,
    )

    private fun presence(st: StatusReport.Status) = MemberPresence.of(st, StatusSentence.compose(st, now))

    @Test fun stillWithRecentNews() {
        val p = presence(status())!!
        assertEquals(MemberPresence.Kind.STILL, p.kind)
        assertEquals(now - 35 * min, p.stillSinceMs)
        assertEquals(now - 2 * min, p.checkedMs)
    }

    @Test fun nightModeIsStill() = assertEquals(MemberPresence.Kind.STILL, presence(status(reason = "night_quiet"))!!.kind)

    @Test fun lateNewsIsOnlyProbable() = assertEquals(MemberPresence.Kind.PROBABLY_STILL, presence(status(nextBy = now - min))!!.kind)

    @Test fun moving() = assertEquals(MemberPresence.Kind.MOVING, presence(status(state = "walking", reason = "none"))!!.kind)

    @Test fun problemsLateMovingAndUnknownKeepTheOldDisplay() {
        assertNull(presence(status(reason = "location_off")))
        assertNull(presence(status(reason = "no_network")))
        assertNull(presence(status(reason = "last_gasp")))
        assertNull(presence(status(state = "vehicle", reason = "none", nextBy = now - min)))
        assertNull(presence(status(state = "unknown", reason = "none")))
    }

    @Test fun aCoarseCheckStaysCoarseAndAnOlderPhoneGivesNoCheckTime() {
        assertEquals("coarse", presence(status(src = "coarse"))!!.checkSrc)
        val p = presence(status(checked = 0L, src = null))!!
        assertEquals(0L, p.checkedMs)
        assertNull(p.checkSrc)
    }

    @Test fun overTheLimitTheStartTimeIsTold() {
        assertFalse(MemberPresence.asStartTime(now - 60 * min, now, 60 * min))
        assertTrue(MemberPresence.asStartTime(now - 61 * min, now, 60 * min))
    }
}
