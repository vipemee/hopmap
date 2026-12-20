package io.github.vipemee.hopmap.sync

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The optional `deviceName` field: present in the viewer base, delta and status; absent when there is none. */
class DeviceNamePublishTest {
    @Test fun baseCarriesTheName() =
        assertEquals("Samsung SM-G973F", UploadEnvelope.base(JSONArray(), "t", "1", "Samsung SM-G973F").getString("deviceName"))

    @Test fun deltaCarriesTheName() =
        assertEquals("My phone", UploadEnvelope.delta(JSONArray(), "t", "1", 2L, "My phone").getString("deviceName"))

    @Test fun noNameNoField() {
        assertFalse(UploadEnvelope.base(JSONArray(), "t").has("deviceName"))
        assertFalse(UploadEnvelope.delta(JSONArray(), "t", "1", 2L, "").has("deviceName"))
    }

    @Test fun statusRoundTripAndChangeForcesAWrite() {
        val a = status("Samsung SM-G973F")
        val json = StatusReport.toJson(a)
        assertEquals("Samsung SM-G973F", StatusReport.fromJson(json)!!.deviceName)
        assertTrue(StatusReport.needsWrite(a, status("My phone"), a.at + 1000L))
        assertFalse(StatusReport.needsWrite(a, status("Samsung SM-G973F"), a.at + 1000L))
    }

    @Test fun oldStatusWithoutTheFieldStillParses() {
        val json = StatusReport.toJson(status(null))
        assertFalse(json.contains("deviceName"))
        assertEquals(null, StatusReport.fromJson(json)!!.deviceName)
    }

    private fun status(name: String?) = StatusReport.Status(
        seq = 1, at = 1_000_000L, app = "x", state = "still", stillSince = 0L, lastFixAt = 0L, lastFixAccM = Double.NaN,
        declaredMs = 300_000L, nextNewsBy = 1_400_000L, mode = "normal", reason = "none", reasonSince = 0L, gasp = null,
        watch = null, fix = null, battery = null, deviceName = name,
    )
}
