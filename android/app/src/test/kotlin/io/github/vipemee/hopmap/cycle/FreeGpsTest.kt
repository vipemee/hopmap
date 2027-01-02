package io.github.vipemee.hopmap.cycle

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.location.FreeGps
import io.github.vipemee.hopmap.location.LocationProvider
import io.github.vipemee.hopmap.location.MovementState
import io.github.vipemee.hopmap.store.TraceStore
import io.github.vipemee.hopmap.util.UsageStats
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** M2: the recording service while another app uses the GPS. Invented journeys. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = HopMapOnMemory::class, instrumentedPackages = [
        "io.github.vipemee.hopmap.location", "io.github.vipemee.hopmap.sync", "io.github.vipemee.hopmap.auth", "io.github.vipemee.hopmap.trace",
        "io.github.vipemee.hopmap.days", "io.github.vipemee.hopmap.store", "io.github.vipemee.hopmap.util", "io.github.vipemee.hopmap.phases",
    ],
    shadows = [FakeFixes::class, FakeSteps::class, FakeMotion::class, FakeMotionSample::class],
)
class FreeGpsTest {
    private var rig: CycleRig? = null

    @After fun close() { rig?.let { FreeGps.forget(it.app); it.close() } }

    private val CycleRig.lm get() = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
    private fun CycleRig.listening() = lm.getLocationRequests(LocationManager.PASSIVE_PROVIDER).size

    private fun walk() = Scene().go(3, 300, 0f, moving = false).go(6, 60, 1.3f, steps = 100L, stepAgeMs = 0L)

    /** What another app's GPS gives between two checks: one position every [everyS] seconds along the way. */
    private fun CycleRig.otherApp(from: Beat, to: Beat, everyS: Int, acc: Float = 5f, provider: String = "gps", sideways: Double = 0.0) {
        val f = FreeGps::class.java.getDeclaredMethod("onFix", Location::class.java, Long::class.java).apply { isAccessible = true }
        var t = from.shots.last().t + everyS * 1000L
        val a = from.shots.last(); val b = to.shots.first()
        while (t < to.t) {
            val part = (t - a.t).toDouble() / (b.t - a.t)
            CycleRig.clock(t)
            if (listening() > 0) f.invoke(FreeGps, Shot(t, a.lat + (b.lat - a.lat) * part, a.lon + sideways, acc, provider, 1.3f).location(), 30_000L)
            t += everyS * 1000L
        }
    }

    private fun run(by: CycleRig.By = CycleRig.By.SERVICE, prepare: (CycleRig) -> Unit = {}, between: CycleRig.(Beat, Beat) -> Unit): CycleRig {
        val r = CycleRig(by).also { rig = it }
        UsageStats.global.flush()
        prepare(r)
        val beats = walk().beats
        for ((i, b) in beats.withIndex()) {
            r.beat(b)
            if (i + 1 < beats.size) r.between(b, beats[i + 1])
        }
        return r
    }

    private fun CycleRig.points() = rows(TraceStore.KIND_FILTERED, 0L, Long.MAX_VALUE)
    private fun count(name: String) = UsageStats.global.snapshotJson().getInt(name)

    @Test fun `a walk is denser while another app uses the GPS, and the checks stay the same`() {
        val alone = run { _, _ -> }.let { it.points().size to Sensors.fixesAsked }
        close(); rig = null
        val with = run { a, b -> otherApp(a, b, 5) }
        assertTrue("${with.points().size} points instead of ${alone.first}", with.points().size > alone.first)
        assertTrue("no check more: ${Sensors.fixesAsked} after ${alone.second}", Sensors.fixesAsked <= alone.second) // one less: a point between two checks already confirmed the way
        assertTrue("at most one every 30 s: ${count("freeGpsKept")} of ${count("freeGpsSeen")}", count("freeGpsKept") * 4 <= count("freeGpsSeen")) // 11 a minute arrive, 2 are kept
        val times = with.points().map { it.getJSONObject("properties").getString("timestamp") }
        assertEquals("in order, none twice", times.sorted().distinct(), times)
        assertTrue(with.points().any { it.getJSONObject("properties").optString("src") == "borrowed" })
        assertTrue(with.points().filter { it.getJSONObject("properties").optString("src") == "borrowed" }.all { it.getJSONObject("properties").getString("movement") == "walking" })
    }

    @Test fun `the same rules as for any position`() {
        val alone = run { _, _ -> }.points().size
        close(); rig = null
        assertEquals("not a GPS position", alone, run { a, b -> otherApp(a, b, 10, provider = "network") }.points().size)
        close(); rig = null
        assertEquals("too coarse", alone, run { a, b -> otherApp(a, b, 10, acc = 400f) }.points().size)
        close(); rig = null
        assertEquals("200 km away", alone, run { a, b -> otherApp(a, b, 10, sideways = 2.0) }.points().size)
    }

    @Test fun `listens only in a walk or a ride of the recording service`() {
        val r = CycleRig(CycleRig.By.SERVICE).also { rig = it }
        val rest = Scene().go(4, 300, 0f, moving = false).beats
        rest.forEach { r.beat(it) }
        assertEquals("at rest", 0, r.listening())
        walk().beats.drop(3).forEach { r.beat(Beat(it.t + 1_200_000L, it.shots.map { s -> Shot(s.t + 1_200_000L, s.lat, s.lon, s.acc, s.provider, s.speed) }, it.moving, it.steps, it.stepAgeMs)) }
        assertEquals("walking", 1, r.listening())
        r.close()
        assertEquals("the recording ended", 0, r.listening())
    }

    @Test fun `not by the alarm, and not when it is switched off`() {
        assertEquals(0, run(CycleRig.By.ALARM) { _, _ -> }.listening())
        close(); rig = null
        assertEquals(0, run(prepare = { MvSettings.put(it.app, MvSettings.FREE_GPS, 0f) }) { _, _ -> }.listening())
    }

    @Test fun `deleting the trace also takes what waits for the next check`() {
        val walk = walk().beats
        val r = CycleRig(CycleRig.By.SERVICE).also { rig = it }
        for (i in 0..6) r.beat(walk[i])
        val next = walk[7]
        assertEquals(1, r.listening())
        r.otherApp(walk[6], next, 10)
        io.github.vipemee.hopmap.auth.SecureStore.clearOwnTrace(r.app)
        assertTrue(FreeGps.drainBefore(Long.MAX_VALUE).isEmpty())
        assertEquals("the next check listens again when it is due", 0, r.listening())
    }

    @Test fun `when there is something to listen for`() {
        fun at(on: Boolean = true, s: MovementState, own: Boolean = false) = FreeGps.intervalFor(on, s, own, 5_000L, 30_000L)
        assertEquals(30_000L, at(s = MovementState.WALKING))
        assertEquals(5_000L, at(s = MovementState.VEHICLE))
        assertNull(at(s = MovementState.STOPPED))
        assertNull("our own GPS is on already", at(s = MovementState.VEHICLE, own = true))
        assertNull(at(on = false, s = MovementState.WALKING))
    }

    @Test fun `our own positions are not a gift`() {
        val closed = LocationProvider::class.java.getDeclaredField("ownClosedMs").apply { isAccessible = true }
        closed.set(LocationProvider, 5_000L)
        assertTrue(LocationProvider.isOwn(5_000L))
        assertTrue(!LocationProvider.isOwn(5_001L))
        shadowOf(Looper.getMainLooper()).idle()
    }
}
