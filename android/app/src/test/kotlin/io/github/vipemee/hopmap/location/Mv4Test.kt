package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.days.DayText
import io.github.vipemee.hopmap.sync.StatusReport
import io.github.vipemee.hopmap.sync.StatusSentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.vipemee.hopmap.location.PositionAcceptance.Verdict

/** MV4: no GPS signal. The 23 minute hole of the beta32 log, rebuilt as synthetic cycles (times and verdicts only, no coordinates). */
class Mv4Test {
    init { io.github.vipemee.hopmap.i18n.TestStrings.install() }



    @Test
    fun `only coarse and fused fixes for three cycles in a row is a no-GPS state, a good fix ends it`() {
        var st = NoGpsFix.State()
        val t0 = 1_000_000L
        // cycles every 64 to 119 s with coarse (10000 m) and fused (50 to 98 m, no speed) fixes
        val verdicts = listOf(Verdict.REJECT_COARSE, Verdict.REJECT_NON_GPS_MOVING, Verdict.REJECT_COARSE, Verdict.REJECT_NON_GPS_MOVING, Verdict.REJECT_COARSE)
        val inNoFix = ArrayList<Boolean>()
        var became = -1
        for ((i, v) in verdicts.withIndex()) {
            val step = NoGpsFix.advance(st, NoGpsFix.usable(v), t0 + i * 90_000L, 3)
            st = step.state
            inNoFix.add(step.inNoFix)
            if (step.becameActive) became = i
        }
        assertEquals(listOf(false, false, true, true, true), inNoFix)
        assertEquals(2, became) // announced once, at the third cycle
        assertEquals(t0, st.sinceMs) // since the first unusable cycle
        val back = NoGpsFix.advance(st, NoGpsFix.usable(Verdict.ACCEPT), t0 + 600_000L, 3)
        assertTrue(back.recovered); assertFalse(back.inNoFix); assertEquals(0, back.state.streak)
    }

    @Test
    fun `two unusable cycles or a usable one in between never make the state`() {
        var st = NoGpsFix.State()
        for ((i, v) in listOf(Verdict.REJECT_COARSE, Verdict.REJECT_COARSE, Verdict.ACCEPT, Verdict.REJECT_COARSE, Verdict.REJECT_COARSE).withIndex()) {
            val s = NoGpsFix.advance(st, NoGpsFix.usable(v), i * 60_000L, 3)
            assertFalse(s.inNoFix); assertFalse(s.recovered); st = s.state
        }
    }

    @Test
    fun `a still phone that gets a stale repeat or a duplicate is not in the no-GPS state`() {
        assertTrue(NoGpsFix.usable(Verdict.REJECT_STALE_REPEAT))
        assertTrue(NoGpsFix.usable(Verdict.REJECT_DUPLICATE))
        assertTrue(NoGpsFix.usable(Verdict.ACCEPT_OLDER))
        assertTrue(NoGpsFix.usable(Verdict.REJECT_TELEPORT))
        assertFalse(NoGpsFix.usable(null))
        assertFalse(NoGpsFix.usable(Verdict.REJECT_COARSE))
    }

    @Test
    fun `the number of cycles is a setting, zero turns the state off`() {
        var st = NoGpsFix.State()
        repeat(10) { st = NoGpsFix.advance(st, false, it * 1000L, 0).state }
        assertFalse(NoGpsFix.advance(st, false, 99_000L, 0).inNoFix)
        var five = NoGpsFix.State()
        var last = NoGpsFix.advance(five, false, 0L, 5)
        for (i in 1..3) last = NoGpsFix.advance(last.state, false, i * 1000L, 5)
        assertFalse(last.inNoFix)
        assertTrue(NoGpsFix.advance(last.state, false, 9000L, 5).inNoFix)
    }

    @Test
    fun `the status says no GPS since, with the state unknown, and it ranks above no network`() {
        assertEquals("unknown", StatusReport.stateOf("unknown"))
        assertEquals(StatusReport.NO_GPS_FIX, StatusReport.reasonOf(StatusReport.ReasonInput(noGpsFix = true)))
        assertEquals(StatusReport.NO_GPS_FIX, StatusReport.reasonOf(StatusReport.ReasonInput(noGpsFix = true, noNetwork = true, still = true)))
        assertEquals(StatusReport.LOCATION_OFF, StatusReport.reasonOf(StatusReport.ReasonInput(noGpsFix = true, locationOff = true)))
        val st = StatusReport.Status(
            seq = 1, at = 5_000_000L, app = "x", state = "unknown", stillSince = 0L, lastFixAt = 4_000_000L, lastFixAccM = 10.0, declaredMs = 180_000L,
            nextNewsBy = 5_400_000L, mode = StatusReport.NORMAL, reason = StatusReport.NO_GPS_FIX, reasonSince = 4_500_000L, gasp = null, watch = null, fix = null, battery = null,
        )
        val back = StatusReport.fromJson(StatusReport.toJson(st))!!
        assertEquals("unknown", back.state)
        val sentence = StatusSentence.compose(back, 5_100_000L)
        assertEquals("status_no_gps_fix", sentence.key)
        assertEquals(StatusSentence.Kind.PROBLEM, sentence.kind)
        assertEquals(4_500_000L, (sentence.args.single() as StatusSentence.Arg.Time).ms)
    }

    @Test
    fun `the new gap reason has a plain day text and is not one of the soft late-timer kinds`() {
        assertEquals("there was no GPS signal", DayText.gapReason(GapReason.NO_GPS_FIX))
        assertFalse(GapReason.NO_GPS_FIX in GapReason.SOFT)
        assertEquals("reason unknown", DayText.gapReason("something_new")) // a reader still shows an unknown reason as unknown
    }

    /** A4 of docs/AUDIT-RECORDING.md: nothing is recorded in either case, so both count for "no GPS signal". */
    @Test
    fun `a non-GPS position refused because the GPS spoke recently is no usable check either`() {
        org.junit.Assert.assertFalse(NoGpsFix.usable(PositionAcceptance.Verdict.REJECT_NON_GPS_AFTER_GPS))
        org.junit.Assert.assertFalse(NoGpsFix.usable(PositionAcceptance.Verdict.REJECT_NON_GPS_MOVING))
        org.junit.Assert.assertTrue(NoGpsFix.usable(PositionAcceptance.Verdict.REJECT_DUPLICATE)) // a still phone, seen again at its place
        org.junit.Assert.assertTrue(NoGpsFix.usable(PositionAcceptance.Verdict.REJECT_STALE_REPEAT))
    }
}
