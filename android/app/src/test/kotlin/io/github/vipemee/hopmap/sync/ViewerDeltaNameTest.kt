package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CR-B8: a delta number blocked by an earlier, unsaved PUT is skipped instead of failing for ever. In-memory WebDAV. */
class ViewerDeltaNameTest {
    private val creds = DavCredentials.Account("user", "secret")

    @Test fun `a taken number moves to the next free one and the folder is created once`() {
        val f = FakeDav().also { it.strictMkcol = true }
        val dav = WebDavClient(f.client())
        val folder = f.url("viewer-delta")
        f.folders += f.path("viewer-delta")
        f.put("viewer-delta/1700-000000.sealed", "old")
        f.put("viewer-delta/1700-000001.sealed", "old")
        val used = putViewerDelta(dav, folder, creds, "1700", 0, 20) { s -> "delta-$s".toByteArray() }
        assertEquals(2L, used)
        assertEquals("delta-2", String(f.files[f.path("viewer-delta/1700-000002.sealed")]!!))
    }

    @Test fun `a missing folder is created and the first number is used`() {
        val f = FakeDav().also { it.strictMkcol = true }
        val used = putViewerDelta(WebDavClient(f.client()), f.url("viewer-delta"), creds, "9", 5, 20) { "x".toByteArray() }
        assertEquals(5L, used)
        assertTrue(f.folders.any { it.endsWith("/viewer-delta") })
    }

    @Test fun `the skips are capped`() {
        val f = FakeDav()
        f.folders += f.path("viewer-delta")
        for (i in 0..3) f.put("viewer-delta/7-%06d.sealed".format(i), "old")
        try {
            putViewerDelta(WebDavClient(f.client()), f.url("viewer-delta"), creds, "7", 0, 2) { "x".toByteArray() }
            throw AssertionError("expected 412")
        } catch (e: WebDavClient.PreconditionFailedException) { /* capped */ }
    }
}
