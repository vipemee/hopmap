package io.github.vipemee.hopmap.cycle

import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.store.TraceStore
import org.junit.After
import org.junit.Assert.assertEquals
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
        stored {stopped=3, vehicle=10, walking=8}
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
        5x walking>stopped non_gps_moving walking gps=off
        4x stopped non_gps_after_gps stopped gps=off
        2x stopped teleport stopped gps=off
        3x vehicle ok vehicle gps=off
        stored {stopped=3, vehicle=2, walking=7}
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
        stored {stopped=1, vehicle=6, walking=1}
        """.trimIndent(),
        run(CycleRig.By.ALARM, parkedWithoutFix()),
    )
}
