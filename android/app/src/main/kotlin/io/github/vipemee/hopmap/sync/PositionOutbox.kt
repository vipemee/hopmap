package io.github.vipemee.hopmap.sync

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile

/**
 * Offline queue of positions (ADR 15): if the WebDAV backend (Murena) is temporarily
 * unavailable (network down, server down), the position is stored locally and re-sent in
 * chronological order as soon as the network is back, at the next foreground service cycle or
 * alarm wake-up.
 *
 * The queue lives in the encrypted local store (TraceStore, rows AES-GCM with a Keystore key);
 * points go back out MLS-encrypted via the usual publish. Each sent point is removed by its row
 * id, so a point queued during a flush is never lost (the old load-all / rewrite-rest was racy).
 */
object PositionOutbox {

    private const val TAG = "PositionOutbox"

    /**
     * MV5: the queued positions leave in BATCHES (one history file per [batchMax] points), never one file per point: published
     * on their own, 20 points meant 20 history files, each one trying the names
     * HHMM-0, -1, -2 ... until a free one (quadratic: 251 of 424 requests of one day were 412 answers).
     * [publish] writes one batch and throws on failure (the rest stays queued). Returns the number of points sent.
     */
    fun flushBatched(context: Context, batchMax: Int, publish: (points: List<String>) -> Unit): Int {
        if (DataMode.minimum(context)) return 0 // M3: they wait
        PublishSerializer.lock.lock()
        try {
            var sent = 0
            while (true) {
                val batch = SecureStore.pendingPositionBatch(context, batchMax.coerceAtLeast(1))
                if (batch.isEmpty()) break
                try {
                    publish(batch.map { it.second })
                } catch (e: Exception) {
                    LogFile.log(TAG, "batched flush stopped (class=${UploadFailure.classify(e).code}): ${LogFile.brief(e)}")
                    break
                }
                for ((id, _) in batch) SecureStore.removePendingPosition(context, id)
                sent += batch.size
            }
            if (sent > 0) LogFile.log(TAG, "$sent pending position(s) re-sent in batches")
            return sent
        } finally {
            PublishSerializer.lock.unlock()
        }
    }

    /** Number of positions pending upload. */
    fun pendingCount(context: Context): Int = SecureStore.pendingPositionCount(context)

    /** Adds a position to the queue (network unavailable). */
    fun enqueue(context: Context, geojson: String) {
        SecureStore.enqueuePendingPosition(context, geojson)
        val capped = SecureStore.capPendingQueue(context)
        if (capped != null) LogFile.log(TAG, "queue above its cap: the oldest points were thinned (${capped.first} -> ${capped.second}); the local trace keeps them all")
        LogFile.log(TAG, "position queued (total: ${pendingCount(context)})")
    }
}
