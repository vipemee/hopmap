package io.github.vipemee.hopmap.location

import io.github.vipemee.hopmap.sync.CycleDecision
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** OC3: one cycle at a time, and nobody waits for ever. */
class CycleLockTest {
    private val lock = CycleLock()

    @Test fun `never two at once, and each one gets its turn`() = runBlocking {
        val inside = AtomicInteger(); val most = AtomicInteger(); val runs = AtomicInteger()
        withTimeout(20_000L) {
            (1..20).map {
                async(Dispatchers.IO) {
                    lock.alone(15_000L) {
                        most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                        delay(5L)
                        inside.decrementAndGet(); runs.incrementAndGet()
                    }
                }
            }.awaitAll()
        }
        assertEquals(1, most.get())
        assertEquals(20, runs.get())
    }

    @Test fun `the wait has an end, and a holder that is stopped or fails gives the lock back`() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val stuck = launch(Dispatchers.IO) { lock.alone(0L) { entered.complete(Unit); delay(60_000L) } }
        entered.await()
        assertNull(lock.alone(50L) { "not run" })
        stuck.cancelAndJoin()
        assertEquals("run", lock.alone(50L) { "run" })
        runCatching { lock.alone(50L) { error("failed") } }
        assertEquals(false, lock.alone(50L) { waited -> waited })
    }

    @Test fun `a caller stopped at the very moment it gets the lock does not keep it`() = runBlocking {
        repeat(300) {
            val entered = CompletableDeferred<Unit>()
            val go = CompletableDeferred<Unit>()
            val holder = launch(Dispatchers.Default) { lock.alone(0L) { entered.complete(Unit); go.await() } }
            entered.await()
            val waiter = launch(Dispatchers.Default) { lock.alone(5_000L) { } }
            delay(1L)
            go.complete(Unit); waiter.cancelAndJoin(); holder.join()
            assertEquals("free again", lock.alone(0L) { "free again" })
        }
    }

    @Test fun `a cycle that fails tells the map nothing new, whatever the one before gave`() = runBlocking {
        lock.alone(0L) { lock.noteStored(true) }
        val entered = CompletableDeferred<Unit>()
        val cycle = launch(Dispatchers.IO) { lock.alone(0L) { entered.complete(Unit); delay(300L) } }
        entered.await()
        val joined = lock.aloneOrJoin(5_000L) { "own" }
        assertNull(joined.value); assertFalse(joined.fresh)
        cycle.join()
    }

    @Test fun `the map takes the position of the running cycle without waiting for its end`() = runBlocking {
        val measured = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val cycle = launch(Dispatchers.IO) { lock.alone(0L) { entered.complete(Unit); measured.await(); lock.noteStored(true); delay(60_000L) } }
        entered.await()
        val late = lock.aloneOrJoin(50L) { "own" }
        assertNull(late.value); assertFalse(late.fresh) // the time is up, nothing new
        measured.complete(Unit)
        val joined = withTimeout(5_000L) { lock.aloneOrJoin(4_000L) { "own" } }
        assertNull(joined.value); assertTrue(joined.fresh)
        cycle.cancelAndJoin()
        val own = lock.aloneOrJoin(50L) { "own" }
        assertEquals("own", own.value); assertTrue(own.fresh)
    }

    @Test fun `C2, a late cycle that nobody ran is no duplicate, a second delivery is`() {
        val t = 1_800_000_000_000L
        // the service planned a check 15 s after the last one, and is 26 s late
        assertFalse(CycleDecision.duplicate(lastCycleMs = t, fixDueBeforeMs = t + 15_000L, nowMs = t + 41_000L, dedupeMs = 60_000L))
        // the other alarm of the same moment: the cycle has just run, the next one is planned
        assertTrue(CycleDecision.duplicate(t + 41_000L, t + 56_000L, t + 42_000L, 60_000L))
        // read just before the first alarm began its cycle: that cycle is after the due time
        assertTrue(CycleDecision.duplicate(t + 41_000L, t + 15_000L, t + 42_000L, 60_000L))
        assertFalse(CycleDecision.duplicate(t, t + 900_000L, t + 61_000L, 60_000L)) // long ago: as before
        assertTrue(CycleDecision.duplicate(t, 0L, t + 5_000L, 60_000L)) // no due time known: as before
    }
}
