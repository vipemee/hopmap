package io.github.vipemee.hopmap.cycle

import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.location.AdaptiveInterval
import io.github.vipemee.hopmap.location.LocationForegroundService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * OC7: the delay before the next check, in seconds, after each check of an invented day. The numbers were taken from the app as it was before
 * the one planner: a number that changes is a change of behaviour. GW4 made one: the alarm comes back after 30 s (it was 180 or 300) from the
 * first position of the drive without GPS on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = HopMapOnMemory::class, instrumentedPackages = [
        "io.github.vipemee.hopmap.location", "io.github.vipemee.hopmap.sync", "io.github.vipemee.hopmap.auth", "io.github.vipemee.hopmap.trace",
        "io.github.vipemee.hopmap.days", "io.github.vipemee.hopmap.store", "io.github.vipemee.hopmap.util", "io.github.vipemee.hopmap.phases",
    ],
    shadows = [FakeFixes::class, FakeSteps::class, FakeMotion::class, FakeMotionSample::class],
)
class PlannerSceneTest {
    private var rig: CycleRig? = null

    @After fun close() { rig?.close() }

    /** A rest, a drive, a short stop, a walk, a garage, a drive without GPS, no position at all, and home again. */
    private fun day() = Scene().go(4, 300, 0f, moving = false).go(5, 60, 12f).go(8, 90, 0f, moving = false).go(6, 60, 1.3f, steps = 100L, stepAgeMs = 0L)
        .go(5, 60, 0f, moving = false, gps = false, acc = 60f, said = null).go(8, 60, 12f, gps = false).go(3, 30, 12f).noFix(5, 60).go(9, 200, 0f, moving = false)

    private fun delays(by: CycleRig.By, s: Scene, prepare: (CycleRig) -> Unit = {}): String {
        val r = CycleRig(by).also { rig = it }
        MvSettings.put(r.app, MvSettings.RETRY_MAX_S, MvSettings.get(r.app, MvSettings.RETRY_MIN_S))
        prepare(r)
        return s.beats.joinToString(" ") { r.beat(it); "${SecureStore.loadLastIntervalMs(r.app) / 1000}" }
    }

    @Test fun `the service`() = assertEquals("60 90 90 90 15 15 15 15 15 15 15 15 90 90 90 90 90 60 60 60 60 60 60 60 60 180 180 180 180 180 30 30 30 30 30 30 15 15 15 60 60 180 180 180 15 90 90 90 90 90 90 900 900", delays(CycleRig.By.SERVICE, day()))
    @Test fun `the alarm`() = assertEquals("60 90 90 90 15 15 15 15 15 15 15 15 90 90 90 90 90 60 60 60 60 60 60 60 60 180 180 180 30 30 30 30 30 30 30 30 15 15 15 15 15 180 180 180 15 90 90 90 90 90 90 900 900", delays(CycleRig.By.ALARM, day()))
    @Test fun `the service, eco`() = assertEquals("300 120 120 120 120 120 120 120 120 120 120 120 120 120 120 120 120 300 300 300 300 300 300 300 300 300 300 300 300 300 30 30 30 30 30 30 120 120 120 60 300 300 300 300 120 120 120 120 120 120 120 3600 3600", delays(CycleRig.By.SERVICE, day()) { SecureStore.saveIntervalTargets(it.app, AdaptiveInterval.ECO) })
    @Test fun `the alarm, eco`() = assertEquals("300 120 120 120 120 120 120 120 120 120 120 120 120 120 120 120 120 300 300 300 300 300 300 300 300 300 300 300 30 30 30 30 30 30 30 30 120 120 120 60 120 180 180 180 120 120 120 120 120 120 120 3600 3600", delays(CycleRig.By.ALARM, day()) { SecureStore.saveIntervalTargets(it.app, AdaptiveInterval.ECO) })

    /** A still phone whose sensor noticed a movement: quick checks when it is still in place, retries when no good position comes. */
    private fun woken(good: Boolean): String {
        val r = CycleRig(CycleRig.By.SERVICE).also { rig = it }
        val start = Scene().go(40, 300, 0f, moving = false)
        for (b in start.beats) r.beat(b)
        MvSettings.put(r.app, MvSettings.RETRY_MAX_S, MvSettings.get(r.app, MvSettings.RETRY_MIN_S))
        val out = ArrayList<Long>()
        var t = start.beats.last().t
        for (k in 0..8) {
            t += 100_000L
            val b = Beat(t, if (good) listOf(Shot(t, start.beats.last().shots[0].lat, 20.0, 5f, "gps", 0f)) else listOf(Shot(t, 10.0, 20.0, 900f, "network")), false, 0L)
            if (k > 0) { r.beat(b); out += SecureStore.loadLastIntervalMs(r.app) / 1000; continue }
            val cycles = LocationForegroundService.cycles
            val ticket = cycles.ticket()
            Sensors.set(b); CycleRig.clock(t)
            r.motion()
            check(runBlocking { cycles.answered(ticket, 20_000L) })
            runBlocking { cycles.idle(20_000L) }
            out += SecureStore.loadLastIntervalMs(r.app) / 1000
        }
        return out.joinToString(" ")
    }

    @Test fun `after a movement, the phone still in place`() = assertEquals("90 90 90 900 900 900 900 900 900", woken(true))
    @Test fun `after a movement, no good position`() = assertEquals("45 45 45 90 90 90 900 900 900", woken(false))
}
