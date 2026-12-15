package io.github.vipemee.hopmap.location

import org.junit.Assert.assertEquals
import org.junit.Test

/** MV13: the continuous request in vehicle state asks for the GPS provider only. */
class Mv13Test {
    @Test fun `gps only, the fused provider is left out`() {
        assertEquals(listOf("gps"), ContinuousGnss.providersFor(fusedAvailable = true, gpsEnabled = true, gpsOnly = true))
    }

    @Test fun `the setting off restores the old request, fused and gps`() {
        assertEquals(listOf("fused", "gps"), ContinuousGnss.providersFor(true, true, false))
    }

    @Test fun `without a fused provider only gps`() {
        assertEquals(listOf("gps"), ContinuousGnss.providersFor(false, true, true))
    }

    @Test fun `when GPS is switched off the request is not empty, fused is used`() {
        assertEquals(listOf("fused"), ContinuousGnss.providersFor(true, false, true))
        assertEquals(emptyList<String>(), ContinuousGnss.providersFor(false, false, true))
    }

    @Test fun `the point source of continuous fixes stays own_continuous`() {
        assertEquals("own_continuous", PointSource.OWN_CONTINUOUS)
        assertEquals(true, PointSource.valid(PointSource.OWN_CONTINUOUS))
    }
}
