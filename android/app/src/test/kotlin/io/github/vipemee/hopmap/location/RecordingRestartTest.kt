package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.location.ServiceRestart.Decision
import io.github.vipemee.hopmap.location.ServiceRestart.Params
import io.github.vipemee.hopmap.location.ServiceRestart.State
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** R1: when the recording service is started again without the owner. */
class RecordingRestartTest {
    private val now = 1_000_000_000L
    private val p = Params(maxTries = 3, waitMs = 300_000L)

    private fun decide(
        s: State = State(), byAlarm: Boolean = true, running: Boolean = false, on: Boolean = true, fine: Boolean = true, background: Boolean = true,
        at: Long = now, key: String = "k", params: Params = p,
    ) = ServiceRestart.decide(s, key, byAlarm, running, on, fine, background, at, params)

    @Test fun `an update, a boot and the alarm start it while recording is on`() {
        assertEquals(ServiceStartCause.BOOT, BootReceiver.causeOf("android.intent.action.BOOT_COMPLETED"))
        assertEquals(ServiceStartCause.APP_UPDATED, BootReceiver.causeOf("android.intent.action.MY_PACKAGE_REPLACED"))
        assertNull(BootReceiver.causeOf("android.intent.action.PACKAGE_REPLACED")) // another app
        assertNull(BootReceiver.causeOf(null))
        assertEquals(Decision.START, decide(byAlarm = false))
        assertEquals(Decision.START, decide(byAlarm = true))
    }

    @Test fun `never when the owner stopped recording, nor a second time`() {
        for (byAlarm in listOf(true, false)) {
            assertEquals(Decision.RECORDING_OFF, decide(byAlarm = byAlarm, on = false))
            assertEquals(Decision.RUNNING, decide(byAlarm = byAlarm, running = true))
        }
    }

    @Test fun `not without location, or without location all the time`() {
        assertEquals(Decision.NO_PERMISSION, decide(fine = false))
        assertEquals(Decision.NO_PERMISSION, decide(background = false))
        assertEquals(Decision.NO_PERMISSION, decide(byAlarm = false, background = false))
    }

    @Test fun `refusals space the tries out, then end them, and the owner is told once`() {
        var s = State()
        var t = now
        val waits = ArrayList<Long>()
        var told = 0
        repeat(200) { // an alarm every minute
            if (decide(s, at = t) == Decision.START) {
                val after = ServiceRestart.afterTry(s, "k", false, t)
                if (ServiceRestart.justGaveUp(s, after, p)) told++
                waits += t - now
                s = after
            }
            t += 60_000L
        }
        assertEquals(listOf(0L, 300_000L, 900_000L), waits)
        assertEquals(1, told)
        assertEquals(Decision.GAVE_UP, decide(s, at = t))
        // A boot or an update tries anyway; a changed permission or battery setting gives the alarm new tries.
        assertEquals(Decision.START, decide(s, byAlarm = false, at = t))
        assertEquals(Decision.START, decide(s, at = t, key = "other"))
    }

    @Test fun `a service killed again and again is started at most every five minutes`() {
        val s = ServiceRestart.afterTry(State(), "k", true, now)
        assertEquals(0, s.refusals)
        assertEquals(Decision.TOO_SOON, decide(s, at = now + 299_000L))
        assertEquals(Decision.START, decide(s, at = now + 300_000L))
        assertEquals("a clock set back does not stop the tries", Decision.START, decide(s, at = now - 86_400_000L))
    }

    @Test fun `the setting 0 switches the alarm's tries off, silently`() {
        val off = Params(maxTries = 0)
        assertEquals(Decision.GAVE_UP, decide(params = off))
        assertFalse(ServiceRestart.justGaveUp(State(), State(1, now, "k"), off))
    }

    @Test fun `the tries survive the end of the process`() {
        val s = State(2, now, "true/true/false")
        assertEquals(s, ServiceRestart.decode(ServiceRestart.encode(s)))
        for (bad in listOf(null, "", "x;y;z", "1")) assertEquals(State(), ServiceRestart.decode(bad))
    }

    @Test fun `the new causes use the quiet notification channel`() {
        for (c in listOf(ServiceStartCause.BOOT, ServiceStartCause.APP_UPDATED, ServiceStartCause.ALARM)) {
            assertEquals(ServiceStartCause.CHANNEL_QUIET, ServiceStartCause.channelFor(c))
            assertEquals(c, ServiceStartCause.of(true, c.id))
        }
    }

    @Test fun `the alarm that started the loop recognizes its cycle, a service that never came does not answer`() = runBlocking {
        val c = ServiceCycles()
        val t = c.ticket()
        assertFalse(c.answered(t, 20L))
        assertTrue("a ticket wakes nothing", c.wake.tryReceive().isFailure)
        c.cycleBegins()
        assertTrue(c.answered(t, 20L))
        c.cycleEnds()
        assertTrue("also when the cycle is already over", c.answered(t, 20L))
    }
}
