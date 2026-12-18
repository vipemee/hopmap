package io.github.vipemee.hopmap.store

/**
 * CR-B1: what to do with the wrapped data key of the trace database when it is opened. Pure.
 *
 * The old code made a NEW data key and wrote it over the stored one whenever the unwrap failed,
 * for ANY reason. One transient Keystore error at process start was then enough to make every
 * stored row (trace, raw, days, places, parking, queue) unreadable for good. Now a stored key is
 * never overwritten while it may still be unwrapped later: the open fails and is retried at the
 * next access. Only when the Keystore key that wraps it is certainly gone (its alias is absent,
 * so nothing can ever unwrap it again) is the stored key put aside (kept for diagnostics) and a
 * new one created.
 */
object DataKeyPolicy {

    enum class Decision {
        /** The stored key unwrapped: use it. */
        USE,
        /** No key stored yet (new database): create one and store it. */
        CREATE,
        /** A key is stored but cannot be unwrapped now: do not open, do not touch the stored key, retry later. */
        FAIL,
        /** A key is stored but its Keystore wrapping key no longer exists: keep the old row under another name, create a new key. */
        RETIRE_AND_CREATE,
    }

    /**
     * @param hasWrapped a "dk" row exists
     * @param unwrapped the unwrapped key bytes (null when the unwrap failed)
     * @param wrappingKeyPresent whether the Keystore alias exists: true, false, or null when the Keystore could not be asked
     */
    fun decide(hasWrapped: Boolean, unwrapped: ByteArray?, wrappingKeyPresent: Boolean?): Decision = when {
        !hasWrapped -> Decision.CREATE
        unwrapped != null && unwrapped.size == 32 -> Decision.USE
        wrappingKeyPresent == false -> Decision.RETIRE_AND_CREATE
        else -> Decision.FAIL // present, unknown, or a key of the wrong size: never overwrite
    }

    /** The meta key under which a retired wrapped key is kept. */
    fun retiredName(nowMs: Long): String = "dk_lost_$nowMs"
}

/** CR-B1: the trace database is not opened because its data key cannot be unwrapped now (retried at the next access). */
class TraceKeyUnavailableException(message: String) : IllegalStateException(message)
