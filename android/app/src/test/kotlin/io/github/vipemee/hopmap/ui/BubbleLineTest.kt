package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.sync.StatusReport
import io.github.vipemee.hopmap.sync.StatusSentence
import io.github.vipemee.hopmap.ui.MemberPresence.Kind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SB with FB2: the bubble of a member as a whole, from the status their phone sends to the last line. */
class BubbleLineTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L

    /** The kind of text for a status written 10 s ago, or [lateBy] past its announced time. */
    private fun kind(state: String, reason: String = "none", lateBy: Long = 0L): Kind? {
        val at = now - 10_000L
        val st = StatusReport.Status(
            1, at, "x", state, if (state == "still") now - 35 * min else 0L, now - 35 * min, 10.0, 5 * min, if (lateBy > 0) now - lateBy else now + 5 * min,
            "normal", reason, 0L, null, null, null, null, lastCheckTs = at, lastCheckSrc = "gps",
        )
        return MemberPresence.of(st, StatusSentence.compose(st, now))?.kind
    }

    private val recent = RefreshWait.Snapshot(now - 10_000L, 1.0, 2.0, null, placeAt = now - 12_000L)
    private val oldPlace = recent.copy(placeAt = now - 12 * min, checkAt = now - 12_000L) // checked just now (R3: without that, the bubble waits)
    private val before = RefreshWait.Snapshot(now - 20 * min, 1.0, 2.0, null)

    private fun fresh(s: RefreshWait.Snapshot) = RefreshWait(now, s, true, true, 60_000L, 330_000L)
    private fun answered(s: RefreshWait.Snapshot) = RefreshWait(now - min, before, true, true, 60_000L, 330_000L).also { it.update(s, true, now) }

    @Test fun `still, the old place is normal and nothing repeats the last check`() {
        val still = kind("still", "still")
        assertEquals(Kind.STILL, still)
        assertEquals(BubbleLine.NONE, BubbleLine.of(fresh(oldPlace), still, now))
        assertEquals(BubbleLine.ANSWERED, BubbleLine.of(answered(oldPlace), still, now))
    }

    @Test fun `late and still, the same`() {
        val late = kind("still", "still", lateBy = min)
        assertEquals(Kind.PROBABLY_STILL, late)
        assertEquals(BubbleLine.NONE, BubbleLine.of(fresh(oldPlace), late, now))
        assertEquals(BubbleLine.ANSWERED, BubbleLine.of(answered(oldPlace), late, now))
    }

    @Test fun `moving, news without a newer place is said, a recent place needs no line`() {
        val moving = kind("vehicle")
        assertEquals(Kind.MOVING, moving)
        assertEquals(BubbleLine.NO_NEWER_PLACE, BubbleLine.of(fresh(oldPlace), moving, now))
        assertEquals(BubbleLine.NO_NEWER_PLACE, BubbleLine.of(answered(oldPlace), moving, now))
        assertEquals(BubbleLine.NONE, BubbleLine.of(fresh(recent), moving, now))
        assertEquals(BubbleLine.ANSWERED, BubbleLine.of(answered(recent), moving, now))
    }

    @Test fun `a problem, a late moving phone and an older version keep the old lines`() {
        for (k in listOf(kind("still", "location_off"), kind("vehicle", lateBy = min), null)) {
            assertNull(k)
            assertEquals(BubbleLine.JUST_SENT, BubbleLine.of(fresh(recent), k, now))
            assertEquals(BubbleLine.NEWS_AT, BubbleLine.of(answered(recent), k, now))
            assertEquals(BubbleLine.NO_NEWER_PLACE, BubbleLine.of(fresh(oldPlace), k, now))
            assertEquals(BubbleLine.NO_NEWER_PLACE, BubbleLine.of(answered(oldPlace), k, now))
        }
    }

    @Test fun `just sent is no longer said once the bubble has been open for a while`() {
        val w = fresh(recent)
        assertEquals(BubbleLine.JUST_SENT, BubbleLine.of(w, null, now + 40_000L))
        assertEquals(BubbleLine.NONE, BubbleLine.of(w, null, now + 2 * min))
    }

    @Test fun `waiting, refusals and no answer`() {
        fun w(watch: String? = null, ask: Boolean = true) = RefreshWait(now, before.copy(watch = watch), true, ask, 60_000L, 330_000L)
        for (k in listOf(Kind.STILL, Kind.MOVING, null)) {
            assertEquals(BubbleLine.WAITING, BubbleLine.of(w(), k, now))
            assertEquals(BubbleLine.REFUSED, BubbleLine.of(w("refused"), k, now))
            assertEquals(BubbleLine.NOT_ASKED, BubbleLine.of(w(ask = false), k, now))
        }
        val gone = w().also { it.expire(now + 330_000L) }
        assertEquals(BubbleLine.NO_ANSWER_YET, BubbleLine.of(gone, Kind.PROBABLY_STILL, now + 330_000L))
        assertEquals(BubbleLine.NO_ANSWER, BubbleLine.of(gone, null, now + 330_000L))
    }

    @Test fun `a heartbeat of an older version keeps the time of the place`() {
        val f = JSONObject("""{"geometry":{"coordinates":[2.0,1.0]},"properties":{"timestamp":"2027-01-15T08:00:00.000Z","last_fix_ts":"2027-01-15T08:00:00.000Z","replaced_timestamp":"2027-01-15T08:10:00.000Z"}}""")
        val s = RefreshWait.snapshot(f)
        assertEquals(10 * min, s.stamp - s.placeAt)
    }
}
