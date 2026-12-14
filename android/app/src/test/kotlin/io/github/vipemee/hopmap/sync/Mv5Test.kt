package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MV5: the upload "412 storm" (251 of 424 requests of one day were conditional PUTs answered 412, about 235 of them in 6 minutes):
 * the outbox re-sent ONE history file per queued point and each tried HHMM-0, -1, -2 ... until a free name. In-memory WebDAV, no real data.
 */
class Mv5Test {

    private val creds = DavCredentials.Account("user", "secret")
    private val t0 = 1_797_000_000_000L // a UTC minute start: 2026-12-11

    private fun puts(f: FakeDav) = f.requests.count { it.startsWith("PUT ") && !it.endsWith("-> 409") } // the one 409 only asks for the day folder
    private fun taken(f: FakeDav) = f.requests.count { it.startsWith("PUT ") && it.endsWith("-> 412") }

    @Test
    fun `the old way, one file per queued point from suffix 0, is quadratic`() {
        val f = FakeDav()
        val dav = WebDavClient(f.client())
        for (i in 1..20) putHistBatch(dav, f.url("hist"), creds, listOf("p$i"), t0 + i * 1_000L, "T") // startN = 0 every time
        assertEquals(20 + 190, puts(f)) // 20 files, 190 refused names
        assertEquals(190, taken(f))
    }

    @Test
    fun `20 queued points leave as ONE batch, the whole flush is a few requests`() {
        val f = FakeDav()
        val dav = WebDavClient(f.client())
        val rel = putHistBatch(dav, f.url("hist"), creds, (1..20).map { "p$it" }, t0, "T")
        assertTrue(rel.endsWith("-0.bin"))
        // the flush (1 batch) + the current cycle's own point (1 batch with the remembered suffix) + at most the pos.bin
        val rel2 = putHistBatch(dav, f.url("hist"), creds, listOf("now"), t0 + 2_000L, "T", startN = HistNames.startFor(t0 + 2_000L, t0 / 60_000L, (HistNames.suffixOf(rel)!! + 1).toInt()))
        assertTrue(rel2.endsWith("-1.bin"))
        assertEquals("MKCOL once, two PUTs", 2, puts(f))
        assertEquals(0, taken(f))
        assertTrue(puts(f) in 1..3)
    }

    @Test
    fun `the next free suffix is remembered inside a minute, and forgotten in the next one`() {
        assertEquals(0, HistNames.startFor(t0 + 5_000L, 0L, 0))
        assertEquals(3, HistNames.startFor(t0 + 5_000L, t0 / 60_000L, 3))
        assertEquals(0, HistNames.startFor(t0 + 65_000L, t0 / 60_000L, 3)) // the next minute starts again at 0
        assertEquals(4L, HistNames.suffixOf("2026-12-11/0735-4.bin"))
        assertNull(HistNames.suffixOf("2026-12-11/0735.bin"))
        // 20 single-point files with the remembered suffix: 20 PUTs, no refusal at all
        val f = FakeDav()
        val dav = WebDavClient(f.client())
        var hint = 0L
        for (i in 1..20) {
            val rel = putHistBatch(dav, f.url("hist"), creds, listOf("p$i"), t0 + i * 1_000L, "T", startN = HistNames.startFor(t0 + i * 1_000L, t0 / 60_000L, hint.toInt()))
            hint = HistNames.suffixOf(rel)!! + 1
        }
        assertEquals(20, puts(f))
        assertEquals(0, taken(f))
    }

    @Test
    fun `a taken name is no error, the next free one is used once and then remembered`() {
        val f = FakeDav()
        val dav = WebDavClient(f.client())
        val first = putHistBatch(dav, f.url("hist"), creds, listOf("a"), t0, "T") // -0
        // another writer (or an answer lost after a stored file) took -1 and -2
        f.put("hist/" + first.replace("-0.bin", "-1.bin"), """{"v":1,"points":["x"]}""")
        f.put("hist/" + first.replace("-0.bin", "-2.bin"), """{"v":1,"points":["y"]}""")
        val before = puts(f)
        val rel = putHistBatch(dav, f.url("hist"), creds, listOf("b"), t0 + 1_000L, "T", startN = 1)
        assertTrue(rel.endsWith("-3.bin"))
        assertEquals(3, puts(f) - before) // -1 refused, -2 refused, -3 written
        val next = putHistBatch(dav, f.url("hist"), creds, listOf("c"), t0 + 2_000L, "T", startN = (HistNames.suffixOf(rel)!! + 1).toInt())
        assertTrue(next.endsWith("-4.bin"))
        assertEquals(1, puts(f) - before - 3) // remembered: one request
    }
}
