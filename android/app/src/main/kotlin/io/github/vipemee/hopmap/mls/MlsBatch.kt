package io.github.vipemee.hopmap.mls

import io.github.vipemee.pond.MlsStateNotSavedException

/**
 * CR-I1: the MLS state is written once for several encryptions instead of after each one. CR-B5 stays true: what [batch] returns was encrypted
 * with keys that the state ON THE DISK already counts as used, so an app that stops at any moment never uses a message key twice. If the state
 * cannot be saved, [batch] throws and its result must not exist anywhere.
 *
 * Other threads may use the same engine meanwhile. Their call saves at once, and that newer state covers the batch too.
 */
class MlsBatch(private val save: (ByteArray) -> Unit) {
    private val depth = ThreadLocal<Int>()

    /** The newest state that is not on the disk. Read and written under the lock of the engine only. */
    private var unsaved: ByteArray? = null

    /** The persister of the engine: called after every change, under the engine's lock. */
    fun persist(state: ByteArray) {
        unsaved = state
        if ((depth.get() ?: 0) == 0) saveNow()
    }

    private fun saveNow() {
        val state = unsaved ?: return
        save(state)
        unsaved = null
    }

    /** [engine]: the engine whose persister this is; its methods are synchronized on itself. Nothing may be sent inside [work]. */
    fun <T> batch(engine: Any, work: () -> T): T {
        val outer = depth.get() ?: 0
        depth.set(outer + 1)
        val result = try { work() } finally { if (outer == 0) depth.remove() else depth.set(outer) }
        if (outer == 0) synchronized(engine) {
            try { saveNow() } catch (e: Exception) { throw MlsStateNotSavedException(e) }
        }
        return result
    }
}
