package io.github.vipemee.hopmap.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** CR-B9: the safety-net alarm set while a due slot runs aims at the next slot, not at "now + 1 s". */
class CrB9SlotAlarmTest {
    private val interval = 300_000L
    private val now = 1_797_000_120_000L // 2 minutes into a 5-minute slot

    @Test fun `a due slot that the caller runs is not re-armed 1 s later`() {
        val due = 1_797_000_000_000L
        val t = UploadPacer.alarmSlotTime(due, now, interval, slotRunning = true)
        assertEquals(UploadPacer.nextSlotAfter(now, interval), t)
        assert(t > now + 1_000L)
    }

    @Test fun `a due slot nobody runs keeps its time (the alarm fires at once)`() {
        val due = 1_797_000_000_000L
        assertEquals(due, UploadPacer.alarmSlotTime(due, now, interval, slotRunning = false))
    }

    @Test fun `a future slot is unchanged`() {
        val future = now + 60_000L
        assertEquals(future, UploadPacer.alarmSlotTime(future, now, interval, slotRunning = true))
    }
}
