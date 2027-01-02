package io.github.vipemee.hopmap.sync

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.DaysRepository
import io.github.vipemee.hopmap.days.ParkingRecorder
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import kotlin.concurrent.withLock

/**
 * FX-D: the Android side of [DaysUpload]. It rides the F9 upload slots (called from the same places as the viewer copy,
 * through `Pairing.resealViewerIfDue`) and never opens a connection of its own outside a slot, except to remove files
 * the owner asked to remove ("Forget", switching off).
 */
object DaysUploadRunner {
    private const val TAG = "DaysUpload"

    fun settings(context: Context) = DaysUpload.Settings(
        daysEnabled = SecureStore.loadDaysUploadEnabled(context),
        parkingEnabled = SecureStore.loadParkingUploadEnabled(context),
        minIntervalMs = SecureStore.loadDaysUploadMinIntervalMs(context),
        padBucket = SecureStore.loadPadBucketTrace(context),
    )

    /** Marks that something may have changed; the next slot looks (no network, no disk read of the trace). */
    fun markDirty(context: Context) = SecureStore.saveDaysUploadDirty(context, true)

    /**
     * Cheap test for the slot decision (no I/O besides the preferences): is there anything to do? Removal of remote files
     * is always due; a write is due when something changed, or once per interval to pick up the rebuilt days.
     */
    fun due(context: Context, nowMs: Long): Boolean {
        val s = settings(context)
        val st = DaysUpload.State.fromJson(SecureStore.loadDaysUploadState(context))
        if ((!s.daysEnabled && st.months.isNotEmpty()) || (!s.parkingEnabled && st.parkingSig != null)) return true
        // M3: nothing is written in MINIMUM; a parking place the owner forgets still goes.
        if (DataMode.minimum(context)) return st.parkingSig != null && SecureStore.loadDaysUploadDirty(context) && ParkingRecorder.latest(context) == null
        if (!s.daysEnabled && !s.parkingEnabled) return false
        val pass = SecureStore.loadViewerPassphrase(context) ?: return false
        if (DaysUpload.sealOutdated(st, SecureStore.viewerSeal(context, pass).version, s.daysEnabled, s.parkingEnabled)) return true // CR-X3
        val dirty = SecureStore.loadDaysUploadDirty(context)
        if (s.parkingEnabled && dirty) return true
        // Days: never more than one write per interval; inside it the check costs nothing.
        return s.daysEnabled && nowMs - st.lastWriteMs >= s.minIntervalMs &&
            (dirty || nowMs - SecureStore.loadDaysUploadRefreshedAt(context) >= s.minIntervalMs)
    }

    /** One upload slot of the feature. Never throws. */
    fun run(context: Context, solo: SoloSync, nowMs: Long = System.currentTimeMillis()): Unit = io.github.vipemee.hopmap.pairing.Pairing.copyLock.withLock {
        try {
            val s = settings(context)
            val st = DaysUpload.State.fromJson(SecureStore.loadDaysUploadState(context))
            if (!s.daysEnabled && !s.parkingEnabled && !st.hasRemote) { SecureStore.saveDaysUploadDirty(context, false); return@withLock }
            val deletionWaits = ServerWipe.decode(SecureStore.loadServerWipePending(context)).isNotEmpty() // it would take a new file away
            val pass = if (DataMode.minimum(context) || deletionWaits) null else SecureStore.loadViewerPassphrase(context) // without it nothing is written, only deleted
            val store = SecureStore.daysStore(context)
            if (s.daysEnabled && pass != null && nowMs - SecureStore.loadDaysUploadRefreshedAt(context) >= s.minIntervalMs) {
                DaysRepository.refresh(context, store, nowMs) // the days are otherwise rebuilt only when a screen opens
                SecureStore.saveDaysUploadRefreshedAt(context, nowMs)
            }
            val days = if (s.daysEnabled) DaysRepository.loadSummaries(store, DaysRepository.mergeTolMs(context)) else emptyList()
            val parking = if (s.parkingEnabled) ParkingRecorder.latest(context) else null
            val r = DaysUpload.sync(solo.webdav, solo.credentials, solo.rootUrl, pass?.let { SecureStore.viewerSeal(context, it) }, s, days, parking, st, nowMs, PhaseUpload.parkingTripStarts(context))
            SecureStore.saveDaysUploadState(context, r.state.toJson())
            // A failed request stays dirty so the next slot retries; a deferred month waits for its interval (see [due]).
            SecureStore.saveDaysUploadDirty(context, r.failures > 0)
            if (r.written.isNotEmpty() || r.deleted.isNotEmpty() || r.failures > 0)
                LogFile.log(TAG, "written=${r.written.size} deleted=${r.deleted.size} deferred=${r.deferred} failures=${r.failures}")
        } catch (e: Exception) {
            LogFile.log(TAG, "slot failed: ${LogFile.brief(e)}")
        }
    }

    /**
     * Best-effort immediate removal after "Forget" or a switch turned off (off the main thread): opens the solo folder
     * and runs [run]. When there is no account or no network nothing happens now; the next slot does it (the state still
     * says the file exists, so [due] is true).
     */
    fun runNow(context: Context) {
        try {
            val account = SecureStore.loadAccount(context) ?: return
            val dav = WebDavClient()
            val base = dav.findAccountBase(account.server, DavCredentials.Account(account.login, account.appPassword))
            val solo = SoloSync.prepare(context, dav, account, base, SecureStore.getOrCreateMemberId(context))
            run(context, solo)
        } catch (e: Exception) {
            LogFile.log(TAG, "immediate removal postponed to the next slot: ${LogFile.brief(e)}")
        }
    }

    /** After "Forget" or a switch turned off (off the main thread): removes at once what is due, best effort. */
    fun runNowIfDue(context: Context) { if (due(context, System.currentTimeMillis())) runNow(context) }

    /** Unpair and "Delete all my trace": every remote file of the feature goes, and its memory with it. */
    fun removeAll(context: Context, solo: SoloSync) {
        val st = DaysUpload.State.fromJson(SecureStore.loadDaysUploadState(context))
        SecureStore.saveDaysUploadState(context, DaysUpload.removeAll(solo.webdav, solo.credentials, solo.rootUrl, st).toJson())
    }
}
