package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F3: after "Delete all my trace" the server's hist/ folder is gone. The log of 2026-12-17 showed 147 PUT 409 and 15 MKCOL 409
 * for 12 hours, 572 queued points and a PROPFIND 404 message each time the trace opened. In-memory WebDAV, no real data.
 */
class F3UploadAfterDeleteTest {
    private val creds = DavCredentials.Account("user", "secret")
    private val t0 = 1_797_000_000_000L

    private fun deletedServer(): FakeDav = FakeDav().also {
        it.strictMkcol = true
        it.folders.removeAll { f -> f.endsWith("/hist") || f.contains("/hist/") }
    }

    @Test fun `a batch upload recreates hist and the day folder on 409 and succeeds in one attempt`() {
        val f = deletedServer()
        val dav = WebDavClient(f.client())
        val rel = putHistBatch(dav, f.url("hist"), creds, (1..500).map { "p$it" }, t0, "T")
        assertTrue(rel, rel.endsWith("-0.bin"))
        assertTrue(f.folders.any { it.endsWith("/hist") })
        // the big body went out twice at most (the first PUT refused with 409, then the retry); never once per retry round
        assertEquals(2, f.requests.count { it.startsWith("PUT ") })
        assertEquals(1, f.requests.count { it.startsWith("PUT ") && it.endsWith("-> 201") })
    }

    @Test fun `the missing folder of the day is still created when hist exists`() {
        val f = FakeDav().also { it.strictMkcol = true }
        val dav = WebDavClient(f.client())
        putHistBatch(dav, f.url("hist"), creds, listOf("a"), t0, "T")
        assertEquals(1, f.requests.count { it.startsWith("MKCOL ") && it.endsWith("-> 201") })
    }

    @Test fun `reading a missing hist folder is an empty server trace, not an error`() {
        val f = deletedServer()
        val dav = WebDavClient(f.client())
        assertEquals(emptyList<String>(), listHistFilesOrEmpty(dav, f.url("hist"), creds, 0L))
    }

    @Test fun `a list of a missing folder is a not-found, a subclass of the old IOException`() {
        val f = deletedServer()
        val dav = WebDavClient(f.client())
        try { dav.list(f.url("hist"), creds); throw AssertionError("expected 404") } catch (e: WebDavClient.NotFoundException) {
            assertTrue(e is java.io.IOException && e.message!!.contains("404"))
        }
    }

    @Test fun `a cancelled coroutine is a cancellation, never a failure to show`() {
        val e = kotlinx.coroutines.CancellationException("Job was cancelled")
        assertTrue(e is IllegalStateException)
        assertTrue(UploadFailure.isCancellation(e))
        assertTrue(!UploadFailure.isCancellation(java.io.IOException("x")))
    }
}
