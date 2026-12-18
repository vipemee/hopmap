package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.mls.SealedKey
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** CR-B3 and 3A: the server part of "Delete all my trace", step by step, on the in-memory WebDAV. No real data. */
class CrB3ServerWipeTest {
    private val creds = DavCredentials.Account("user", "secret")

    private fun server(): FakeDav = FakeDav().also {
        it.put("pos.bin", "p"); it.put("keystore.sealed", "k"); it.put("keystore.sealed.viewer", "v")
        it.folders += it.path("hist/2026-12-17"); it.put("hist/2026-12-17/a-0.bin", "h")
        it.folders += it.path("viewer-delta"); it.put("viewer-delta/1-000000.sealed", "d")
        it.folders += it.path("days"); it.put("days/2026-12.sealed", "s")
        it.put("parking.sealed", "c"); it.put("status.sealed", "t"); it.put("watch.req", "w")
    }

    @Test fun `every step runs and hist goes with one DELETE`() {
        val f = server()
        var baseCalls = 0
        val failed = ServerWipe.run(WebDavClient(f.client()), f.base, creds, ServerWipe.ALL_STEPS) { baseCalls++ }
        assertEquals(emptyList<String>(), failed)
        assertEquals(1, baseCalls)
        assertTrue(f.files.keys.all { it.endsWith("keystore.sealed.viewer") }) // the viewer base is the callback's job
        assertEquals(1, f.requests.count { it.startsWith("DELETE ") && it.contains("/hist ") })
        assertEquals(0, f.count("PROPFIND")) // no listing that could stop the deletion
    }

    @Test fun `a missing hist folder or file is no failure`() {
        val f = FakeDav().also { it.folders.removeAll { p -> p.endsWith("/hist") } }
        assertEquals(emptyList<String>(), ServerWipe.run(WebDavClient(f.client()), f.base, creds, ServerWipe.ALL_STEPS) {})
    }

    @Test fun `a failing step does not stop the others and is returned for the retry`() {
        val f = server()
        f.forceDelete = { p -> if (p.endsWith("/hist")) 500 else null }
        val failed = ServerWipe.run(WebDavClient(f.client()), f.base, creds, ServerWipe.ALL_STEPS) { throw java.io.IOException("offline") }
        assertEquals(listOf("hist", ServerWipe.STEP_VIEWER_BASE), failed)
        assertFalse(f.files.containsKey(f.path("viewer-delta/1-000000.sealed")))
        assertFalse(f.files.containsKey(f.path("parking.sealed")))
        assertFalse(f.files.containsKey(f.path("watch.req")))
        // the retry runs only what failed
        f.forceDelete = { null }
        assertEquals(emptyList<String>(), ServerWipe.run(WebDavClient(f.client()), f.base, creds, failed) {})
        assertFalse(f.files.keys.any { it.contains("/hist/") })
    }

    @Test fun `the pending list survives a round trip and ignores unknown names`() {
        assertEquals(listOf("hist", "viewer-base"), ServerWipe.decode(ServerWipe.encode(listOf("hist", "viewer-base"))))
        assertEquals(emptyList<String>(), ServerWipe.decode(""))
        assertEquals(emptyList<String>(), ServerWipe.decode(null))
        assertEquals(listOf("pos.bin"), ServerWipe.decode("../secret, pos.bin"))
    }

    @Test fun `delete-all leaves an empty base, a valid trace envelope, never a marker`() {
        val env = UploadEnvelope.base(org.json.JSONArray(), "2026-12-18T10:00:00Z", "1797000000000")
        assertEquals("hopmap-trace", env.getString("kind"))
        assertEquals(0, env.getJSONArray("filtered").length())
        assertFalse(ServerWipe.ALL_STEPS.contains(ViewerUnpairMarker.FILE))
    }

    @Test fun `the unpair marker opens only with the passphrase of its pairing`() {
        val sealed = SealedKey.seal(ViewerUnpairMarker.envelope("2026-12-18T10:00:00Z").toString().toByteArray(), "pairing-1")
        val o = JSONObject(String(SealedKey.unseal(sealed, "pairing-1")))
        assertEquals("hopmap-viewer-unpaired", o.getString("kind"))
        assertEquals(1, o.getInt("v"))
        assertThrows(Exception::class.java) { SealedKey.unseal(sealed, "pairing-2") }
    }
}
