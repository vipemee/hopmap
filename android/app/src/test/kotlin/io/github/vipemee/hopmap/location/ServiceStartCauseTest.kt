package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Test

class ServiceStartCauseTest {
    @Test
    fun `only the owner's own activation uses the visible channel`() {
        assertEquals("hopmap_sharing", ServiceStartCause.channelFor(ServiceStartCause.USER))
        for (c in listOf(ServiceStartCause.APP_OPEN, ServiceStartCause.SYSTEM_RESTART, ServiceStartCause.BOOT, ServiceStartCause.APP_UPDATED, ServiceStartCause.ALARM, ServiceStartCause.OTHER))
            assertEquals("hopmap_sharing_quiet", ServiceStartCause.channelFor(c))
    }

    @Test
    fun `a null intent is a system restart, an unknown or missing cause is quiet`() {
        assertEquals(ServiceStartCause.SYSTEM_RESTART, ServiceStartCause.of(false, null))
        assertEquals(ServiceStartCause.SYSTEM_RESTART, ServiceStartCause.of(false, "user")) // no intent: nothing the owner did
        assertEquals(ServiceStartCause.USER, ServiceStartCause.of(true, "user"))
        assertEquals(ServiceStartCause.APP_OPEN, ServiceStartCause.of(true, "app_open"))
        assertEquals(ServiceStartCause.OTHER, ServiceStartCause.of(true, null))
        assertEquals(ServiceStartCause.OTHER, ServiceStartCause.of(true, "weird"))
        assertEquals(ServiceStartCause.channelFor(ServiceStartCause.OTHER), ServiceStartCause.channelFor(ServiceStartCause.of(true, "weird")))
    }
}