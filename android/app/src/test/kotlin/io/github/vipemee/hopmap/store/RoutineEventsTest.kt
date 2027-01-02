package io.github.vipemee.hopmap.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.FakeKeys
import io.github.vipemee.hopmap.group.HopMapOnMemory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OC7: hundreds of routine events must not push out the rare ones. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HopMapOnMemory::class)
class RoutineEventsTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        Thread.getAllStackTraces().keys.filter { it.name == io.github.vipemee.hopmap.HopMapApp.START_THREAD }.forEach { it.join(20_000) }
        TraceStore::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        FakeKeys.keys["hopmap_store_mac_v1"] = javax.crypto.spec.SecretKeySpec(ByteArray(32) { it.toByte() }, "HmacSHA256")
    }

    @Test fun `a real event survives a day of motion triggers and alarms`() {
        SecureStore.logEvent(app, "pairing_completed", "first")
        repeat(600) { SecureStore.logEvent(app, "significant_motion", "state=stopped n=$it"); if (it % 2 == 0) SecureStore.logEvent(app, "alarm_wake", "n=$it") }
        SecureStore.logEvent(app, "no_gps_fix", "")
        SecureStore.logEvent(app, "no_gps_fix", "")
        val e = SecureStore.loadEvents(app).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertEquals(listOf("pairing_completed", "significant_motion", "alarm_wake", "no_gps_fix", "no_gps_fix"), e.map { it.getString("type") })
        assertEquals(600, e[1].getInt("count")); assertEquals("state=stopped n=599", e[1].getString("detail"))
        assertEquals(300, e[2].getInt("count"))
        MvSettings.put(app, MvSettings.EVENT_GROUP_MIN, 0f)
        SecureStore.logEvent(app, "significant_motion", "alone")
        assertEquals(6, SecureStore.loadEvents(app).length())
    }

    @Test fun `one line covers a limited time`() {
        val old = JSONObject().put("ts", "2026-12-31T10:00:00.000Z").put("type", "alarm_wake").put("detail", "a")
        fun at(t: String, type: String = "alarm_wake") = RoutineEvents.merged(old, type, "2026-12-31T$t.000Z", "b", 3_600_000L)
        val m = at("10:59:59")!!
        assertEquals("2026-12-31T10:00:00.000Z", m.getString("ts")); assertEquals("2026-12-31T10:59:59.000Z", m.getString("last")); assertEquals(2, m.getInt("count"))
        assertNull(at("11:00:00")); assertNull(at("09:59:59")); assertNull(at("10:10:00", "significant_motion"))
    }
}
