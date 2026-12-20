package io.github.vipemee.hopmap.util

import org.junit.Assert.assertEquals
import org.junit.Test

class GeoTest {
    @Test fun samePointIsZero() = assertEquals(0.0, Geo.distanceM(48.85, 2.35, 48.85, 2.35), 1e-9)

    @Test fun oneDegreeOfLatitudeIsAbout111km() =
        assertEquals(111_195.0, Geo.distanceM(0.0, 0.0, 1.0, 0.0), 50.0)

    @Test fun isSymmetric() =
        assertEquals(Geo.distanceM(48.85, 2.35, 45.76, 4.84), Geo.distanceM(45.76, 4.84, 48.85, 2.35), 1e-6)
}
