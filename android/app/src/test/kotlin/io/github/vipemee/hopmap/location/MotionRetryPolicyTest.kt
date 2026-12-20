package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** BF2: quick retry after a motion-triggered cycle without an acceptable fix. Synthetic numbers (stopped interval 1800 s). */
class MotionRetryPolicyTest {
    private val normal = 1_800_000L
    private val delay = 45_000L

    private fun d(woken: Boolean, wasRetry: Boolean, accepted: Boolean, done: Int, max: Int = 3) =
        MotionRetryPolicy.decide(woken, wasRetry, accepted, done, max, delay, normal)

    @Test fun `BF2-2 motion then coarse fix retries in 45 s, not 30 minutes`() {
        val r = d(woken = true, wasRetry = false, accepted = false, done = 0)
        assertTrue(r.retry)
        assertEquals(delay, r.intervalMs)
        assertEquals(1, r.retriesDone)
    }

    @Test fun `replay of the 2026-12-17 drive - two coarse triggers, then a GPS fix on the retry`() {
        // 07:59:46 motion trigger, coarse: retry 1
        var r = d(true, false, false, 0)
        assertTrue(r.retry)
        // retry 1 got a good GPS fix: back to the normal rhythm, series reset
        r = d(false, true, true, r.retriesDone)
        assertFalse(r.retry); assertEquals(normal, r.intervalMs); assertEquals(0, r.retriesDone)
    }

    @Test fun `the retries are capped so a phone moved on a desk cannot drain the battery`() {
        var r = d(true, false, false, 0)
        val seen = ArrayList<Int>()
        while (r.retry) { seen.add(r.retriesDone); r = d(false, true, false, r.retriesDone) }
        assertEquals(listOf(1, 2, 3), seen)
        assertEquals(normal, r.intervalMs)
        assertEquals(0, r.retriesDone)
    }

    @Test fun `a new motion trigger starts a new series`() {
        val r = d(woken = true, wasRetry = false, accepted = false, done = 3)
        assertTrue(r.retry); assertEquals(1, r.retriesDone)
    }

    @Test fun `an ordinary timer cycle without a fix keeps the normal interval`() {
        val r = d(woken = false, wasRetry = false, accepted = false, done = 0)
        assertFalse(r.retry); assertEquals(normal, r.intervalMs)
    }

    @Test fun `an accepted fix never retries and the delay never exceeds the normal interval`() {
        assertFalse(d(true, false, true, 0).retry)
        val r = MotionRetryPolicy.decide(true, false, false, 0, 3, 10_000_000L, 20_000L)
        assertEquals(20_000L, r.intervalMs)
    }

    @Test fun `zero retries configured disables the feature`() {
        assertFalse(d(true, false, false, 0, max = 0).retry)
    }
}
