package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.ui.RefreshWait.Snapshot
import io.github.vipemee.hopmap.ui.RefreshWait.State
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshWaitTest {
    private val tap = 1_000_000_000L
    private val old = Snapshot(tap - 600_000L, 1.0, 2.0, null)

    private fun wait(at: Snapshot = old, synced: Boolean = true, canAsk: Boolean = true) = RefreshWait(tap, at, synced, canAsk, 60_000L, 330_000L)

    // --- R3: sending is not measuring (tap times and ages of 2026-12-29)

    @Test fun `a place sent 39 s ago but measured 265 s ago is not fresh`() {
        val sent = Snapshot(tap - 39_000L, 1.0, 2.0, null, placeAt = tap - 265_000L, checkAt = tap - 265_000L)
        assertEquals(State.WAITING, wait(sent).state)
        assertEquals(State.WAITING, wait(sent.copy(checkAt = 0L)).state) // the last check got nothing
        assertEquals(State.WAITING, wait(sent.copy(checkAt = null)).state) // an older version does not say
        assertEquals("state=WAITING place_age=265s check_age=265s news_age=39s", wait(sent).describe(tap))
        assertEquals("state=WAITING place_age=265s check_age=unknown news_age=39s", wait(sent.copy(checkAt = null)).describe(tap))
    }

    @Test fun `a still phone that was just checked needs no wait`() {
        val still = Snapshot(tap - 10_000L, 1.0, 2.0, null, placeAt = tap - 7_200_000L, checkAt = tap - 20_000L)
        assertEquals(State.FRESH, wait(still).state)
        assertTrue(wait(still).recentNews(tap))
    }

    @Test fun `news without a newer place or check does not end the wait`() {
        val sent = Snapshot(tap - 39_000L, 1.0, 2.0, null, placeAt = tap - 265_000L, checkAt = tap - 265_000L)
        val w = wait(sent)
        assertFalse(w.update(sent.copy(stamp = tap + 60_000L), true, tap + 70_000L))
        assertEquals(State.WAITING, w.state)
        assertTrue("a check of the same place is an answer", w.update(sent.copy(stamp = tap + 250_000L, checkAt = tap + 240_000L), true, tap + 260_000L))
        assertEquals(State.ARRIVED, w.state)
        // Never anything newer: said as it is.
        val v = wait(sent)
        v.update(sent.copy(stamp = tap + 60_000L), true, tap + 70_000L)
        assertTrue(v.expire(tap + 330_000L))
        assertEquals(BubbleLine.NO_NEWER_PLACE, BubbleLine.of(v, null, tap + 330_000L))
        // A refusal is still told at once.
        val r = wait(sent)
        r.update(sent.copy(stamp = tap + 60_000L, watch = "refused"), true, tap + 70_000L)
        assertEquals(State.REFUSED, r.state)
    }

    @Test fun `the last check is read from the status`() {
        fun at(check: String) = RefreshWait.snapshot(JSONObject("""{"geometry":{"coordinates":[2.0,1.0]},"properties":{"timestamp":"1970-01-01T00:00:10.000Z","hopmap_status":{"at":20000$check}}}""")).checkAt
        assertEquals(15_000L, at(""","lastCheckTs":15000,"lastCheckSrc":"gps""" + '"'))
        assertEquals(0L, at(""","lastCheckTs":15000,"lastCheckSrc":"none""" + '"'))
        assertEquals(null, at(""))
    }

    @Test fun recentDataNeedsNoWait() = assertEquals(State.FRESH, wait(old.copy(stamp = tap - 30_000L, placeAt = tap - 30_000L)).state)

    @Test fun theSameFileReadAgainIsNoNews() {
        val w = wait()
        assertFalse(w.update(old, true, tap + 20_000L))
        assertEquals(State.WAITING, w.state)
    }

    @Test fun anUnchangedPlaceSentAgainCountsAndHops() {
        val w = wait()
        assertTrue(w.update(old.copy(stamp = tap + 5_000L), true, tap + 20_000L))
        assertEquals(State.ARRIVED, w.state)
        // The next sends at the same place do not hop again; a move does.
        assertFalse(w.update(old.copy(stamp = tap + 25_000L), true, tap + 40_000L))
        assertTrue(w.update(Snapshot(tap + 45_000L, 1.1, 2.0, null), true, tap + 60_000L))
    }

    @Test fun aCacheNotYetReadIsNotTakenForNews() {
        val w = wait(synced = false)
        assertFalse(w.update(old, false, tap + 1_000L))
        // First reading: an older file than the cache, written well before the tap.
        assertFalse(w.update(old.copy(stamp = tap - 300_000L), true, tap + 20_000L))
        assertEquals(State.WAITING, w.state)
        assertTrue(w.update(old.copy(stamp = tap + 30_000L), true, tap + 40_000L))
    }

    @Test fun givesUpAfterTheTimeoutButStillTakesALateAnswer() {
        val w = wait()
        assertFalse(w.expire(tap + 329_000L))
        assertTrue(w.expire(tap + 330_000L))
        assertEquals(State.NO_ANSWER, w.state)
        assertTrue(w.update(old.copy(stamp = tap + 800_000L), true, tap + 820_000L))
        assertEquals(State.ARRIVED, w.state)
    }

    @Test fun refusalStopsTheWait() {
        assertEquals(State.REFUSED, wait(old.copy(watch = "refused")).state)
        val w = wait()
        assertFalse(w.update(old.copy(stamp = tap + 5_000L, watch = "refused"), true, tap + 20_000L))
        assertEquals(State.REFUSED, w.state)
    }

    @Test fun withoutARequestThereIsNoWait() = assertEquals(State.NOT_ASKED, wait(canAsk = false).state)

    @Test fun snapshotTakesTheLaterOfPositionAndStatus() {
        val f = JSONObject("""{"geometry":{"coordinates":[2.0,1.0]},"properties":{"timestamp":"1970-01-01T00:00:10.000Z","hopmap_status":{"at":20000,"watch":{"state":"active"}}}}""")
        assertEquals(Snapshot(20_000L, 1.0, 2.0, "active", placeAt = 10_000L), RefreshWait.snapshot(f))
    }

    @Test fun aHeartbeatDoesNotMakeThePlaceRecent() {
        val f = JSONObject("""{"geometry":{"coordinates":[2.0,1.0]},"properties":{"timestamp":"1970-01-01T00:00:10.000Z","last_fix_ts":"1970-01-01T00:00:15.000Z","replaced_timestamp":"1970-01-01T00:10:00.000Z"}}""")
        assertEquals(Snapshot(600_000L, 1.0, 2.0, null, placeAt = 15_000L), RefreshWait.snapshot(f))
    }

    @Test fun newsWithoutANewerPlaceGivesTheTimeOfThePlace() {
        val w = wait()
        assertTrue(w.update(old.copy(stamp = tap + 5_000L, placeAt = tap - 600_000L), true, tap + 20_000L))
        assertEquals(tap - 600_000L, w.olderPlaceMs)
        w.update(old.copy(stamp = tap + 60_000L, placeAt = tap + 58_000L), true, tap + 70_000L)
        assertEquals(null, w.olderPlaceMs)
        // Already fresh at the tap: the same.
        assertEquals(tap - 600_000L, wait(old.copy(stamp = tap - 5_000L, placeAt = tap - 600_000L)).olderPlaceMs)
        assertEquals(null, wait(old.copy(stamp = tap - 5_000L, placeAt = tap - 20_000L)).olderPlaceMs)
    }
}
