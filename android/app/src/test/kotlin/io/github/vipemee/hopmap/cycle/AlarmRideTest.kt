package io.github.vipemee.hopmap.cycle

import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.location.GpsFacts
import io.github.vipemee.hopmap.location.NonGpsRide
import io.github.vipemee.hopmap.location.RecordingCycle
import io.github.vipemee.hopmap.store.TraceStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** GW4: the alarm records alone (no recording service) and the phone is driven without a GPS position. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = HopMapOnMemory::class, instrumentedPackages = [
        "io.github.vipemee.hopmap.location", "io.github.vipemee.hopmap.sync", "io.github.vipemee.hopmap.auth", "io.github.vipemee.hopmap.trace",
        "io.github.vipemee.hopmap.days", "io.github.vipemee.hopmap.store", "io.github.vipemee.hopmap.util", "io.github.vipemee.hopmap.phases",
    ],
    shadows = [FakeFixes::class, FakeSteps::class, FakeMotion::class, FakeMotionSample::class],
)
class AlarmRideTest {
    private val r by lazy { CycleRig(CycleRig.By.ALARM) }

    @After fun close() {
        memoryLost()
        r.close()
    }

    /** Android ended the app between two alarms: what was in memory only is gone. */
    private fun memoryLost() {
        RecordingCycle::class.java.getDeclaredField("ride").apply { isAccessible = true }.set(null, NonGpsRide.State())
        RecordingCycle::class.java.getDeclaredField("rideWithoutGps").apply { isAccessible = true }.set(null, false)
    }

    private fun nextS() = SecureStore.loadLastIntervalMs(r.app) / 1000

    private fun exactAlarm(): Boolean {
        val am = r.app.getSystemService(android.content.Context.ALARM_SERVICE) as android.app.AlarmManager
        return am.nextAlarmClock != null
    }

    @Test fun `close checks with a longer wait, also when the app is ended between two alarms`() {
        val beats = Scene().go(4, 900, 0f, moving = false).go(1, 900, 15f, gps = false).go(5, 30, 15f, gps = false).go(2, 30, 15f).beats
        val at = beats.map { b ->
            memoryLost()
            r.beat(b)
            Triple(nextS(), Sensors.longWaitMs, SecureStore.loadMovementClass(r.app))
        }
        val text = at.joinToString("\n")
        for (i in 4..9) assertTrue("check $i comes soon\n$text", at[i].first <= 30)
        for (i in 5..9) assertEquals("check $i waits longer, within the time the CPU is kept awake\n$text", 60_000L, at[i].second)
        assertTrue("not longer than usual before\n$text", at.take(5).all { it.second == 0L })
        assertEquals("the GPS is back: a normal drive\n$text", "vehicle", at.last().third)
        assertNull("nothing is kept of the series", SecureStore.loadNonGpsRide(r.app))
        assertFalse(RecordingCycle.closeChecks(r.app))
        // never stored as a position of the trace
        assertTrue(r.rows(TraceStore.KIND_FILTERED, 0L, Long.MAX_VALUE).none { it.getJSONObject("properties").optString("provider") == "fused" })
    }

    @Test fun `an exact alarm for the close check of a stopped phone`() {
        val beats = Scene().go(6, 900, 0f, moving = false).go(1, 900, 15f, gps = false).beats
        for (b in beats.dropLast(1)) r.beat(b)
        assertFalse("a resting phone has no alarm clock", exactAlarm())
        r.beat(beats.last())
        assertTrue(RecordingCycle.closeChecks(r.app))
        assertTrue(exactAlarm())
    }

    @Test fun `one false speed costs one early check`() {
        val beats = Scene().go(6, 900, 0f, moving = false).go(4, 300, 0f, moving = false, gps = false, acc = 10f, said = 15f).beats
        val at = beats.map { r.beat(it); nextS() }
        assertTrue("${at}", at[6] <= 30)
        assertTrue("the same again is no reason\n${at}", at.drop(7).all { it > 30 })
    }

    @Test fun `what is kept can be read again`() {
        val k = NonGpsRide.Kept(NonGpsRide.State(NonGpsRide.Fix(10.5, 20.25, 1_800_000_000_000L, 5f, 12.5f), 1), true)
        val b = NonGpsRide.fromJson(NonGpsRide.toJson(k))!!
        assertEquals(listOf<Any>(10.5, 20.25, 1_800_000_000_000L, 5f, 12.5f, 1, true), b.state.last!!.let { listOf<Any>(it.lat, it.lon, it.timeMs, it.accM, it.speedMps, b.state.legs, b.close) })
        assertNull(NonGpsRide.toJson(NonGpsRide.Kept(NonGpsRide.State(), false)))
        assertNull(NonGpsRide.fromJson("{")); assertNull(NonGpsRide.fromJson(null))
    }

    @Test fun `the facts of a check without GPS hold no position`() {
        val a = GpsFacts.Answers()
        assertEquals("none", a.text())
        a.add("fused", 20L, 12_000L); a.add("fused", 1_020L, 0L); a.add("network", 900L, 300L)
        assertEquals(
            "no GPS fix in 5003 ms: satellites used=0 seen=9 first_fix=- | long_wait=1 got=fused answers=[fused:n=2,first_ms=20,age_ms=12000 network:n=1,first_ms=900,age_ms=300]" +
                " gps_last_age_s=840 | service=0 importance=400 gps_stream=0 background_location=1 battery_exempt=1 power_save=0 power_save_location=0",
            GpsFacts.line(5_003L, true, "fused", a.text(), 840_500L, "satellites used=0 seen=9 first_fix=-", GpsFacts.App(false, true, true, false, 0, false, 400)),
        )
    }
}
