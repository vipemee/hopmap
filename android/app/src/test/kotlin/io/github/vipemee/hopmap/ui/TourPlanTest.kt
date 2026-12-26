package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.ui.TourPlan.Level
import io.github.vipemee.hopmap.ui.TourPlan.Need
import io.github.vipemee.hopmap.ui.TourPlan.Use
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OF-D1 (the guided tour) and the numeric rows of the settings. */
class TourPlanTest {
    @Test fun `next and back walk through every page once`() {
        val seen = ArrayList<TourPlan.Page>()
        var p: TourPlan.Page? = TourPlan.Page.USE
        while (p != null) { seen += p; p = TourPlan.next(p) }
        assertEquals(TourPlan.pages, seen)
        assertNull(TourPlan.previous(TourPlan.Page.USE))
        assertEquals(TourPlan.Page.PERMISSIONS, TourPlan.previous(TourPlan.Page.READY))
    }

    @Test fun `the authorisations follow the use, the Android version and the phone`() {
        val solo = TourPlan.needs(Use.SOLO, 35, true).toMap()
        val group = TourPlan.needs(Use.GROUP, 35, true).toMap()
        assertEquals(Need.values().toSet(), solo.keys)
        assertEquals(Level.RECOMMENDED, solo[Need.BACKGROUND]); assertEquals(Level.REQUIRED, group[Need.BACKGROUND])
        assertEquals(Level.REQUIRED, solo[Need.LOCATION]); assertEquals(Level.OPTIONAL, solo[Need.CAMERA])
        assertFalse(Need.STEPS in TourPlan.needs(Use.SOLO, 35, false).toMap())
        assertEquals(setOf(Need.LOCATION, Need.UNRESTRICTED_BATTERY, Need.CAMERA), TourPlan.needs(Use.SOLO, 28, true).toMap().keys)
        assertFalse(TourPlan.accountRequired(Use.SOLO)); assertTrue(TourPlan.accountRequired(Use.GROUP))
    }

    @Test fun `zero is accepted only where the label explains it`() {
        assertTrue(NumRowRule.acceptsZero("Slow trips (km/h, 0 = off)"))
        assertTrue(NumRowRule.acceptsZero("Share (0 to 1)"))
        assertFalse(NumRowRule.acceptsZero("Delay (10 = default)"))
        assertFalse(NumRowRule.acceptsZero("Speed (1.0 = normal)"))
        assertFalse(NumRowRule.acceptsZero("Walking (s)"))
    }
}
