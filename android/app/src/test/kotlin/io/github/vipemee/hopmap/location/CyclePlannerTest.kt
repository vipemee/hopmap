package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** OC7: one planner instead of five places, with the same delays. */
class CyclePlannerTest {

    /** What the service did before the planner, written out as it was (AdaptiveInterval.next, RecordingCycle.plannedMs, then the loop). */
    private fun before(f: CyclePlanner.Facts, m: CyclePlanner.Motion): List<Any> {
        val effective = if (f.candidate != null && f.candidate!!.ordinal > f.state.ordinal) f.candidate!! else f.state
        var n = when (effective) { MovementState.VEHICLE -> f.targets.vehicleMs; MovementState.WALKING -> f.targets.walkingMs; MovementState.STOPPED -> f.targets.stoppedMs }
        if (f.state == MovementState.STOPPED && f.displacementSeen && f.displacementCapMs > 0L) n = minOf(n, f.displacementCapMs)
        if (f.coarseRetry == 1 && f.retryMaxMs > 0L) n = minOf(n, f.retryMinMs + ((f.retryMaxMs - f.retryMinMs).coerceAtLeast(0L) * f.random).toLong())
        val p = f.afterTripParams
        val on = p.durationMs > 0L && p.intervalMs > 0L && f.afterTrip.untilMs > f.nowMs && f.afterTrip.untilMs - f.nowMs <= p.durationMs
        if (effective == MovementState.STOPPED && on) {
            val pace = if (p.coarseChecks > 0 && f.afterTrip.coarse >= p.coarseChecks) maxOf(p.intervalMs, p.coarseIntervalMs) else p.intervalMs
            n = minOf(n, maxOf(pace, f.targets.vehicleMs))
        }
        if (f.rideWithoutGps) { if (f.rideMs > 0L) n = minOf(n, f.rideMs) } else if (f.noFix) n = maxOf(n, f.noFixMs)
        f.watchMs?.let { n = minOf(n, it) }
        val normal = n
        // the loop
        var retry = false; var retriesDone = 0; var retryMs = normal
        if (!m.accepted && (m.moved || m.wasRetry)) {
            val done = if (m.wasRetry) m.retriesDone else 0
            if (done < m.retryMax) { retry = true; retriesDone = done + 1; retryMs = minOf(m.retryMs, normal) }
        }
        var follow = false; var followDone = 0
        if (f.state == MovementState.STOPPED && (m.woken || m.wasRetry || m.wasFollowUp) && m.followMax > 0 && m.followMs > 0L) {
            val k = if (m.woken || m.wasRetry) 0 else m.followUpsDone
            if (k < m.followMax && m.followMs < normal) { follow = true; followDone = k + 1 }
        }
        val followPending = follow && !retry
        return listOf(if (followPending) m.followMs else retryMs, retry, retriesDone, followPending, if (followPending) followDone else 0)
    }

    private fun Random.ms(vararg s: Long) = s[nextInt(s.size)] * 1000L

    @Test fun `the same delay as before for every situation`() {
        val r = Random(54)
        val states = MovementState.entries
        val seen = HashSet<String>()
        repeat(300_000) {
            val now = 1_800_000_000_000L
            val f = CyclePlanner.Facts(
                states[r.nextInt(3)], if (r.nextBoolean()) states[r.nextInt(3)] else null,
                when (r.nextInt(3)) { 0 -> AdaptiveInterval.ACCURATE; 1 -> AdaptiveInterval.ECO; else -> AdaptiveInterval.Targets(r.ms(5, 200), r.ms(20, 400), r.ms(30, 1800)) },
                r.nextBoolean(), r.ms(0, 60), r.nextInt(3), r.ms(0, 60), r.ms(0, 30, 90), r.nextDouble(),
                AfterTripWatch.State(if (r.nextBoolean()) now + r.ms(-5, 1, 600, 1200, 5000) else 0L, r.nextInt(5)),
                AfterTripWatch.Params(r.ms(0, 1200), r.ms(0, 90), r.nextInt(4), r.ms(30, 180)), now,
                r.nextBoolean(), r.ms(0, 180), r.nextInt(3) == 0, r.ms(0, 30), if (r.nextInt(3) == 0) r.ms(5, 20, 60) else null,
            )
            val woken = r.nextBoolean()
            val m = CyclePlanner.Motion(
                woken, woken && r.nextBoolean(), r.nextInt(3) == 0, r.nextInt(3) == 0, r.nextBoolean(), r.nextInt(5), r.nextInt(5), r.nextInt(4), r.ms(0, 20, 100),
                r.nextInt(4), r.ms(0, 45, 90),
            )
            val p = CyclePlanner.plan(f, m)
            assertEquals(before(f, m), listOf(p.delayMs, p.retry, p.retriesDone, p.followUp, p.followUpsDone))
            assertEquals(before(f, CyclePlanner.Motion())[0], CyclePlanner.plan(f).delayMs)
            seen += "${p.retry} ${p.followUp}"
        }
        assertEquals(setOf("true false", "false true", "false false"), seen)
    }

    @Test fun `what comes first`() {
        val still = CyclePlanner.Facts(MovementState.STOPPED, noFix = true, noFixMs = 180_000L, watchMs = 20_000L)
        assertEquals("someone watching wins over the no-GPS pace", 20_000L, CyclePlanner.plan(still).delayMs)
        val m = CyclePlanner.Motion(woken = true, moved = true, accepted = false, retryMax = 3, retryMs = 15_000L, followMax = 3, followMs = 90_000L)
        val p = CyclePlanner.plan(CyclePlanner.Facts(MovementState.STOPPED), m)
        assertTrue(p.retry); assertFalse(p.followUp); assertEquals(15_000L, p.delayMs)
    }
}
