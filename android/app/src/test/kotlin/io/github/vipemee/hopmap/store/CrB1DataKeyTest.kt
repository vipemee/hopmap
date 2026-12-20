package io.github.vipemee.hopmap.store

import io.github.vipemee.hopmap.store.DataKeyPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CR-B1: a stored trace data key is never replaced while it may still be unwrapped later. */
class CrB1DataKeyTest {
    private val key = ByteArray(32) { it.toByte() }

    @Test fun `a new database creates its key`() {
        assertEquals(Decision.CREATE, DataKeyPolicy.decide(hasWrapped = false, unwrapped = null, wrappingKeyPresent = null))
    }

    @Test fun `a key that unwraps is used`() {
        assertEquals(Decision.USE, DataKeyPolicy.decide(true, key, true))
    }

    @Test fun `a transient unwrap failure never creates a new key`() {
        assertEquals(Decision.FAIL, DataKeyPolicy.decide(true, null, true))
    }

    @Test fun `an unwrap failure while the Keystore cannot be asked fails safe`() {
        assertEquals(Decision.FAIL, DataKeyPolicy.decide(true, null, null))
    }

    @Test fun `a key of the wrong size is not replaced`() {
        assertEquals(Decision.FAIL, DataKeyPolicy.decide(true, ByteArray(16), true))
    }

    @Test fun `only a Keystore key that is certainly gone retires the stored key`() {
        assertEquals(Decision.RETIRE_AND_CREATE, DataKeyPolicy.decide(true, null, false))
        assertTrue(DataKeyPolicy.retiredName(42L).startsWith("dk_lost_"))
        assertTrue(DataKeyPolicy.retiredName(42L) != "dk")
    }

    @Test fun `the open failure is an exception the callers already catch`() {
        assertTrue(TraceKeyUnavailableException("x") is IllegalStateException)
    }
}
