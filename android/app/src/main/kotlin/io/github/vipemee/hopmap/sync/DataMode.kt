package io.github.vipemee.hopmap.sync

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.pairing.Pairing
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import kotlin.concurrent.withLock

/**
 * M3: what this phone sends to its own folder on Murena.
 *  - [FULL]: the position, the status, the history and, for a paired desktop app, the copy of the trace (and days, parking by their switches);
 *  - [MINIMUM]: the position (pos.bin), the status (status.sealed) and the check for a watch request, nothing else.
 * The phone records the same in both. The groups do not depend on it.
 */
object DataMode {
    const val FULL = "full"
    const val MINIMUM = "minimum"

    /** The copies on Murena that MINIMUM no longer updates. */
    val COPIES = listOf("keystore.sealed", "hist", SoloSync.VIEWER_DELTA_FOLDER, DaysUpload.DAYS_FOLDER, DaysUpload.PARKING_FILE, ServerWipe.STEP_VIEWER_BASE)

    /** Absent or unknown = full. */
    fun read(value: String?): String = if (value == MINIMUM) MINIMUM else FULL

    fun of(context: Context): String = read(SecureStore.loadDataMode(context))
    fun minimum(context: Context): Boolean = of(context) == MINIMUM

    /**
     * Nothing is deleted unless [deleteCopies] (the owner's explicit choice); what cannot be deleted now is retried by the upload slots.
     * Off the main thread. Returns false when a deletion still waits.
     */
    fun toMinimum(context: Context, deleteCopies: Boolean): Boolean {
        val account = SecureStore.loadAccount(context)
        val pending = ServerWipe.decode(SecureStore.loadServerWipePending(context))
        val wipe = if (deleteCopies && account != null) ServerWipe.ALL_STEPS.filter { it in pending || it in COPIES } else pending
        // One write: a kill now loses neither the mode nor the deletion that was asked.
        SecureStore.saveDataMode(context, MINIMUM, ServerWipe.encode(wipe))
        SecureStore.logEvent(context, "data_mode", MINIMUM)
        if (!deleteCopies || account == null) return true
        return try {
            val dav = WebDavClient()
            val base = dav.findAccountBase(account.server, DavCredentials.Account(account.login, account.appPassword))
            val solo = SoloSync.prepare(context, dav, account, base, SecureStore.getOrCreateMemberId(context))
            // An upload that began in FULL ends first; the ones after it see the new mode.
            PublishSerializer.lock.withLock { Pairing.copyLock.withLock { solo.finishPendingWipe(context) } }
        } catch (e: Exception) {
            LogFile.log("DataMode", "copies not deleted yet, retried at the next slot: ${LogFile.brief(e)}")
            false
        }
    }

    /**
     * The points recorded meanwhile wait in the queue; the copies for the desktop app are written again as a whole. Off the main thread.
     * A deletion that was asked for and still waits goes first: until then no copy and no history is written, so it never takes a new one away.
     */
    fun toFull(context: Context) {
        PublishSerializer.lock.withLock { Pairing.copyLock.withLock {
            // The whole copy replaces the old one: an empty one in between would count as written and hold the whole one back.
            if (SecureStore.loadViewerPassphrase(context) != null) {
                val pending = ServerWipe.decode(SecureStore.loadServerWipePending(context))
                if (ServerWipe.STEP_VIEWER_BASE in pending) SecureStore.saveServerWipePending(context, ServerWipe.encode(pending - ServerWipe.STEP_VIEWER_BASE))
            }
            val st = DaysUpload.State.fromJson(SecureStore.loadDaysUploadState(context))
            SecureStore.saveDaysUploadState(context, DaysUpload.State(0L, st.months.mapValues { it.value.first to "" }, st.parkingSeq, st.parkingSig?.let { "" }).toJson())
            SecureStore.saveDaysUploadRefreshedAt(context, 0L)
            DaysUploadRunner.markDirty(context)
            SecureStore.saveViewerResealedAt(context, 0L)
            SecureStore.saveViewerLastUploadAt(context, 0L)
            SecureStore.saveHistLegacyChecked(context, false) // the folder may be gone
            SecureStore.saveDataMode(context, FULL)
        } }
        SecureStore.logEvent(context, "data_mode", FULL)
    }
}
