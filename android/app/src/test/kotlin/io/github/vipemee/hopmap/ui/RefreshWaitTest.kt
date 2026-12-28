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

    @Test fun recentDataNeedsNoWait() = assertEquals(State.FRESH, wait(old.copy(stamp = tap - 30_000L)).state)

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
