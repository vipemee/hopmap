package io.github.vipemee.hopmap.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OF-B6: the optional username inside the encrypted group position. */
class GroupUsernameTest {
    @Test fun `it is sent only when set and removed when cleared`() {
        val p = JSONObject().put("timestamp", "x")
        GroupUsername.stamp(p, "")
        assertFalse(p.has(GroupUsername.PROP))
        GroupUsername.stamp(p, "Frog")
        assertEquals("Frog", GroupUsername.read(p))
        GroupUsername.stamp(p, "   ")
        assertFalse(p.has(GroupUsername.PROP))
    }

    @Test fun `a message of an older version has no name, a hostile one is cut`() {
        assertNull(GroupUsername.read(null))
        assertNull(GroupUsername.read(JSONObject()))
        val v = GroupUsername.read(JSONObject().put(GroupUsername.PROP, "a\n" + "b".repeat(500)))!!
        assertTrue(v.length <= io.github.vipemee.hopmap.util.DeviceName.MAX_LEN)
        assertFalse(v.contains("\n"))
    }
}
