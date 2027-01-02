package io.github.vipemee.hopmap.sync

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.hopmap.location.MovementState
import io.github.vipemee.hopmap.location.PositionPolicy
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient

/**
 * The upload scheduler (A1-12, generalised by F9-1; pure rules in [UploadSchedule]).
 *
 * Recording and uploading are independent. GPS fixes keep their usual pace but are only RECORDED on
 * the phone (queued in the outbox); ALL network traffic (own position, queued history, members'
 * positions) happens on wall-clock-aligned slots of a fixed length: default 5 minutes, setting 1 to
 * 30 minutes, ON by default since F9. Per slot: a cheap check (hook for the watch request, F6,
 * [WatchCheck]: does nothing yet) and an upload ONLY when something new exists (queued filtered
 * points, a position newer than the last published one, a viewer-copy step due).
 *
 * Privacy side effect (A1-12): the write times no longer follow the movement. They do skip slots
 * with nothing new (owner decision F9: less traffic and less shared data wins).
 * Cost: what others see can be up to one slot late (see docs/UPLOAD-LAYOUT.md).
 */
object UploadPacer {

    private const val TAG = "UploadPacer"

    fun enabled(context: Context): Boolean = SecureStore.loadFixedUploadEnabled(context)

    /** Nothing to upload to (no account, so no group either): no slot wake-up is needed. */
    fun hasUploadTarget(context: Context): Boolean = SecureStore.loadAccount(context) != null

    private fun params(context: Context) = UploadSchedule.Params(
        baseMs = SecureStore.loadFixedUploadIntervalMs(context),
        groupVehicleMs = SecureStore.loadGroupVehicleUploadIntervalMs(context),
        nightEnabled = SecureStore.loadNightModeEnabled(context),
        nightAfterMs = SecureStore.loadNightAfterMs(context),
        nightMs = SecureStore.loadNightIntervalMs(context),
    )

    /** Slot length now (group live in vehicle state, night mode when it is on). */
    fun intervalMs(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        val state = MovementState.fromLabel(SecureStore.loadMovementClass(context))
        return UploadSchedule.effectiveIntervalMs(
            params(context),
            hasGroup = GroupSync.sharing(context).isNotEmpty(),
            vehicle = state == MovementState.VEHICLE,
            stillSinceMs = SecureStore.loadLyingSinceMs(context),
            nowMs = nowMs,
        )
    }

    /** The solo (account) upload interval: the group live shortcut does not apply to it. */
    private fun soloIntervalMs(context: Context, nowMs: Long): Long =
        UploadSchedule.effectiveIntervalMs(
            params(context), hasGroup = false, vehicle = false,
            stillSinceMs = SecureStore.loadLyingSinceMs(context), nowMs = nowMs,
        )

    /** The first slot boundary strictly after [nowMs]: slots are aligned on multiples of [intervalMs]. */
    fun nextSlotAfter(nowMs: Long, intervalMs: Long): Long = UploadSchedule.nextSlotAfter(nowMs, intervalMs)

    /**
     * CR-B9: the slot time the alarm aims at. While the caller runs a due slot ([slotRunning]), a stored slot time that is
     * already due would ask an alarm 1 s later (an extra wake-up per slot, while-idle quota in Doze): the next boundary is used.
     */
    fun alarmSlotTime(storedSlotMs: Long, nowMs: Long, intervalMs: Long, slotRunning: Boolean): Long =
        if (slotRunning && storedSlotMs <= nowMs) nextSlotAfter(nowMs, intervalMs) else storedSlotMs

    /** Time of the next slot (stored; initialised or repaired if missing or too far ahead). */
    fun nextSlot(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        val interval = intervalMs(context, nowMs)
        var t = SecureStore.loadNextUploadSlotTs(context)
        if (t <= 0L || t > nowMs + interval) {
            t = nextSlotAfter(nowMs, interval)
            SecureStore.saveNextUploadSlotTs(context, t)
        }
        return t
    }

    fun isDue(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        enabled(context) && nowMs >= nextSlot(context, nowMs)

    /** Records [geojson] for the next slot (only when there is a Murena account to back it up to). */
    fun defer(context: Context, geojson: String) {
        if (SecureStore.loadAccount(context) != null) PositionOutbox.enqueue(context, geojson)
    }

    /** One slot: check, then every upload and download of the cycle at once. Never throws. */
    suspend fun runSlot(context: Context) {
        val now = System.currentTimeMillis()
        // Next slot stored FIRST: a double alarm delivery or a crash cannot replay this slot.
        SecureStore.saveNextUploadSlotTs(context, nextSlotAfter(now, intervalMs(context, now)))
        if (NetBackoff.waiting(context, now)) {
            LogFile.log(TAG, "upload slot skipped: waiting after a connection error (${SecureStore.loadNetFailures(context)} in a row), no network use")
            NetBackoff.noteSkippedSlot()
            return
        }
        try {
            // F6 hook: the conditional watch-request check (If-None-Match) rides here. Nothing yet.
            WatchCheck.run(context)
            val current = io.github.vipemee.hopmap.location.OwnPosition.forUpload(context) // FB2: before the status, which tells its time
            StatusPublisher.publishSolo(context) // F10: only when changed or the promise runs out
            val account = SecureStore.loadAccount(context)
            var uploaded = false
            val minimum = DataMode.minimum(context) // M3: the position and the status only
            val backupDue = !minimum && SecureStore.loadHistoryBackupDue(context)
            val doPurge = !minimum && purgeDue(context, now)
            // The groups: members, keys and positions, then this phone's own. A failure there does not stop the rest.
            if (account != null) {
                val failure = GroupSync.roundAndPublish(context, current, always = true)
                if (failure != null) {
                    LogFile.log(TAG, "group slot error: ${LogFile.brief(failure)}")
                    if (failure is Exception) NetBackoff.noteFailure(context, failure, now)
                }
            }
            // CR-B3: a "Delete all my trace" whose server part failed is retried first, whatever else is due.
            if (account != null && ServerWipe.decode(SecureStore.loadServerWipePending(context)).isNotEmpty()) {
                try {
                    val dav = WebDavClient()
                    val base = dav.findAccountBase(account.server, DavCredentials.Account(account.login, account.appPassword))
                    SoloSync.prepare(context, dav, account, base, SecureStore.getOrCreateMemberId(context)).finishPendingWipe(context)
                } catch (e: Exception) {
                    if (UploadFailure.isCancellation(e)) throw e
                    LogFile.log(TAG, "pending server deletion not retried: ${LogFile.brief(e)}")
                }
            }
            if (account != null && UploadSchedule.soloDue(now, SecureStore.loadLastSoloUploadTs(context), soloIntervalMs(context, now))) {
                try {
                    val work = UploadSchedule.Work(
                        queuedPoints = !minimum && (backupDue || SecureStore.pendingPositionCount(context) > 0),
                        positionNewer = UploadSchedule.positionIsNewer(
                            current?.let { PositionPolicy.timestampMs(it) } ?: 0L,
                            SecureStore.loadLastPublishedTs(context),
                        ),
                        viewerCopyDue = io.github.vipemee.hopmap.pairing.Pairing.viewerCopyDue(context, now),
                    )
                    if (!UploadSchedule.needsUpload(work)) {
                        LogFile.log(TAG, "slot: nothing new, no upload")
                    } else {
                        val dav = WebDavClient()
                        val base = dav.findAccountBase(account.server, DavCredentials.Account(account.login, account.appPassword))
                        val solo = SoloSync.prepare(context, dav, account, base, SecureStore.getOrCreateMemberId(context))
                        val batch = if (minimum) emptyList() else SecureStore.pendingPositionBatch(context, SecureStore.loadFixedUploadBatchMax(context))
                        // B1-4: after a deterministic failure the history waits for its backoff (5, 10, 20, 60 min);
                        // the position, the viewer copy and the purge below do not depend on it.
                        val failures = SecureStore.loadUploadFailures(context)
                        val steps = UploadBackoff.parseSteps(SecureStore.loadUploadBackoffCsv(context))
                        val backedOff = UploadBackoff.waiting(failures, SecureStore.loadUploadLastFailureTs(context), now, steps)
                        var historyError: Exception? = null
                        var wrote = false
                        try {
                            if (backupDue && !backedOff) { solo.backupLocalTrace(context); SecureStore.saveHistoryBackupDue(context, false) }
                            wrote = solo.publishSlot(context, batch.map { it.second }, current, historyBackedOff = backedOff)
                            if (wrote) batch.forEach { SecureStore.removePendingPosition(context, it.first) }
                        } catch (e: Exception) {
                            historyError = e
                        }
                        // The server answered (any status) unless the history error is a network one: independent work goes on.
                        val reached = historyError == null || !UploadFailure.meansOffline(UploadFailure.classify(historyError))
                        if (reached) {
                            StatusPublisher.noteNetwork(context, true)
                            try {
                                if (doPurge) solo.purgeRetention(SecureStore.loadUserRetentionDays(context))
                                io.github.vipemee.hopmap.pairing.Pairing.resealViewerIfDue(context, solo)
                            } catch (e: Exception) {
                                LogFile.log(TAG, "viewer copy or purge skipped (class=${UploadFailure.classify(e).code}): ${LogFile.brief(e)}")
                            }
                        }
                        if (historyError != null) throw historyError
                        if (wrote || minimum) {
                            SecureStore.saveLastSoloUploadTs(context, now)
                            noteSuccess(context)
                            io.github.vipemee.hopmap.util.UsageStats.global.uploadSlot()
                            uploaded = true
                        }
                    }
                } catch (e: Exception) {
                    noteFailure(context, e, now)
                }
            }
            StatusPublisher.publishSolo(context) // B1-5: the reason is recomputed after the slot (a write only when it changed)
            LogFile.log(TAG, "upload slot done (uploaded=$uploaded, next slot in ${intervalMs(context, now) / 1000} s)")
        } catch (e: Exception) {
            LogFile.log(TAG, "upload slot skipped: ${LogFile.brief(e)}")
        }
    }

    /** A slot that wrote its history: the failure counters and the "uploads failing" state end (B1-4, B1-5). */
    internal fun noteSuccess(context: Context) {
        if (SecureStore.loadUploadFailures(context) > 0 || SecureStore.loadUploadFailingSince(context) > 0L) {
            LogFile.log(TAG, "uploads work again (failing since ${SecureStore.loadUploadFailingSince(context)}, ${SecureStore.loadUploadFailures(context)} failure(s))")
        }
        NetBackoff.reset(context, "upload worked")
        SecureStore.saveUploadFailures(context, 0)
        SecureStore.saveUploadFailingSince(context, 0L)
        SecureStore.saveUploadFailingDetail(context, "")
        StatusPublisher.noteNetwork(context, true)
    }

    /**
     * B1-1, B1-4, B1-5, B1-6: a slot failed. Only a network error means "no network"; a damaged remote file or a refusal
     * proves the server answered, starts the backoff, and sets the "uploads failing" state with its reason. One log line
     * with the class, so the log tells the three apart.
     */
    internal fun noteFailure(context: Context, e: Exception, nowMs: Long) {
        if (UploadFailure.isCancellation(e)) return // F3/F8: a cancelled job is no failure
        val kind = UploadFailure.classify(e)
        LogFile.log(TAG, "solo slot error (queue kept, class=${kind.code}): ${LogFile.brief(e)}")
        if (UploadFailure.meansOffline(kind)) {
            StatusPublisher.noteNetwork(context, false)
            NetBackoff.noteFailure(context, e, nowMs)
            return
        }
        StatusPublisher.noteNetwork(context, true) // the server answered
        val n = SecureStore.loadUploadFailures(context) + 1
        SecureStore.saveUploadFailures(context, n)
        SecureStore.saveUploadLastFailureTs(context, nowMs)
        if (SecureStore.loadUploadFailingSince(context) == 0L) {
            SecureStore.saveUploadFailingSince(context, nowMs)
            LogFile.log(TAG, "first upload failure: ${UploadFailure.verbAndCode(e)}") // F8: the verb and the HTTP code, once per failing period
        }
        SecureStore.saveUploadFailingDetail(context, UploadFailure.statusDetail(kind))
        val wait = UploadBackoff.delayMs(n, UploadBackoff.parseSteps(SecureStore.loadUploadBackoffCsv(context)))
        LogFile.log(TAG, "upload backoff: failure $n, the history waits ${wait / 60_000} min")
    }

    /** The cooperative retention purge lists the folders: once per purge interval (default 6 h), not per slot. */
    private fun purgeDue(context: Context, now: Long): Boolean {
        if (now - SecureStore.loadLastPurgeTs(context) < SecureStore.loadPurgeIntervalMs(context)) return false
        SecureStore.saveLastPurgeTs(context, now)
        return true
    }
}
