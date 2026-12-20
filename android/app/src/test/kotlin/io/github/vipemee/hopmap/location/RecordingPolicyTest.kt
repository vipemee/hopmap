package io.github.vipemee.hopmap.location

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** BF1: the banner and the reminder decisions. */
class RecordingPolicyTest {
    private val h = 3_600_000L

    @Test fun `banner only while recording is off`() {
        assertTrue(RecordingPolicy.bannerVisible(false))
        assertFalse(RecordingPolicy.bannerVisible(true))
    }

    @Test fun `reminder is disabled by 0 hours (default is 2, owner answer bf-q2)`() {
        assertFalse(RecordingPolicy.reminderDue(false, 1_000L, 1_000L + 100 * h, 0))
        assertTrue(RecordingPolicy.reminderDue(false, 1_000L, 1_000L + 2 * h, 2)) // the default
    }

    @Test fun `reminder due after N hours off, not before, not when on`() {
        assertFalse(RecordingPolicy.reminderDue(false, 1_000L, 1_000L + 2 * h - 1, 2))
        assertTrue(RecordingPolicy.reminderDue(false, 1_000L, 1_000L + 2 * h, 2))
        assertFalse(RecordingPolicy.reminderDue(true, 1_000L, 1_000L + 5 * h, 2))
        assertFalse(RecordingPolicy.reminderDue(false, 0L, 5 * h, 2)) // unknown off time: no reminder
    }
}
