package io.github.vipemee.hopmap.sync

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.mls.GroupRepository
import io.github.vipemee.hopmap.mls.InviteLink
import io.github.vipemee.hopmap.mls.MlsEngines
import io.github.vipemee.hopmap.mls.MlsKmpEngine
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient

/**
 * Periodic background sync (ADR 14 adapted: no push in MVP) via AlarmManager
 * (framework — no androidx.work dependency): setAndAllowWhileIdle always, plus setAlarmClock (exact, fires
 * in Doze, shows the alarm icon) only while walking or in a vehicle and when the setting allows it (AlarmPolicy),
 * network constraint checked on wake-up. The receiver downloads the modified
 * MLS positions (ETags), applies the messages relayed in mls/, purges the cooperative
 * history, and — when sharing is active — records a fresh position (daemon mode).
 *
 * The wake-up interval is NOT fixed: it is the interval matching the detected movement
 * (vehicle / walking / stopped) from the user settings — the same rule as the foreground
 * loop, whether the app is open or not.
 */
class SyncReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SYNC) return
        LogFile.init(context)
        io.github.vipemee.hopmap.util.UsageStats.global.alarmWake()
        val appContext = context.applicationContext
        // goAsync FIRST, then EVERYTHING on IO: onReceive runs on the MAIN thread and must stay
        // disk-free — EncryptedSharedPreferences reads/writes there (enqueue, logEvent) were the
        // recurring StrictMode DiskRead/DiskWrite violations causing the ANR/lag.
        // goAsync also keeps the process alive until the sync coroutine finishes (Doze).
        val pendingResult = goAsync()
        // CR-B10: finish() at the receiver budget drops the broadcast's implicit wake lock while the cycle (engine init, fix,
        // uploads) often runs longer: a partial wake lock with a hard timeout (Advanced setting) keeps the CPU on until it ends.
        val wakeLock = arrayOfNulls<android.os.PowerManager.WakeLock>(1)
        val cycle = CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            wakeLock[0] = runCatching {
                (appContext.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "hopmap:sync-cycle")
                    .apply { setReferenceCounted(false); acquire(io.github.vipemee.hopmap.auth.MvSettings.ms(appContext, io.github.vipemee.hopmap.auth.MvSettings.CYCLE_WAKELOCK_S)) }
            }.getOrNull()
            try {
                // F5: what the stored schedule said BEFORE the safety net below touches it: when the
                // fix was due, and when this very alarm was meant to fire (its delivery delay).
                val receivedAt = System.currentTimeMillis()
                val fixDueBefore = SecureStore.loadNextFixDueTs(appContext)
                val alarmLateMs = (receivedAt - SecureStore.loadAlarmScheduledTs(appContext)).coerceAtLeast(0L)
                // Safety net scheduled FIRST, before ANY other disk/Keystore I/O: if the process
                // is killed mid-cycle (ANR "close"), the consumed alarm is already replaced.
                SyncScheduler.enqueue(appContext, slotRunning = UploadPacer.isDue(appContext))
                // OF-A1: a due cycle of a running service: wake its loop now, before the slot's network traffic (this receiver holds the
                // CPU on until the cycle is over). It used to be left to the sleeping loop until a grace of up to 120 s had passed.
                val wakeWaitMs = io.github.vipemee.hopmap.auth.MvSettings.ms(appContext, io.github.vipemee.hopmap.auth.MvSettings.SERVICE_WAKE_S)
                val cycles = io.github.vipemee.hopmap.location.LocationForegroundService.cycles
                var ticket = if (wakeWaitMs > 0L && CycleDecision.wakeService(io.github.vipemee.hopmap.location.LocationForegroundService.running, fixDueBefore, receivedAt)) cycles.poke() else null
                // A1-12 fixed upload schedule: the slot carries ALL network traffic, whether or
                // not the foreground service runs (its loop only records in that mode).
                if (UploadPacer.isDue(appContext)) {
                    UploadPacer.runSlot(appContext)
                    SyncScheduler.enqueue(appContext) // next slot
                }
                // The foreground service runs its own loop in this process: the alarm is only its
                // safety net (re-armed every service cycle). Running a second, concurrent cycle
                // here would duplicate GPS + network work.
                // F5-3: ...unless the service is OVERDUE. Its own wait runs on the uptime clock, which
                // stops in deep sleep, so a 15 to 30 minute wait can last for hours while the alarm,
                // which does wake the phone, used to do nothing here (found in the owner's night data).
                var trigger = io.github.vipemee.hopmap.location.GapReason.Trigger.ALARM
                val due = if (SecureStore.takeWatchJustGranted(appContext)) minOf(fixDueBefore, SecureStore.loadNextFixDueTs(appContext)) else fixDueBefore // F6: a lease just granted by the slot wants a fix now
                val serviceRunning = io.github.vipemee.hopmap.location.LocationForegroundService.running
                if (ticket == null && wakeWaitMs > 0L && CycleDecision.wakeService(serviceRunning, due, receivedAt)) ticket = cycles.poke()
                var unanswered = false
                if (ticket != null) {
                    if (cycles.answered(ticket, wakeWaitMs)) {
                        io.github.vipemee.hopmap.util.LogThrottles.alarm.pass("wake", SecureStore.loadLogThrottleMs(appContext))?.let { LogFile.log(TAG, "alarm: due cycle, recording loop woken (alarm ${alarmLateMs / 1000} s late)$it") }
                        cycles.idle(io.github.vipemee.hopmap.auth.MvSettings.ms(appContext, io.github.vipemee.hopmap.auth.MvSettings.CYCLE_WAKELOCK_S))
                        return@launch
                    }
                    unanswered = true
                    LogFile.log(TAG, "alarm: the recording loop did not answer in ${wakeWaitMs / 1000} s")
                }
                val action = CycleDecision.decide(
                    serviceRunning = serviceRunning,
                    paced = UploadPacer.enabled(appContext),
                    fixDueBeforeMs = due,
                    nowMs = receivedAt,
                    graceMs = if (unanswered) -1_000L else WatchMode.overdueGraceMs(appContext),
                )
                if (action == CycleDecision.Action.LEAVE_TO_SERVICE) {
                    // MV6: 255 of these in one log: the first is shown, the repeats are counted
                    io.github.vipemee.hopmap.util.LogThrottles.alarm.pass("leave", SecureStore.loadLogThrottleMs(appContext))?.let { LogFile.log(TAG, "alarm: foreground service running, cycle left to it$it") }
                    return@launch
                }
                if (action == CycleDecision.Action.RUN_SERVICE_OVERDUE) {
                    LogFile.log(TAG, "alarm: foreground service overdue by ${(receivedAt - fixDueBefore) / 1000} s, the alarm runs the cycle")
                    trigger = io.github.vipemee.hopmap.location.GapReason.Trigger.ALARM_SERVICE_OVERDUE
                }
                SecureStore.logEvent(appContext, "alarm_wake", "state=${SecureStore.loadMovementClass(appContext)} late=${alarmLateMs / 1000}s")
                val now = System.currentTimeMillis()
                SyncScheduler.checkRecordingGap(appContext, now, trigger, alarmLateMs)
                // Dedupe double delivery: the setAlarmClock and the setAndAllowWhileIdle
                // fallback can both fire — a second cycle right after the first is skipped.
                val sinceLast = now - SecureStore.loadLastCycleTs(appContext)
                if (sinceLast in 1 until WatchMode.dedupeMs(appContext)) {
                    LogFile.log(TAG, "duplicate alarm delivery skipped (${sinceLast / 1000} s since last cycle)")
                } else if (Heartbeat.isDue(appContext, now)) {
                    // Stopped motion: refresh the shared position's datetime WITHOUT a GPS
                    // fix (cheap PUT) — the heartbeat interval can be much shorter than the
                    // fix interval (separate user setting).
                    Heartbeat.publish(appContext)
                    SecureStore.saveNextHbDueTs(appContext, now + io.github.vipemee.hopmap.location.AdaptiveInterval.heartbeatNext(appContext))
                } else if (action == CycleDecision.Action.SLOT_ONLY) {
                    // A1-12: this wake-up was for an upload slot only (done above): no GPS fix.
                    // (F5: compared with the due time read BEFORE the safety net above, which used to
                    // push the due time forward and so made every alarm look "not due": the app
                    // closed never recorded a fix by alarm in the paced mode.)
                    LogFile.log(TAG, "alarm: upload slot only, next fix not due yet")
                } else if (UploadPacer.enabled(appContext)) {
                    // A1-12: record only; the point waits for the next upload slot.
                    SecureStore.saveLastCycleTs(appContext, now)
                    publishCurrentIfSharing(appContext, null, null, defer = true)
                    val state = io.github.vipemee.hopmap.location.MovementState.fromLabel(SecureStore.loadMovementClass(appContext))
                    val interval = io.github.vipemee.hopmap.location.AdaptiveInterval.next(appContext, state, SecureStore.loadIntervalTargets(appContext)).let { WatchMode.capInterval(appContext, it) }
                    SecureStore.saveLastIntervalMs(appContext, interval)
                    SecureStore.saveNextFixDueTs(appContext, now + interval)
                    CycleNotes.noteQuiet(appContext, state)
                } else {
                    runDaemonCycle(appContext)
                    val state =io.github.vipemee.hopmap.location.MovementState.fromLabel(SecureStore.loadMovementClass(appContext))
                    SecureStore.saveNextFixDueTs(
                        appContext,
                        now + io.github.vipemee.hopmap.location.AdaptiveInterval.next(appContext, state, SecureStore.loadIntervalTargets(appContext)).let { WatchMode.capInterval(appContext, it) },
                    )
                }
                // F6: while a watch lease is active, answer with the fresh fix (and look for a renewal).
                StatusPublisher.answerIfWatched(appContext)
            } catch (e: Exception) {
                LogFile.log(TAG, "SyncReceiver cycle error: ${LogFile.brief(e)}")
            }
        }
        // setAlarmClock is a one-shot alarm: reschedule the next wake-up once the cycle is over
        // (so it uses the refreshed movement state), whether or not the broadcast is still held.
        cycle.invokeOnCompletion {
            runCatching { wakeLock[0]?.let { if (it.isHeld) it.release() } }
            SyncScheduler.enqueue(appContext)
        }
        // Bounded broadcast: a broadcast that is still open after the budget is an ANR (system
        // limit ~10-60 s). finish() is called at the budget, but the cycle keeps running on IO;
        // the next alarm is already armed at the start of the cycle, so a process killed later
        // loses at most this cycle. The significant-motion wait is NOT done here: the foreground
        // service arms that trigger in its own loop.
        CoroutineScope(Dispatchers.IO).launch {
            withTimeoutOrNull(SecureStore.loadReceiverWorkTimeoutMs(appContext)) { cycle.join() }
            pendingResult.finish()
        }
    }

    /**
     * One daemon cycle: refresh the movement state, then sync (offline queue, pending join,
     * group positions, solo purge) and — when sharing is active — record a fresh position.
     */
    private suspend fun runDaemonCycle(appContext: Context) {
        SecureStore.saveLastCycleTs(appContext, System.currentTimeMillis())
        // Refresh the movement state first, so the next alarm uses the interval matching
        // the detected movement — the same rule as the foreground loop (app open or closed).
        try {
            val moving = io.github.vipemee.hopmap.location.MovementDetector.sampleMotion(appContext)
            SecureStore.saveMovementState(appContext, moving, SecureStore.loadLastSpeedMps(appContext))
        } catch (e: Exception) {
            LogFile.log(TAG, "SyncReceiver movement sample error: ${LogFile.brief(e)}")
        }
        run {
            val engine = try {
                // Cold start from the alarm: HopMapApp restores the MLS state on a background
                // thread that may not be done yet — wait for it (bounded, user setting).
                MlsEngines.await(SecureStore.loadEngineInitTimeoutMs(appContext))
            } catch (e: Exception) {
                // MLS engine not plugged in yet: log it and let the next cycle retry.
                LogFile.log(TAG, "SyncReceiver: MLS engine unavailable (${LogFile.brief(e)})")
                return@run
            }
            val session = SecureStore.loadGroupSession(appContext)
            if (session == null) {
                // Not a group member yet: a join request may have been approved
                // by the admin in the meantime — try to process the Welcome relayed in mls/.
                try {
                    val pending = SecureStore.loadPendingJoin(appContext)
                    val invite = pending?.let { InviteLink.parse(it.inviteLink) }
                    if (pending != null && invite != null) {
                        val accountCreds = SecureStore.loadAccount(appContext)
                        if (accountCreds != null) {
                            val joinEngine = MlsEngines.fresh() // A0-5: never the active group's engine
                            joinEngine.importPendingBundle(pending.bundle)
                            val dav = WebDavClient()
                            val account = DavCredentials.Account(accountCreds.loginName, accountCreds.appPassword)
                            val base = dav.findAccountBase(accountCreds.server, account)
                            val joined = GroupRepository(dav, joinEngine)
                                .tryCompletePendingJoin(
                                    invite,
                                    SecureStore.groupMemberId(appContext, invite.groupId), // A1-12: same per-group id as the KeyPackage
                                    accountCreds.loginName,
                                    account,
                                    accountCreds.server,
                                    base,
                                    SecureStore.loadUserRetentionDays(appContext),
                                )
                            if (joined != null) {
                                MlsEngines.register(joinEngine) // A0-5
                                SecureStore.saveGroupSession(appContext, joined)
                                SecureStore.addGroupSession(appContext, joined)
                                SecureStore.clearPendingJoin(appContext)
                                GroupRepository.invitationKey(invite)?.let {
                                    SecureStore.addDismissedInvites(appContext, listOf(it)) // used
                                }
                                LogFile.log(TAG, "join approved in the background, group ${joined.groupId.take(8)} joined")
                                GroupSync.publishLastKnownNow(appContext, dav, joinEngine, joined)
                            }
                        }
                    }
                } catch (e: Exception) {
                    LogFile.log(TAG, "SyncReceiver pending join error: ${LogFile.brief(e)}")
                }
                // Still no group: if a Murena account is configured, do the cooperative purge
                // of the solo trace (the wake-up triggers no GPS read unless sharing is active).
                if (SecureStore.loadGroupSession(appContext) == null) {
                    try {
                        val account = SecureStore.loadAccount(appContext)
                        if (account != null) {
                            val base = WebDavClient().findAccountBase(
                                account.server,
                                DavCredentials.Account(account.loginName, account.appPassword),
                            )
                            val solo = SoloSync.prepare(
                                appContext, WebDavClient(), account, base,
                                SecureStore.getOrCreateMemberId(appContext),
                            )
                            // Flushed raw points go to the history only — never overwrite the displayed position.
                            PositionOutbox.flushBatched(appContext, SecureStore.loadFixedUploadBatchMax(appContext)) { pts -> solo.publishSlot(appContext, pts, null) } // MV5
                            solo.purgeRetention(SecureStore.loadUserRetentionDays(appContext))
                            io.github.vipemee.hopmap.pairing.Pairing.resealViewerIfDue(appContext, solo)
                            // Daemon mode: if sharing is active, the wake-up also
                            // grabs a GPS position and publishes it (the app doesn't need to be open).
                            publishCurrentIfSharing(appContext, solo, null)
                        }
                    } catch (e: Exception) {
                        LogFile.log(TAG, "SyncReceiver solo error: ${LogFile.brief(e)}")
                    }
                }
                return@run
            }
            try {
                val sync = GroupSync.forSession(WebDavClient(), MlsEngines.forGroup(session.groupId), session, SecureStore.loadAccount(appContext)) // A0-5
                // Offline queue: re-send pending positions as soon as the
                // network is back, even if the app is closed.
                // Flushed raw points go to the history only — never overwrite the displayed position.
                PositionOutbox.flush(appContext) { pending ->
                    sync.publishPosition(appContext, pending, currentGeojson = SecureStore.loadOwnLastPosition(appContext) ?: pending)
                }
                // Daemon mode: same, the current position is published even with the app closed.
                val account = SecureStore.loadAccount(appContext)
                if (account != null) {
                    try {
                        val base = WebDavClient().findAccountBase(
                            account.server,
                            DavCredentials.Account(account.loginName, account.appPassword),
                        )
                        val solo = SoloSync.prepare(appContext, WebDavClient(), account, base, SecureStore.getOrCreateMemberId(appContext))
                        publishCurrentIfSharing(appContext, solo, sync)
                        io.github.vipemee.hopmap.pairing.Pairing.resealViewerIfDue(appContext, solo)
                    } catch (e: Exception) {
                        LogFile.log(TAG, "SyncReceiver daemon solo error: ${LogFile.brief(e)}")
                    }
                } else {
                    publishCurrentIfSharing(appContext, null, sync)
                }
                val points = sync.syncPositions(appContext)
                sync.purgeRetention()
                LogFile.log(TAG, "SyncReceiver OK (${points.length()} position(s))")
            } catch (e: Exception) {
                LogFile.log(TAG, "SyncReceiver error: ${LogFile.brief(e)}")
            }
        }
    }

    /**
     * Daemon mode: if location sharing is active, grabs a fresh position and
     * publishes it in the account's private folder ([solo], always) and in the shared folder of the
     * group ([group], latest position only). Called on each alarm wake-up:
     * the app keeps recording even when closed (the foreground service remains the main
     * mechanism while the app is open).
     */
    private fun publishCurrentIfSharing(
        context: android.content.Context,
        solo: SoloSync?,
        group: GroupSync?,
        defer: Boolean = false,
    ) {
        if (!SecureStore.loadSharingActive(context)) return
        try {
            val retention = SecureStore.loadUserRetentionDays(context)
            val loc = io.github.vipemee.hopmap.location.LocationProvider.getFreshLocation(context) { provisional ->
                // Coarse provisional fixes go to the RAW trace verbatim, flagged provisional
                // (never the filtered one).
                try {
                    SecureStore.saveOwnTracePointRaw(
                        context,
                        io.github.vipemee.hopmap.location.LocationProvider.stampGeoJson(
                            io.github.vipemee.hopmap.location.LocationProvider.buildGeoJson(provisional),
                            SecureStore.loadLastIntervalMs(context),
                            provisional = true,
                            movement = SecureStore.loadMovementClass(context),
                        ),
                        retention,
                    )
                } catch (e: Exception) {
                    LogFile.log(TAG, "daemon raw provisional point: ${LogFile.brief(e)}")
                }
            }
            SecureStore.saveLastCheck(context, System.currentTimeMillis(), CheckSource.classify(true, loc.provider, if (loc.hasAccuracy()) loc.accuracy else null, SecureStore.loadGoodAccuracyM(context))) // ST2
            if (loc.hasSpeed()) {
                SecureStore.saveMovementState(context, SecureStore.loadLastMoving(context), loc.speed)
            }
            // Hardware step counter (free non-wakeup read): delta since the last cycle.
            val stepsDelta = io.github.vipemee.hopmap.location.StepCounter.sampleDelta(context)
            // Feed the shared movement state machine (same rule as the foreground loop):
            // fast upgrade on sustained higher speed, slow downgrade (traffic jam).
            val machine = SecureStore.restoreMovementMachine(context)
            // Age of the fix carrying the speed (a last-known fallback can be minutes old).
            val speedAgeMs = if (loc.hasSpeed()) (System.currentTimeMillis() - loc.time).coerceAtLeast(0L) else Long.MAX_VALUE
            // F11: speed between successive good fixes + average speed over a gap.
            val dispD = io.github.vipemee.hopmap.location.MovementEvidence.displacement(context, io.github.vipemee.hopmap.location.LocationProvider.buildGeoJson(loc)) // F6: before observe advances anything
            val evidence = io.github.vipemee.hopmap.location.MovementEvidence.observe(
                context, io.github.vipemee.hopmap.location.LocationProvider.buildGeoJson(loc),
            )
            val prevState = machine.state
            machine.evaluate(
                moving = SecureStore.loadLastMoving(context),
                speedMps = if (loc.hasSpeed()) loc.speed else null,
                speedAgeMs = speedAgeMs,
                nowMs = System.currentTimeMillis(),
                vehicleSpeedMps = SecureStore.loadVehicleSpeedMps(context),
                walkingSpeedMps = SecureStore.loadWalkingSpeedMps(context),
                speedMaxAgeMs = SecureStore.loadSpeedMaxAgeMs(context),
                upgradeConfirmMs = SecureStore.loadMovementUpgradeConfirmMs(context),
                downgradeAfterMs = SecureStore.loadMovementDowngradeAfterMs(context),
                stepsDelta = stepsDelta,
                vehicleHoldMs = SecureStore.loadVehicleHoldMs(context),
                impliedSpeedMps = evidence.speedMps,
                impliedPairs = evidence.pairs,
                gapSpeedMps = evidence.gapSpeedMps,
                impliedMinPairs = SecureStore.loadImpliedMinPairs(context),
                speedAccM = if (loc.hasAccuracy()) loc.accuracy else null,
                speedProvider = loc.provider,
                impliedSpanMs = evidence.spanMs,
                gate = SecureStore.loadVehicleGate(context),
                satsUsed = io.github.vipemee.hopmap.location.LocationProvider.satsUsedRecent(),
                displacementM = dispD?.distM, displacementAccSumM = dispD?.accSumM, displacementDtMs = dispD?.dtMs ?: 0L,
            )
            // AT1: during the after-trip watch the daemon also takes the ONE extra fix a probation asks for (as the foreground
            // loop does), so a ride seen by one check is confirmed now and not at a later check.
            if (machine.probationWanted && io.github.vipemee.hopmap.location.AfterTripWatch.active(context)) {
                try {
                    val gateP = SecureStore.loadVehicleGate(context)
                    Thread.sleep(gateP.probationDelayMs)
                    val loc2 = io.github.vipemee.hopmap.location.LocationProvider.getFreshLocation(context)
                    if (loc2.time > loc.time) {
                        val g2 = io.github.vipemee.hopmap.location.LocationProvider.buildGeoJson(loc2)
                        val d2 = io.github.vipemee.hopmap.location.MovementEvidence.displacement(context, g2)
                        val ev2 = io.github.vipemee.hopmap.location.MovementEvidence.observe(context, g2)
                        val steps2 = io.github.vipemee.hopmap.location.StepCounter.sampleDelta(context)
                        machine.evaluate(
                            moving = SecureStore.loadLastMoving(context),
                            speedMps = if (loc2.hasSpeed()) loc2.speed else null,
                            speedAgeMs = if (loc2.hasSpeed()) (System.currentTimeMillis() - loc2.time).coerceAtLeast(0L) else Long.MAX_VALUE,
                            nowMs = System.currentTimeMillis(),
                            vehicleSpeedMps = SecureStore.loadVehicleSpeedMps(context),
                            walkingSpeedMps = SecureStore.loadWalkingSpeedMps(context),
                            speedMaxAgeMs = SecureStore.loadSpeedMaxAgeMs(context),
                            upgradeConfirmMs = SecureStore.loadMovementUpgradeConfirmMs(context),
                            downgradeAfterMs = SecureStore.loadMovementDowngradeAfterMs(context),
                            stepsDelta = steps2,
                            vehicleHoldMs = SecureStore.loadVehicleHoldMs(context),
                            impliedSpeedMps = ev2.speedMps, impliedPairs = ev2.pairs, gapSpeedMps = ev2.gapSpeedMps,
                            impliedMinPairs = SecureStore.loadImpliedMinPairs(context),
                            speedAccM = if (loc2.hasAccuracy()) loc2.accuracy else null,
                            speedProvider = loc2.provider,
                            impliedSpanMs = ev2.spanMs,
                            gate = gateP,
                            stepsPerS = steps2?.let { it * 1000f / gateP.probationDelayMs.coerceAtLeast(1_000L) },
                            displacementM = d2?.distM, displacementAccSumM = d2?.accSumM, displacementDtMs = d2?.dtMs ?: 0L,
                            probation = true,
                            satsUsed = io.github.vipemee.hopmap.location.LocationProvider.satsUsedRecent(),
                        )
                        LogFile.log(TAG, "daemon probation: result ${machine.lastDecision?.describe()}")
                    }
                } catch (e: Exception) {
                    LogFile.log(TAG, "daemon probation: no extra fix (${LogFile.brief(e)})")
                }
            }
            // MV8: a still phone with no good GPS fix leaves the vehicle state now (same rule as the foreground loop).
            val gateD = SecureStore.loadVehicleGate(context)
            val goodGpsD = io.github.vipemee.hopmap.location.StillStop.goodGps(loc.provider, if (loc.hasAccuracy()) loc.accuracy else null, gateD.maxAccM) ||
                io.github.vipemee.hopmap.location.ContinuousGnss.latestGpsSpeed(SecureStore.loadSpeedMaxAgeMs(context))?.let { io.github.vipemee.hopmap.location.StillStop.goodGps(it.provider, if (it.hasAccuracy()) it.accuracy else null, gateD.maxAccM) } == true
            if (io.github.vipemee.hopmap.location.StillStop.shouldStop(machine.state, !SecureStore.loadLastMoving(context), goodGpsD, SecureStore.loadStillStopParams(context))) {
                LogFile.log(TAG, "daemon: still phone, no good GPS fix: vehicle -> stopped")
                machine.forceStopped(System.currentTimeMillis())
            }
            SecureStore.saveMovementAux(context, machine)
            SecureStore.saveMovementClass(context, machine.state.label, machine.candidate?.label, machine.candidateSinceMs)
            SecureStore.saveLastVehicleSpeedAtMs(context, machine.lastVehicleSpeedAtMs)
            io.github.vipemee.hopmap.location.NextCycle.note(context, !(loc.hasAccuracy() && loc.accuracy <= SecureStore.loadMaxAccuracyM(context)), machine.displacementSeen && machine.state == io.github.vipemee.hopmap.location.MovementState.STOPPED)
            io.github.vipemee.hopmap.location.EvalLog.note(context, TAG, "daemon", prevState, machine, System.currentTimeMillis()) // F8
            if (machine.state != prevState) {
                val detail = "${prevState.label}->${machine.state.label} | ${machine.lastDecision?.describe() ?: ""}"
                LogFile.log(TAG, "daemon movement state change: $detail")
                SecureStore.logEvent(context, "movement_state", detail)
                SecureStore.saveOwnTraceEvent(context, "movement_state", detail, retention)
            }
            val geojson = io.github.vipemee.hopmap.location.LocationProvider.stampGeoJson(
                io.github.vipemee.hopmap.location.LocationProvider.buildGeoJson(loc),
                SecureStore.loadLastIntervalMs(context),
                movement = machine.state.label,
                steps = stepsDelta,
                gapMovement = io.github.vipemee.hopmap.location.MovementEvidence.gapClass(context, evidence),
                gapReason = SecureStore.peekGapReason(context),
            )
            // F2 + F8: shared acceptance rule. A rejected fix stays in the RAW trace only (with
            // the reason): no displayed position, no filtered point, no upload, no queue.
            val verdict = io.github.vipemee.hopmap.location.PositionGate.check(context, geojson)
            // RAW trace always gets the fresh fix.
            SecureStore.saveOwnTracePointRaw(context, io.github.vipemee.hopmap.location.PositionGate.markRaw(geojson, verdict), retention)
            if (!verdict.accepted) {
                LogFile.log(TAG, "daemon: fix not accepted (${verdict.name}), raw trace only")
                return
            }
            SecureStore.clearGapReason(context) // CR-B14: consumed by the accepted point
            // Same display policy as the foreground service: the displayed current position is
            // the fresh fix only if it passes PositionPolicy, else the previous point is kept
            // (re-stamped with the replaced fix's datetime).
            var thinnedUpload: List<String>? = null // F4-3: points to queue instead of the fresh fix (vehicle state)
            val previous = SecureStore.loadOwnLastPosition(context)
            val current = if (verdict == io.github.vipemee.hopmap.location.PositionAcceptance.Verdict.ACCEPT) {
                io.github.vipemee.hopmap.location.PositionPolicy.displayedCurrent(
                    context, previous, geojson,
                    moving = io.github.vipemee.hopmap.location.PositionPolicy.movingForJump(SecureStore.loadLastMoving(context), machine.state == io.github.vipemee.hopmap.location.MovementState.VEHICLE, if (loc.hasSpeed()) loc.speed else null, io.github.vipemee.hopmap.auth.MvSettings.flag(context, io.github.vipemee.hopmap.auth.MvSettings.STATIONARY_JUMP_VEHICLE), SecureStore.loadVehicleGate(context).bikeSpeedMps),
                )
            } else {
                previous ?: geojson
            }
            if (verdict == io.github.vipemee.hopmap.location.PositionAcceptance.Verdict.ACCEPT) {
                SecureStore.saveOwnLastPosition(context, current)
                val vehicleNow = machine.state == io.github.vipemee.hopmap.location.MovementState.VEHICLE
                if (io.github.vipemee.hopmap.trace.TraceRecorder.thinningActive(context, vehicleNow)) thinnedUpload = emptyList()
                if (current != previous) {
                    // F4-3: thinned in vehicle state (the current position above stays current).
                    val finals = io.github.vipemee.hopmap.trace.TraceRecorder.offer(context, current, vehicleNow)
                    for (t in finals) SecureStore.saveOwnTracePoint(context, t, retention)
                    if (thinnedUpload != null) thinnedUpload = finals
                }
            } else {
                SecureStore.saveOwnTracePoint(context, geojson, retention) // older GPS fix: trace only
            }
            // D5: the movement just became walking (the walking point is stored above): was it a parking?
            if (machine.state == io.github.vipemee.hopmap.location.MovementState.WALKING && prevState != io.github.vipemee.hopmap.location.MovementState.WALKING) io.github.vipemee.hopmap.days.ParkingRecorder.onWalking(context)
            if (defer || (SecureStore.loadAccount(context) != null && NetBackoff.waiting(context))) {
                val tu = thinnedUpload
                if (tu != null) {
                    for (t in tu) UploadPacer.defer(context, t)
                } else {
                    UploadPacer.defer(context, geojson)
                }
                LogFile.log(TAG, "daemon: position recorded (uploaded at the next fixed slot)")
                return
            }
            try {
                solo?.publishPosition(context, geojson, currentGeojson = current)
            } catch (e: Exception) {
                PositionOutbox.enqueue(context, geojson)
                LogFile.log(TAG, "daemon solo queued: ${LogFile.brief(e)}")
                NetBackoff.noteFailure(context, e)
            }
            try {
                group?.publishPosition(context, geojson, currentGeojson = current)
            } catch (e: Exception) {
                LogFile.log(TAG, "daemon group failed: ${LogFile.brief(e)}")
            }
            LogFile.log(TAG, "daemon: position published (app closed)")
        } catch (e: Exception) {
            LogFile.log(TAG, "daemon: no position available: ${LogFile.brief(e)}")
            CycleNotes.skipped(context, CycleNotes.reasonOf(e))
        }
    }

    companion object {
        private const val TAG = "SyncReceiver"
        const val ACTION_SYNC = "io.github.vipemee.hopmap.action.SYNC"
    }
}

/** Schedules (or reschedules) the periodic sync alarm, Doze-tolerant. */
object SyncScheduler {

    private const val REQUEST_CODE = 4242
    private const val REQUEST_CODE_FALLBACK = 4243

    /**
     * Logs a recording_gap event when the last recorded point is older than
     * [factor] × the expected interval — events survive log rotation, unlike hopmap.log.
     */
    fun checkRecordingGap(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        trigger: io.github.vipemee.hopmap.location.GapReason.Trigger = io.github.vipemee.hopmap.location.GapReason.Trigger.SERVICE_LOOP,
        alarmLateMs: Long = 0L,
    ) {
        // F5-2: measured against the previous CYCLE (not the last stored point: a still phone keeps its
        // point and only re-stamps it), with a reason code. Must run before the cycle time is updated.
        CycleNotes.beginCycle(context, nowMs, trigger, alarmLateMs)
    }

    /** [slotRunning] = the caller is about to run the due upload slot itself (CR-B9: no extra alarm 1 s later for it). */
    fun enqueue(context: Context, slotRunning: Boolean = false) {
        // Must NEVER throw: called from the foreground-service loop (uncaught there = crash)
        // and from the app entry point.
        try {
            enqueueSafe(context, slotRunning)
        } catch (e: Exception) {
            LogFile.log("SyncScheduler", "enqueue failed (alarm not scheduled): ${LogFile.brief(e)}")
        }
    }

    private fun enqueueSafe(context: Context, slotRunning: Boolean) {
        // Sharing off: no background wakeup at all — the user opens the app to see positions,
        // and recording/sync only happens while the app runs.
        if (!SecureStore.loadSharingActive(context)) {
            cancel(context)
            return
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, SyncReceiver::class.java).setAction(SyncReceiver.ACTION_SYNC)
        val pending = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0),
        )
        // No fixed interval: the daemon uses the interval matching the current movement state
        // (vehicle / walking / stopped, from the shared MovementStateMachine) — the same rule
        // as the foreground loop, whether the app is open or not.
        val state = io.github.vipemee.hopmap.location.MovementState.fromLabel(SecureStore.loadMovementClass(context))
        val now = System.currentTimeMillis()
        val interval = io.github.vipemee.hopmap.location.AdaptiveInterval.next(
            context,
            state,
            SecureStore.loadIntervalTargets(context),
        )
        // Heartbeat-aware scheduling: the alarm fires at the EARLIER of the next full GPS
        // cycle and the next stopped-motion heartbeat (cheap datetime refresh, no GPS).
        // F5: only an UNSET due time is initialised here. An overdue one is left alone (the receiver and
        // the service compare against it); the alarm for an overdue fix is simply asked a little later.
        var fixDue = SecureStore.loadNextFixDueTs(context)
        if (fixDue <= 0L) {
            fixDue = now + interval
            SecureStore.saveNextFixDueTs(context, fixDue)
        }
        val fixTrigger = if (fixDue > now) fixDue else now + WatchMode.retryMs(context, now)
        val paced = UploadPacer.enabled(context)
        val hbActive = state == io.github.vipemee.hopmap.location.MovementState.STOPPED && !paced
        if (hbActive && SecureStore.loadNextHbDueTs(context) <= now) {
            SecureStore.saveNextHbDueTs(context, now + io.github.vipemee.hopmap.location.AdaptiveInterval.heartbeatNext(context))
        }
        val hbDue = if (hbActive) SecureStore.loadNextHbDueTs(context) else Long.MAX_VALUE
        // A1-12: also wake for the next fixed upload slot.
        // F9-1: only when there is somewhere to upload to (an account or a group).
        // CR-B9: a slot that is due and being run by the caller is not a reason to wake again in 1 s: aim at the slot after it.
        val slotDue = if (paced && UploadPacer.hasUploadTarget(context)) UploadPacer.alarmSlotTime(UploadPacer.nextSlot(context, now), now, UploadPacer.intervalMs(context, now), slotRunning) else Long.MAX_VALUE
        val firstTrigger = minOf(fixTrigger, hbDue, slotDue).coerceAtLeast(now + 1000L)
        SecureStore.saveAlarmScheduledTs(context, firstTrigger) // F5: lets the receiver measure the delivery delay
        // setAlarmClock: fires even in Doze (unlike setAndAllowWhileIdle, which deep-Doze can
        // defer by tens of minutes — that caused long recording gaps). One-shot: rescheduled
        // by the receiver and by every foreground-service cycle.
        // User setting (use_alarm_clock): setAlarmClock shows an alarm icon and breaks Doze;
        // when off, only the setAndAllowWhileIdle alarm below is used.
        // F3-3: the exact alarm only where timing matters (walking, vehicle); see AlarmPolicy.
        // EXACT ALARM JUSTIFICATION: setAlarmClock is kept for the walking/vehicle states because
        // the fix interval is 15 s to 2 min and Android limits inexact while-idle alarms to about
        // one per 9 minutes in Doze; it is the user setting use_alarm_clock (default on), and it is
        // cancelled (below) as soon as the phone is stopped.
        val plan = AlarmPolicy.decide(
            state, SecureStore.loadUseAlarmClock(context),
            stoppedExact = SecureStore.loadStoppedAlarmClock(context),
            watched = WatchMode.active(context, now),
            afterTrip = io.github.vipemee.hopmap.location.AfterTripWatch.active(context, now),
            exactIdleAllowed = io.github.vipemee.hopmap.auth.MvSettings.flag(context, io.github.vipemee.hopmap.auth.MvSettings.STOPPED_EXACT_IDLE) &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()),
        )
        val useAlarmClock = plan.alarmClock
        if (useAlarmClock) {
            // OF-A2: a refusal here must not skip the fallback alarm below (the next wake-up would be lost)
            try {
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(firstTrigger, pending), pending)
            } catch (e: SecurityException) {
                LogFile.log("SyncScheduler", "setAlarmClock refused: ${LogFile.brief(e)}")
            }
        } else {
            alarmManager.cancel(pending)
        }
        // FALLBACK alarm with a SEPARATE PendingIntent (AlarmManager keeps one alarm per
        // PendingIntent): observed on /e/OS — a setAlarmClock alarm was scheduled but never
        // delivered during a 69-min deep sleep (gap 20:16→21:25 local). setAndAllowWhileIdle
        // is the other Doze-tolerant type; whichever fires first runs the cycle, the receiver
        // dedupes a double delivery via last_cycle_ts.
        val fallback = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_FALLBACK,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0),
        )
        // setAndAllowWhileIdle is INEXACT (the system may batch it): it needs no exact-alarm
        // permission, so one while-idle alarm is always armed. OF-A2: while stopped the EXACT while-idle type is used when
        // Android allows it to this app (the inexact window made the check of a still phone minutes late).
        var exactIdle = plan.exactIdle
        if (plan.whileIdle) {
            if (exactIdle) try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, firstTrigger, fallback)
            } catch (e: SecurityException) {
                exactIdle = false
                LogFile.log("SyncScheduler", "setExactAndAllowWhileIdle refused: ${LogFile.brief(e)}")
            }
            if (!exactIdle) try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, firstTrigger, fallback)
            } catch (e: SecurityException) {
                LogFile.log("SyncScheduler", "setAndAllowWhileIdle refused: ${LogFile.brief(e)}")
            }
        }
        val kinds = listOfNotNull(
            if (useAlarmClock) "setAlarmClock" else null,
            if (!plan.whileIdle) null else if (exactIdle) "setExactAndAllowWhileIdle" else "setAndAllowWhileIdle",
        ).joinToString(" + ")
        io.github.vipemee.hopmap.util.LogThrottles.alarm.pass("scheduled", SecureStore.loadLogThrottleMs(context))?.let { LogFile.log("SyncScheduler", "sync alarm scheduled (in ${(firstTrigger - now) / 1000} s, $kinds)$it") } // MV6
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, SyncReceiver::class.java).setAction(SyncReceiver.ACTION_SYNC)
        for (rc in intArrayOf(REQUEST_CODE, REQUEST_CODE_FALLBACK)) {
            val pending = PendingIntent.getBroadcast(
                context,
                rc,
                intent,
                PendingIntent.FLAG_NO_CREATE or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0),
            )
            if (pending != null) {
                alarmManager.cancel(pending)
                pending.cancel()
            }
        }
    }
}
