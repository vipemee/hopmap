package io.github.vipemee.hopmap.sync

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.HopMapOnMemory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OC7: "in a vehicle" is not said for hours when no position at all arrives; nothing is invented either. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HopMapOnMemory::class)
class VehicleLostTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val min = 60_000L

    @Test fun `the rule`() {
        val now = 1_800_000_000_000L
        assertEquals(0L, StatusReport.vehicleLostSince("vehicle", now - 29 * min, now, 30 * min))
        assertEquals(now - 30 * min, StatusReport.vehicleLostSince("vehicle", now - 30 * min, now, 30 * min))
        assertEquals(0L, StatusReport.vehicleLostSince("walking", now - 90 * min, now, 30 * min))
        assertEquals(0L, StatusReport.vehicleLostSince("stopped", now - 90 * min, now, 30 * min))
        assertEquals("0 = never", 0L, StatusReport.vehicleLostSince("vehicle", now - 90 * min, now, 0L))
        assertEquals("nothing known", 0L, StatusReport.vehicleLostSince("vehicle", 0L, now, 30 * min))
        assertEquals("the clock went back", 0L, StatusReport.vehicleLostSince("vehicle", now + min, now, 30 * min))
    }

    @Test fun `unknown, then a vehicle again with the next position`() {
        val now = System.currentTimeMillis()
        SecureStore.saveMovementClass(app, "vehicle", null, 0L)
        SecureStore.saveLastFixSensorMs(app, now - 5 * min)
        assertEquals("vehicle", StatusPublisher.build(app, now).state)
        SecureStore.saveLastFixSensorMs(app, now - 45 * min)
        val lost = StatusPublisher.build(app, now)
        assertEquals("unknown", lost.state)
        assertEquals("no still since", 0L, lost.stillSince)
        assertEquals("the movement state is left alone", "vehicle", SecureStore.loadMovementClass(app))
        assertEquals("no parking is asked for", 0L, SecureStore.loadParkingPending(app)[0])
        SecureStore.saveLastFixSensorMs(app, now - 1_000L) // out of the tunnel
        assertEquals("vehicle", StatusPublisher.build(app, now).state)
        SecureStore.saveLastFixSensorMs(app, now - 45 * min)
        MvSettings.put(app, MvSettings.VEHICLE_LOST_MIN, 0f)
        assertEquals("vehicle", StatusPublisher.build(app, now).state)
    }
}
