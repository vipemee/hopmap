package io.github.vipemee.hopmap.location

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * OF-A1: the link between the sync alarm (which wakes the phone at the due time) and the recording loop of the foreground
 * service (whose own wait stops while the CPU sleeps). The alarm used to leave the cycle to the service and come back only
 * after a grace of up to 120 s; now it WAKES the loop with [poke], and keeps the CPU on until the cycle is over.
 */
class ServiceCycles {
    /** The number of cycles started so far. */
    private val started = MutableStateFlow(0L)
    private val busy = MutableStateFlow(false)

    /** Wake-ups for the loop; conflated: several alarms in a row are one wake-up. */
    val wake = Channel<Unit>(Channel.CONFLATED)

    fun cycleBegins() {
        wake.tryReceive() // a wake-up that asked for this very cycle is used up
        busy.value = true
        started.value = started.value + 1
    }

    fun cycleEnds() { busy.value = false }

    /** R1: a ticket for [answered] without waking anything: the loop is about to be started. */
    fun ticket(): Long = started.value

    /** Asks the loop to run its due cycle now; returns the ticket for [answered]. */
    fun poke(): Long {
        val t = started.value
        wake.trySend(Unit)
        return t
    }

    /** True when the loop started a cycle since [ticket], or was already in one, within [timeoutMs]. */
    suspend fun answered(ticket: Long, timeoutMs: Long): Boolean {
        if (busy.value) return true
        return withTimeoutOrNull(timeoutMs) { started.first { it > ticket } } != null
    }

    /** Waits until the running cycle is over, at most [timeoutMs]. */
    suspend fun idle(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { busy.first { !it } }
    }
}
