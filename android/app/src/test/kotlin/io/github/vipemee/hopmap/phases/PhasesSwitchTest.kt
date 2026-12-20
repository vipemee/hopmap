package io.github.vipemee.hopmap.phases

import io.github.vipemee.hopmap.sync.PhaseUpload
import io.github.vipemee.hopmap.sync.UploadEnvelope
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** phases_upload_enabled off = the stamping helpers return null meta: no label and no file field, and the viewer reads an old file. */
class PhasesSwitchTest {
    @Test fun `without meta the base and the delta carry no phase field`() {
        val base = UploadEnvelope.base(JSONArray(), "t", "1", "Samsung SM-G973F", null)
        val delta = UploadEnvelope.delta(JSONArray(), "t", "1", 2L, "Samsung SM-G973F", null)
        for (e in listOf(base, delta)) {
            assertFalse(e.has("phases_version")); assertFalse(e.has("refine_version")); assertFalse(e.has("phases_complete_until_ts"))
        }
        assertTrue(base.has("deviceName"))
    }

    @Test fun `with meta they carry the file fields`() {
        val base = UploadEnvelope.base(JSONArray(), "t", "1", null, PhaseUpload.Meta(5_000L, 60))
        assertEquals(1, base.getInt("phases_version")); assertEquals(5_000L, base.getLong("phases_complete_until_ts")); assertEquals(60, base.getInt("tz_offset_min"))
    }

    @Test fun `an unlabelled file reads as no phases`() {
        assertTrue(LabelCodec.resolve(JSONArray()).isEmpty())
    }
}
