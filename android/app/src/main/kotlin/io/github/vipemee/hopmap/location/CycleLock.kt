package io.github.vipemee.hopmap.location

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * OC3: one recording cycle at a time, whoever asks: the service, the sync alarm or the refresh of the map. They share the fix, the movement
 * state, the step count and the acceptance rule; two at once gave each other half of the evidence.
 *
 * Held while a cycle measures, judges, stores and plans the next check; never during an upload, so that a slow network delays no measurement.
 * Nobody waits for the service, for the alarm or for the network while holding it, and every wait for it has a limit: no deadlock.
 */
class CycleLock {
    private val mutex = Mutex()

    /** Whether the cycle that holds the lock has stored its position. */
    @Volatile private var stored = false

    /** Runs [block] alone; it learns whether it had to wait. Null = the lock was not free within [waitMs]: nothing was run. */
    suspend fun <T : Any> alone(waitMs: Long, block: suspend (waited: Boolean) -> T): T? {
        val waited = !mutex.tryLock()
        if (waited) {
            var mine = false // kept apart: a lock taken just when the time is up must not be lost
            try {
                withTimeoutOrNull(waitMs) { mutex.lock(); mine = true }
            } catch (e: Throwable) { // stopped at the very moment it got the lock
                if (mine) mutex.unlock()
                throw e
            }
            if (!mine) return null
        }
        accepted = false
        return try { block(waited) } finally { stored = false; mutex.unlock() }
    }

    @Volatile private var accepted = false

    /** The cycle that holds the lock knows its position, [accepted] or not: who only wants to see it need not wait longer. */
    fun noteStored(accepted: Boolean) { this.accepted = accepted; stored = true }

    /** [value]: what the block gave; null = another cycle was running, and [fresh] says whether it brought a position in time. */
    class Joined<T : Any>(val value: T?, val fresh: Boolean)

    /** For the map: runs [block] alone when no cycle runs, else waits at most [waitMs] for the position of the running one. */
    suspend fun <T : Any> aloneOrJoin(waitMs: Long, block: suspend () -> T): Joined<T> {
        if (mutex.tryLock()) return try { accepted = false; Joined(block(), true) } finally { stored = false; mutex.unlock() }
        val known = withTimeoutOrNull(waitMs) { while (mutex.isLocked && !stored) delay(100L); true }
        return Joined(null, known == true && accepted)
    }
}
