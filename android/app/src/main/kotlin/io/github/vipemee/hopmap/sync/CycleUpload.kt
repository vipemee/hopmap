package io.github.vipemee.hopmap.sync

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.hopmap.location.CycleResult
import io.github.vipemee.hopmap.pairing.Pairing
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient

/**
 * OC2: what a recording cycle sends, for every caller: nothing now when uploads have their own schedule (the point waits for the next slot),
 * else the position to the groups, then the trace to the account's private folder; what cannot be sent waits in the queue.
 */
class CycleUpload(private val tag: String) {
    private var solo: SoloSync? = null

    /** Never throws, except when it is cancelled (the point is in the queue then). */
    fun send(context: Context, r: CycleResult) {
        val geojson = r.geojson
        val current = r.current
        if (!r.accepted || geojson == null || current == null) {
            LogFile.log(tag, if (geojson == null) "nothing to queue (no position this cycle)" else "cycle OK (fix not accepted: kept in the raw trace only, nothing recorded or uploaded)")
            return
        }
        if (r.error != null) { PositionOutbox.enqueue(context, geojson); return }
        try {
            // A1-12 fixed schedule: no network in the cycle; the point waits for the next upload slot (run by the sync alarm).
            if (UploadPacer.enabled(context) || (SecureStore.loadAccount(context) != null && NetBackoff.waiting(context))) {
                for (t in r.toUpload) UploadPacer.defer(context, t)
                LogFile.log(tag, "cycle OK (recorded; uploaded at the next fixed slot)")
                return
            }
            // The groups first: they see the latest position at every cycle.
            val failure = GroupSync.roundAndPublish(context, current)
            LogFile.log(tag, if (failure == null) "groups OK" else "groups: ${LogFile.brief(failure)}")
            // Then the personal trace, in the private folder of the account when there is one.
            val s = keepFolder(context)
            if (s != null) {
                s.publishPosition(context, geojson, currentGeojson = current)
                if (DataMode.minimum(context)) StatusPublisher.publishSolo(context) // M3: it carries the position
                else s.purgeRetention(SecureStore.loadUserRetentionDays(context))
                Pairing.resealViewerIfDue(context, s)
            }
            LogFile.log(tag, if (s != null) "cycle OK (solo, trace in the private folder)" else "cycle OK (local only)")
        } catch (e: Exception) {
            // No network: the position goes to the local queue, sent later.
            LogFile.log(tag, "cycle error (position queued): ${e.message}")
            NetBackoff.noteFailure(context, e)
            PositionOutbox.enqueue(context, geojson)
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
    }

    /** For a caller that is the only one awake (the alarm) after a cycle without a position to send: the queue, the old days, the groups. */
    fun upkeep(context: Context) {
        try {
            keepFolder(context)?.let {
                if (!DataMode.minimum(context)) it.purgeRetention(SecureStore.loadUserRetentionDays(context))
                Pairing.resealViewerIfDue(context, it)
            }
        } catch (e: Exception) {
            LogFile.log(tag, "upkeep: ${LogFile.brief(e)}")
        }
        GroupSync.round(context)?.let { LogFile.log(tag, "groups: ${LogFile.brief(it)}") }
    }

    /** The private folder, once what waited offline is in it: history only, an unchecked point never replaces the shown position. MV5: in batches. */
    private fun keepFolder(context: Context): SoloSync? {
        val account = SecureStore.loadAccount(context) ?: return null
        val s = solo ?: WebDavClient().let { dav ->
            val base = dav.findAccountBase(account.server, DavCredentials.Account(account.login, account.appPassword))
            SoloSync.prepare(context, dav, account, base, SecureStore.getOrCreateMemberId(context)).also { solo = it }
        }
        PositionOutbox.flushBatched(context, SecureStore.loadFixedUploadBatchMax(context)) { pts -> s.publishSlot(context, pts, null) }
        return s
    }
}
