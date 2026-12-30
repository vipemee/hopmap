package io.github.vipemee.hopmap.cycle

import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.location.LocationForegroundService
import io.github.vipemee.hopmap.location.RecordingCycle
import io.github.vipemee.hopmap.store.TraceStore
import io.github.vipemee.hopmap.sync.CheckSource
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Invented journeys: a straight line in the middle of an ocean, made of (seconds, speed) steps. */
class Scene(startMs: Long = T0) {
    val beats = ArrayList<Beat>()
    private var t = startMs
    private var lat = 10.0

    /** [n] checks, one every [everyS] seconds, at [mps] m/s; [gps] false = the phone only has a precise fused position. */
    fun go(
        n: Int, everyS: Int, mps: Float, steps: Long? = 0L, moving: Boolean = true, gps: Boolean = true, acc: Float = 5f, extra: Boolean = true,
        said: Float? = mps, stepAgeMs: Long? = null,
    ): Scene {
        repeat(n) {
            t += everyS * 1000L
            lat += mps * everyS / 111_195.0
            val provider = if (gps) "gps" else "fused"
            val shots = (0..if (extra) 2 else 0).map { k -> Shot(t + k * 12_000L, lat + k * 12 * mps / 111_195.0, 20.0, acc, provider, said) }
            beats += Beat(t, shots, moving, steps, stepAgeMs)
        }
        return this
    }

    fun noFix(n: Int, everyS: Int, moving: Boolean = true): Scene {
        repeat(n) { t += everyS * 1000L; beats += Beat(t, emptyList(), moving, 0L) }
        return this
    }

    companion object { const val T0 = 1_800_000_000_000L }
}

/**
 * OC1: what the service and the alarm do with the same journeys, check by check. The expected lines were taken from the app as it was before
 * the shared cycle; a change of a line is a change of behaviour and is explained in the commit that makes it.
 * Since OC2 the alarm differs from the service only in the continuous GPS and in the next check after a cycle without any position.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = HopMapOnMemory::class, instrumentedPackages = [
        "io.github.vipemee.hopmap.location", "io.github.vipemee.hopmap.sync", "io.github.vipemee.hopmap.auth", "io.github.vipemee.hopmap.trace",
        "io.github.vipemee.hopmap.days", "io.github.vipemee.hopmap.store", "io.github.vipemee.hopmap.util", "io.github.vipemee.hopmap.phases",
    ],
    shadows = [FakeFixes::class, FakeSteps::class, FakeMotion::class, FakeMotionSample::class],
)
class CycleSceneTest {
    private var rig: CycleRig? = null

    @After fun close() { rig?.close() }

    /** Equal lines in a row are written once with their number; then the stored points and the parkings. */
    private fun run(by: CycleRig.By, s: Scene): String {
        val r = CycleRig(by).also { rig = it }
        val out = ArrayList<Pair<String, Int>>()
        for (b in s.beats) {
            val l = r.beat(b)
            if (out.lastOrNull()?.first == l) out[out.size - 1] = l to out.last().second + 1 else out += l to 1
        }
        val stored = r.rows(TraceStore.KIND_FILTERED, 0L, Long.MAX_VALUE).groupingBy { it.getJSONObject("properties").optString("movement") }.eachCount().toSortedMap()
        return (out.map { "${it.second}x ${it.first}" } + "stored $stored").joinToString("\n")
    }

    private fun driveThenWalk() = Scene().go(4, 300, 0f, moving = false).go(8, 60, 12f).go(3, 60, 0f, moving = false).go(8, 60, 1.3f, steps = 100L, stepAgeMs = 0L)

    /** The drive of 2026-12-30: on foot, then in a car, and the phone only has precise fused positions. */
    private fun driveWithoutGps() = Scene().go(4, 300, 0f, moving = false).go(6, 60, 1.3f, steps = 100L, stepAgeMs = 0L).go(10, 60, 12f, gps = false).go(4, 30, 12f)

    private fun parkedWithoutFix() = Scene().go(2, 300, 0f, moving = false).go(6, 60, 12f).noFix(6, 60, moving = false)

    @Test fun `service, a drive then a walk`() = assertEquals(
        """
        1x walking>stopped ok walking gps=off
        3x stopped ok stopped gps=off
        1x vehicle ok vehicle gps=on
        1x vehicle ok vehicle gps=off
        1x vehicle ok vehicle gps=on
        1x vehicle ok vehicle gps=off
        1x vehicle ok vehicle gps=on
        1x vehicle ok vehicle gps=off
        1x vehicle ok vehicle gps=on
        4x vehicle ok vehicle gps=off
        1x vehicle>walking ok vehicle gps=on
        7x walking ok walking gps=off
        stored {stopped=3, vehicle=11, walking=8}
        """.trimIndent(),
        run(CycleRig.By.SERVICE, driveThenWalk()),
    )

    @Test fun `alarm, a drive then a walk`() = assertEquals(
        """
        1x walking>stopped ok walking gps=off
        3x stopped ok stopped gps=off
        11x vehicle ok vehicle gps=off
        1x vehicle>walking ok vehicle gps=off
        7x walking ok walking gps=off
        stored {stopped=3, vehicle=11, walking=8}
        """.trimIndent(),
        run(CycleRig.By.ALARM, driveThenWalk()),
    )

    @Test fun `service, a drive without GPS`() = assertEquals(
        """
        1x walking>stopped ok walking gps=off
        3x stopped ok stopped gps=off
        6x walking ok walking gps=off
        2x walking>stopped non_gps_moving walking gps=off
        1x walking>stopped non_gps_moving unknown gps=on
        1x walking>stopped non_gps_moving unknown gps=off
        1x walking>stopped non_gps_moving unknown gps=on
        1x walking>stopped non_gps_moving unknown gps=off
        1x walking>stopped non_gps_moving unknown gps=on
        1x walking>stopped non_gps_moving unknown gps=off
        1x walking>stopped non_gps_moving unknown gps=on
        1x walking>stopped non_gps_moving unknown gps=off
        3x vehicle ok vehicle gps=on
        1x vehicle ok vehicle gps=off
        stored {stopped=3, vehicle=5, walking=8}
        """.trimIndent(),
        run(CycleRig.By.SERVICE, driveWithoutGps()),
    )

    @Test fun `alarm, a drive without GPS`() = assertEquals(
        """
        1x walking>stopped ok walking gps=off
        3x stopped ok stopped gps=off
        6x walking ok walking gps=off
        2x walking>stopped non_gps_moving walking gps=off
        8x walking>stopped non_gps_moving unknown gps=off
        4x vehicle ok vehicle gps=off
        stored {stopped=3, vehicle=5, walking=8}
        """.trimIndent(),
        run(CycleRig.By.ALARM, driveWithoutGps()),
    )

    @Test fun `service, parked with no position at all`() = assertEquals(
        """
        1x walking>stopped ok walking gps=off
        1x stopped ok stopped gps=off
        1x vehicle ok vehicle gps=on
        1x vehicle ok vehicle gps=off
        1x vehicle ok vehicle gps=on
        1x vehicle ok vehicle gps=off
        1x vehicle ok vehicle gps=on
        7x vehicle ok vehicle gps=off
        stored {stopped=1, vehicle=7, walking=1}
        """.trimIndent(),
        run(CycleRig.By.SERVICE, parkedWithoutFix()),
    )

    @Test fun `alarm, parked with no position at all`() = assertEquals(
        """
        1x walking>stopped ok walking gps=off
        1x stopped ok stopped gps=off
        12x vehicle ok vehicle gps=off
        stored {stopped=1, vehicle=7, walking=1}
        """.trimIndent(),
        run(CycleRig.By.ALARM, parkedWithoutFix()),
    )

    /** The car is parked in a garage, only non-GPS positions come and the phone lies still. The alarm used not to look at the accelerometer. */
    private fun parkedWithoutGps() = Scene().go(2, 300, 0f, moving = false).go(6, 60, 12f).go(6, 60, 0f, moving = false, gps = false, acc = 60f, said = null)

    @Test fun `alarm, a still phone without GPS is no longer in a vehicle`() = assertEquals(
        """
        1x walking>stopped ok walking gps=off
        1x stopped ok stopped gps=off
        6x vehicle ok vehicle gps=off
        2x vehicle non_gps_moving vehicle gps=off
        4x stopped non_gps_moving unknown gps=off
        stored {stopped=1, vehicle=7, walking=1}
        """.trimIndent(),
        run(CycleRig.By.ALARM, parkedWithoutGps()),
    )

    @Test fun `the alarm leaves what the service leaves for the next check`() {
        val r = CycleRig(CycleRig.By.ALARM).also { rig = it }
        r.beat(Beat(Scene.T0, emptyList(), steps = 0L))
        assertEquals(1, SecureStore.loadCoarseRetry(r.app)) // one retry soon
        assertEquals(1L, SecureStore.loadNoFix(r.app)[0]) // counted for the no-GPS mode
        assertEquals(CheckSource.NONE, SecureStore.loadLastCheckSrc(r.app))
    }

    /** The service planned a check 15 s after the last one but sleeps: the alarm that comes 40 s after that check must run it (C2). */
    @Test fun `the alarm takes over a late service, a second delivery does nothing`() {
        val r = CycleRig(CycleRig.By.SERVICE).also { rig = it }
        val beats = Scene().go(1, 300, 0f, moving = false).go(3, 60, 12f).beats
        for (b in beats) r.beat(b)
        MvSettings.put(r.app, MvSettings.SERVICE_WAKE_S, 0f) // the loop does not answer
        val last = beats.last().t + 25_000L // its extra fixes included
        val due = SecureStore.loadLastCycleTs(r.app) + 15_000L
        SecureStore.saveLastIntervalMs(r.app, 15_000L)
        SecureStore.saveNextFixDueTs(r.app, due)
        val late = maxOf(due + 26_000L, last)
        Sensors.set(Beat(late, listOf(Shot(late, 11.0, 20.0, 5f, "gps", 12f)), steps = 0L))
        CycleRig.clock(late)
        val asked = Sensors.fixesAsked
        r.alarmCycle()
        assertEquals(asked + 1, Sensors.fixesAsked)
        assertEquals(late, SecureStore.loadLastCycleTs(r.app))
        r.alarmCycle() // the second alarm of the same moment
        assertEquals(asked + 1, Sensors.fixesAsked)
    }

    /** The service, the alarm and the map ask at the same moment: one fix at a time, and one check, not two, for the same due time. */
    @Test fun `service, alarm and map never measure at once`() {
        val r = CycleRig(CycleRig.By.SERVICE).also { rig = it }
        val beats = Scene().go(2, 300, 0f, moving = false).beats
        r.beat(beats[0])
        MvSettings.put(r.app, MvSettings.SERVICE_WAKE_S, 0f)
        Sensors.set(beats[1]); Sensors.slowMs = 400L
        CycleRig.clock(beats[1].t)
        SecureStore.saveNextFixDueTs(r.app, beats[1].t)
        val asked = Sensors.fixesAsked
        val alarm = kotlin.concurrent.thread { r.alarmCycle() }
        Thread.sleep(100L)
        val map = kotlin.concurrent.thread { runBlocking { RecordingCycle.lock.aloneOrJoin(5_000L) { "own" } } }
        LocationForegroundService.cycles.poke()
        alarm.join(30_000L); map.join(30_000L)
        runBlocking { LocationForegroundService.cycles.idle(30_000L) }
        assertEquals(1, Sensors.mostWaiting.get())
        assertEquals(asked + 1, Sensors.fixesAsked)
    }

    /** A1: during a drive the motion sensor fires again and again; the loop used to go deaf until 60 s after the last check. */
    @Test fun `a movement noticed in a vehicle does not delay the check that is due`() {
        val r = CycleRig(CycleRig.By.SERVICE).also { rig = it }
        val beats = Scene().go(1, 300, 0f, moving = false).go(4, 60, 12f).beats
        for (b in beats.dropLast(1)) r.beat(b)
        assertEquals("vehicle", SecureStore.loadMovementClass(r.app))
        r.motion()
        Thread.sleep(500L) // the loop takes the trigger
        val cycles = LocationForegroundService.cycles
        val ticket = cycles.ticket()
        val b = beats.last()
        Sensors.set(b)
        SecureStore.saveNextFixDueTs(r.app, b.t)
        CycleRig.clock(b.t)
        cycles.poke()
        assertTrue(runBlocking { cycles.answered(ticket, 5_000L) })
        runBlocking { cycles.idle(20_000L) }
    }

    /**
     * Found by a replay: "no GPS signal" says why nothing is recorded; it must not make a stopped phone blind to its departure. The GPS that
     * the other positions made the service open answers between the checks, while the checks themselves still get a fused position.
     */
    @Test fun `a drive that starts while the phone has no GPS signal is still seen`() {
        val s = Scene().go(2, 60, 0f).go(4, 60, 0f, gps = false).go(4, 60, 20f, gps = false)
        val beats = s.beats.mapIndexed { i, b ->
            if (i < 8) b else Beat(b.t, b.shots, b.moving, b.steps, b.stepAgeMs, (1..9).map { k -> Shot(b.t - k * 5_000L, b.shots[0].lat - k * 100 / 111_195.0, 20.0, 5f, "gps", 20f, cont = true) }.reversed())
        }
        val r = CycleRig(CycleRig.By.SERVICE).also { rig = it }
        val lines = beats.map { r.beat(it) }
        assertTrue("the no-GPS mode is on before the start\n" + lines.joinToString("\n"), lines[5].contains("stopped") && lines[5].contains(" unknown "))
        assertTrue("the drive is seen, and the GPS stays on\n" + lines.joinToString("\n"), lines.last().startsWith("vehicle") && lines.last().endsWith("gps=on"))
    }
}
