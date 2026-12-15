package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * ST2: honest status. The 2026-12-15 case: the status said "checked 20:26, GPS" but 20:26 was the heartbeat write time, the last check was a
 * coarse fix at 20:16 and the last GPS fix at 20:09. Invented times, no coordinates.
 */
class St2Test {

    private val min = 60_000L
    private val t0 = 1_797_000_000_000L

    private fun status(
        at: Long, checkTs: Long = 0L, checkSrc: String? = null, lastFixAt: Long = t0, fixSrc: String? = "gps", state: String = "still",
    ) = StatusReport.Status(
        seq = 1, at = at, app = "x", state = state, stillSince = if (state == "still") t0 else 0L, lastFixAt = lastFixAt, lastFixAccM = 6.0,
        declaredMs = 30 * min, nextNewsBy = StatusReport.nextNewsBy(at, 30 * min, 75, 2 * min), mode = StatusReport.NORMAL, reason = StatusReport.STILL,
        reasonSince = t0, gasp = null, watch = null, fix = null, battery = null, lastFixSrc = fixSrc, lastCheckTs = checkTs, lastCheckSrc = checkSrc,
    )

    @Test
    fun `classify gives gps only for a good gps fix`() {
        assertEquals("gps", CheckSource.classify(true, "gps", 8f, 20f))
        assertEquals("coarse", CheckSource.classify(true, "gps", 471f, 20f))
        assertEquals("coarse", CheckSource.classify(true, "network", 12f, 20f))
        assertEquals("coarse", CheckSource.classify(true, "fused", 4f, 20f))
        assertEquals("coarse", CheckSource.classify(true, "gps", null, 20f))
        assertEquals("none", CheckSource.classify(false, null, null, 20f))
    }

    @Test
    fun `the check fields round trip and an old status has none`() {
        val s = status(t0 + 100 * min, t0 + 90 * min, "coarse")
        val back = StatusReport.fromJson(StatusReport.toJson(s))!!
        assertEquals(t0 + 90 * min, back.lastCheckTs)
        assertEquals("coarse", back.lastCheckSrc)
        val old = StatusReport.fromJson(StatusReport.toJson(status(t0 + 100 * min)))!!
        assertEquals(0L, old.lastCheckTs)
        assertNull(old.lastCheckSrc)
        assertFalse(StatusReport.toJson(status(t0 + 100 * min)).contains("lastCheck"))
        assertFalse("an unknown source is not written", StatusReport.toJson(status(t0 + 100 * min, t0, "wifi")).contains("lastCheck"))
    }

    @Test
    fun `the snake_case spelling is read too`() {
        val j = """{"v":1,"kind":"status","seq":1,"at":5,"state":"still","declaredMs":1,"nextNewsBy":9,"mode":"normal","reason":"still","last_check_ts":4,"last_check_src":"GPS"}"""
        val s = StatusReport.fromJson(j)!!
        assertEquals(4L, s.lastCheckTs)
        assertEquals("gps", s.lastCheckSrc)
    }

    @Test
    fun `a coarse check is never called GPS and the time is the check, not the write`() {
        val now = t0 + 100 * min
        // the status was written at 100, the last check was a coarse one at 90 (the 20:16 of the review); the last fix 84 was GPS
        val st = status(at = now, checkTs = t0 + 90 * min, checkSrc = "coarse", lastFixAt = t0 + 84 * min)
        val s = StatusSentence.compose(st, now + min)
        assertEquals("status_here_still", s.key)
        assertEquals(t0 + 90 * min, (s.args[1] as StatusSentence.Arg.Time).ms)
        assertEquals("approximate", (s.args[2] as StatusSentence.Arg.Text).s)
        assertTrue(s.args.none { it is StatusSentence.Arg.Text && it.s == "GPS" })
    }

    @Test
    fun `a gps check says GPS and none says no source`() {
        val now = t0 + 100 * min
        val g = StatusSentence.compose(status(now, now - 5 * min, "gps"), now + min)
        assertEquals("GPS", (g.args[2] as StatusSentence.Arg.Text).s)
        val n = StatusSentence.compose(status(now, now - 5 * min, "none"), now + min)
        assertEquals("status_here_still_nosrc", n.key)
    }

    @Test
    fun `an old phone keeps the old sentence and the old checked time`() {
        val now = t0 + 100 * min
        val s = StatusSentence.compose(status(at = now), now + min)
        assertEquals("status_here_still", s.key)
        assertEquals(now, (s.args[1] as StatusSentence.Arg.Time).ms)
        assertEquals("GPS", (s.args[2] as StatusSentence.Arg.Text).s)
    }

    @Test
    fun `the phone's own sentence uses the real check time`() {
        val now = t0 + 100 * min
        val st = status(at = now, checkTs = now - 12 * min, checkSrc = "coarse")
        val s = StatusSentence.compose(st, now + min, own = true, nextCheckMs = now + 20 * min, checkedMs = now) // checkedMs would be the cycle or heartbeat time
        assertEquals(now - 12 * min, (s.args[1] as StatusSentence.Arg.Time).ms)
    }

    // ---- HTTP 423: one retry ----

    private val creds = DavCredentials.Account("user", "secret")

    @Test
    fun `a PUT answered 423 is retried once and then succeeds`() {
        val f = FakeDav()
        var n = 0
        f.forcePut = { if (n++ == 0) 423 else null }
        val dav = WebDavClient(f.client())
        val waits = ArrayList<Long>()
        dav.pause = { waits += it }
        dav.put(f.url("status.sealed"), byteArrayOf(1, 2, 3), creds)
        assertEquals(2, f.count("PUT"))
        assertEquals(1, waits.size)
        assertTrue(f.files.containsKey(f.path("status.sealed")))
    }

    @Test
    fun `two 423 in a row fail after exactly two attempts`() {
        val f = FakeDav()
        f.forcePut = { 423 }
        val dav = WebDavClient(f.client())
        dav.pause = {}
        try {
            dav.put(f.url("pos.bin"), byteArrayOf(1), creds)
            fail("expected an IOException")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("423"))
        }
        assertEquals(2, f.count("PUT"))
    }

    @Test
    fun `another error is not retried`() {
        val f = FakeDav()
        f.forcePut = { 500 }
        val dav = WebDavClient(f.client())
        dav.pause = {}
        try { dav.put(f.url("pos.bin"), byteArrayOf(1), creds); fail() } catch (e: IOException) { }
        assertEquals(1, f.count("PUT"))
    }
}
