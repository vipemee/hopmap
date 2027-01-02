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
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.location.AfterTripWatch
import io.github.vipemee.hopmap.location.CycleCaller
import io.github.vipemee.hopmap.location.GapReason
import io.github.vipemee.hopmap.location.LocationForegroundService
import io.github.vipemee.hopmap.location.RecordingCycle
import io.github.vipemee.hopmap.location.SampledMotion
import io.github.vipemee.hopmap.util.LogFile

/**
 * Periodic background sync (ADR 14 adapted: no push in MVP) via AlarmManager
 * (framework — no androidx.work dependency): setAndAllowWhileIdle always, plus setAlarmClock (exact, fires
 * in Doze, shows the alarm icon) only while walking or in a vehicle and when the setting allows it (AlarmPolicy),
 * network constraint checked on wake-up. The receiver syncs the groups (members, keys, modified
 * positions), purges the cooperative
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
                val cycles = LocationForegroundService.cycles
                // R1: the service is not running although recording is on (update, kill, boot): start it, before the network traffic, while
                // Android still allows it. Its loop then runs the cycle; this alarm only keeps the CPU on.
                val startTicket = cycles.ticket()
                val serviceStarted = !LocationForegroundService.running &&
                    io.github.vipemee.hopmap.location.ServiceRestart.tryStart(appContext, io.github.vipemee.hopmap.location.ServiceStartCause.ALARM)
                var ticket = if (!serviceStarted && wakeWaitMs > 0L && CycleDecision.wakeService(LocationForegroundService.running, fixDueBefore, receivedAt)) cycles.poke() else null
                // A1-12 fixed upload schedule: the slot carries ALL network traffic, whether or
                // not the foreground service runs (its loop only records in that mode).
                if (UploadPacer.isDue(appContext)) {
                    UploadPacer.runSlot(appContext)
                    SyncScheduler.enqueue(appContext) // next slot
                }
                if (serviceStarted) {
                    val m = io.github.vipemee.hopmap.auth.MvSettings
                    val answered = cycles.answered(startTicket, if (wakeWaitMs > 0L) wakeWaitMs else (m.SERVICE_WAKE_S.def * 1000f).toLong())
                    // Never two cycles at once: a service that runs but is slow keeps the cycle; only a refused one leaves it to this alarm.
                    if (answered || LocationForegroundService.running) {
                        LogFile.log(TAG, "alarm: recording service started again, the cycle is its own (answered=$answered)")
                        cycles.idle(m.ms(appContext, m.CYCLE_WAKELOCK_S))
                        return@launch
                    }
                }
                // The foreground service runs its own loop in this process: the alarm is only its
                // safety net (re-armed every service cycle). Running a second, concurrent cycle
                // here would duplicate GPS + network work.
                // F5-3: ...unless the service is OVERDUE. Its own wait runs on the uptime clock, which
                // stops in deep sleep, so a 15 to 30 minute wait can last for hours while the alarm,
                // which does wake the phone, used to do nothing here (found in the owner's night data).
                var trigger = GapReason.Trigger.ALARM
                val due = if (SecureStore.takeWatchJustGranted(appContext)) minOf(fixDueBefore, SecureStore.loadNextFixDueTs(appContext)) else fixDueBefore // F6: a lease just granted by the slot wants a fix now
                val serviceRunning = LocationForegroundService.running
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
                    trigger = GapReason.Trigger.ALARM_SERVICE_OVERDUE
                }
                SecureStore.logEvent(appContext, "alarm_wake", "state=${SecureStore.loadMovementClass(appContext)} late=${alarmLateMs / 1000}s")
                val now = System.currentTimeMillis()
                // Dedupe double delivery: the setAlarmClock and the setAndAllowWhileIdle
                // fallback can both fire — a second cycle right after the first is skipped.
                val lastCycle = SecureStore.loadLastCycleTs(appContext)
                if (CycleDecision.duplicate(lastCycle, due, now, WatchMode.dedupeMs(appContext))) {
                    LogFile.log(TAG, "duplicate alarm delivery skipped (${(now - lastCycle) / 1000} s since last cycle)")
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
                } else {
                    runCycle(appContext, trigger, alarmLateMs, receivedAt)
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
     * The recording cycle of the app, run by this alarm: the app closed, or its service late. The same cycle as in the service
     * ([RecordingCycle]); only what [CycleCaller] says differs. Then the uploads and the time of the next check.
     */
    private suspend fun runCycle(context: Context, trigger: GapReason.Trigger, alarmLateMs: Long, receivedAt: Long) {
        val upload = CycleUpload(TAG)
        if (!SecureStore.loadSharingActive(context)) {
            if (!UploadPacer.enabled(context)) upload.upkeep(context)
            return
        }
        val moving = try { SampledMotion.look(context) } catch (e: Exception) { LogFile.log(TAG, "motion sample: ${LogFile.brief(e)}"); true }
        val result = RecordingCycle.run(
            context,
            CycleCaller(
                who = "daemon", tag = TAG, moving = { moving }, continuousGps = LocationForegroundService.running,
                extraFixes = AfterTripWatch.active(context) || MvSettings.flag(context, MvSettings.DAEMON_PROBATION), // R2
                // GW4: at most half of the time this alarm keeps the CPU awake
                longWait = RecordingCycle.closeChecks(context), longWaitMaxMs = MvSettings.ms(context, MvSettings.CYCLE_WAKELOCK_S) / 2,
                trigger = trigger, alarmLateMs = alarmLateMs,
            ),
            // Half of the time this alarm keeps the CPU awake: the other half is for the cycle.
            waitMs = MvSettings.ms(context, MvSettings.CYCLE_WAKELOCK_S) / 2,
        ) { SecureStore.loadLastCycleTs(context) < receivedAt }
        if (result == null) { LogFile.log(TAG, "alarm: another cycle is running or has just run, nothing to do"); return }
        upload.send(context, result)
        if (!result.accepted && !UploadPacer.enabled(context)) upload.upkeep(context) // without its own upload schedule this is the only moment for it
        val interval = RecordingCycle.plannedMs(context, result)
        SecureStore.saveLastIntervalMs(context, interval)
        SecureStore.saveNextFixDueTs(context, System.currentTimeMillis() + interval)
        CycleNotes.noteQuiet(context, result.state)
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
        // Heartbeat-aware scheduling: the alarm fires at the EARLIER of the next full GPS
        // cycle and the next stopped-motion heartbeat (cheap datetime refresh, no GPS).
        // F5: only an UNSET due time is initialised here. An overdue one is left alone (the receiver and
        // the service compare against it); the alarm for an overdue fix is simply asked a little later.
        var fixDue = SecureStore.loadNextFixDueTs(context)
        if (fixDue <= 0L) {
            fixDue = now + io.github.vipemee.hopmap.location.CyclePlanner.movementMs(RecordingCycle.planFacts(context, state))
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
            afterTrip = io.github.vipemee.hopmap.location.AfterTripWatch.active(context, now) || RecordingCycle.closeChecks(context, now), // GW4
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
