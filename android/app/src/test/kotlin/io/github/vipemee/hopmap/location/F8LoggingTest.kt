package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.sync.UploadFailure
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F8: the logging rules that can be tested without a phone. */
class F8LoggingTest {
    @Test fun `a notable evaluation is always logged, a steady one at most once per throttle`() {
        assertTrue(EvalLog.shouldLog(true, 1_000L, 900L, 300_000L))
        assertFalse(EvalLog.shouldLog(false, 100_000L, 0L + 1L, 300_000L))
        assertTrue(EvalLog.shouldLog(false, 400_000L, 1L, 300_000L))
        assertTrue("throttle 0 logs everything", EvalLog.shouldLog(false, 2L, 1L, 0L))
        assertTrue("a clock that went back logs", EvalLog.shouldLog(false, 10L, 5_000L, 300_000L))
    }

    @Test fun `the first failure names the verb and the HTTP code, no URL`() {
        assertEquals("MKCOL HTTP 409", UploadFailure.verbAndCode(WebDavClient.ConflictException("MKCOL HTTP 409")))
        assertEquals("PUT HTTP 500", UploadFailure.verbAndCode(java.io.IOException("wrapped", java.io.IOException("PUT HTTP 500"))))
        assertTrue(UploadFailure.verbAndCode(java.net.UnknownHostException("x")).startsWith("class=network"))
    }

    @Test fun `a cancellation is recognised through the cause chain`() {
        assertTrue(UploadFailure.isCancellation(RuntimeException("x", java.util.concurrent.CancellationException("Job was cancelled"))))
        assertFalse(UploadFailure.isCancellation(java.io.IOException("x")))
    }
}
