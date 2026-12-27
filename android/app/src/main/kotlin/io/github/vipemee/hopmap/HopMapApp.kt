package io.github.vipemee.hopmap

import android.app.Application
import android.os.Looper
import android.os.StrictMode
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.hopmap.group.HopMapHost
import io.github.vipemee.hopmap.sync.SyncScheduler
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.pond.Pond
import io.github.vipemee.pond.PondOwner
import kotlin.concurrent.thread

/**
 * HopMap app entry point.
 *
 * Principles: no Google services (no Play Services, no FCM), end-to-end encryption
 * (MLS, RFC 9420) — the server cannot read any position — secrets stored encrypted
 * via the Android Keystore (EncryptedSharedPreferences, adapted from ShareMyLoc).
 */
open class HopMapApp : Application(), PondOwner {

    /** The account and the shared groups. Read from the disk at the first use, in the start-up thread below. */
    override val pond by lazy { Pond(HopMapHost(this)) }

    override fun onCreate() {
        super.onCreate()
        io.github.vipemee.hopmap.util.Tr.install(this) // words for code without a Context
        io.github.vipemee.hopmap.location.ProcessClock.touch() // F5-2: process start time, for the gap reason
        LogFile.init(this)
        // Log every uncaught crash (any thread) to hopmap.log BEFORE the process dies,
        // so a "HopMap s'arrête" leaves its full stack trace in the diagnostic log.
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                LogFile.logBlock("Crash", "uncaught on thread '${t.name}': ${e.stackTraceToString()}")
                // The log stays in private storage (A1-10): it is no longer copied to the public
                // Downloads folder, where any app with storage access could read it. The user
                // exports it on request (Settings > diagnostic export).
                LogFile.flush()
            } catch (_: Exception) {
            }
            defaultHandler?.uncaughtException(t, e)
        }
        // Debug builds only: log every main-thread violation (disk, network, slow calls)
        // to hopmap.log + logcat, so a recurring ANR ("HopMap ne répond pas") leaves its
        // culprit in the diagnostic log instead of being a mystery.
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .penaltyListener(java.util.concurrent.Executor { it.run() }) { v ->
                        // Log the violation type + the top stack frames, so the culprit is identifiable.
                        val frames = v.stackTrace.take(8).joinToString(" <- ") { it.toString() }
                        LogFile.log("StrictMode", "main-thread violation: $v | $frames")
                    }
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .build()
            )
        }
        // App context for the HTTP clients, so their timeouts are user settings (AGENTS.md rule).
        io.github.vipemee.hopmap.webdav.WebDavClient.appContext = this
        // Main-thread watchdog (CR-I4): only while an activity is visible, or always in debug builds.
        io.github.vipemee.hopmap.util.MainWatchdog.install(this, BuildConfig.DEBUG)
        // SecureStore = EncryptedSharedPreferences = Android Keystore disk I/O: NEVER on the
        // main thread (startup ANR — see hopmap.log StrictMode DiskRead/DiskWrite bursts at
        // process start). It is opened, with the groups and the sync alarm, on a background thread.
        thread(name = START_THREAD) {
            try {
                // A sign-out cut short, then once the groups of the versions before pond-kit.
                if (SecureStore.isSignOutPending(this)) SecureStore.clearAccountData(this)
                SecureStore.forgetOldGroups(this)
                // F1: log line cap and counter interval come from the settings (off the main thread).
                LogFile.setLineMaxChars(SecureStore.loadLogLineMaxChars(this)); LogFile.setBlockMaxChars(SecureStore.loadLogBlockMaxChars(this))
                io.github.vipemee.hopmap.util.UsageStats.global.intervalMs = SecureStore.loadStatsIntervalMs(this)
                io.github.vipemee.hopmap.util.UsageStats.global.extra = { io.github.vipemee.hopmap.util.BatteryInfo.describe(this) } // MV6
                io.github.vipemee.hopmap.sync.StatusPublisher.installConnectivityEvidence(this)
                io.github.vipemee.hopmap.sync.NetBackoff.installCallback(this)
                if (SecureStore.migrateFixedUpload(this)) LogFile.log("HopMapApp", "fixed upload was OFF: switched to the paced schedule once (Settings, upload switch)")
                // Preload MapLibre's 13 MB native lib OFF the main thread: once loaded,
                // MapLibre.getInstance() in MapActivity (UI thread, required by MapLibre)
                // is a cheap no-op instead of a multi-second APK read that triggered ANRs.
                // Only when the process starts for the UI: alarm wakes / sticky service restarts
                // must not pay a 13 MB native load they never use.
                if (isUiProcessStart()) {
                    try {
                        System.loadLibrary("maplibre")
                        LogFile.log("HopMapApp", "maplibre native lib preloaded")
                    } catch (e: Throwable) {
                        LogFile.log("HopMapApp", "maplibre preload failed: ${e.message}")
                    }
                }
                logPreviousExitReasons()
                // CR-S1: backups and GPX shared earlier hold the trace in clear: they do not outlive their share.
                runCatching {
                    val n = io.github.vipemee.hopmap.util.ExportFiles.deleteOlderThan(java.io.File(cacheDir, "exports"), System.currentTimeMillis(), SecureStore.loadExportKeepMs(this))
                    if (n > 0) LogFile.log("HopMapApp", "$n shared export file(s) deleted (CR-S1)")
                }
                try {
                    LogFile.log("HopMapApp", "groups: ${pond.views.size}")
                    GroupSync.removeWithdrawn(this)
                } catch (e: Exception) {
                    LogFile.log("HopMapApp", "groups unreadable: ${LogFile.brief(e)}") // recording goes on without them
                }
                // Sync alarm at startup.
                SyncScheduler.enqueue(this)
            } catch (e: Exception) {
                LogFile.logBlock("HopMapApp", "background init failed: ${e.stackTraceToString()}")
            }
        }
    }

    /** True when the process was started for an activity (foreground importance), not a receiver/service. */
    private fun isUiProcessStart(): Boolean = try {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    } catch (_: Exception) {
        true
    }

    /**
     * API 30+: the system keeps why the previous process died, and for an ANR the full thread
     * dump. Logged once per exit (timestamp remembered) — this is the real ANR culprit, from
     * release builds too, with no main-thread watchdog guesswork.
     */
    private fun logPreviousExitReasons() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return
        try {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            val prefs = getSharedPreferences("exit_info", MODE_PRIVATE) // timestamps only, no personal data
            val lastSeen = prefs.getLong("last_exit_ts", 0L)
            val exits = am.getHistoricalProcessExitReasons(packageName, 0, 5).filter { it.timestamp > lastSeen }
            for (e in exits.sortedBy { it.timestamp }) {
                LogFile.log("ExitInfo", "previous exit: reason=${e.reason} importance=${e.importance} ts=${e.timestamp} desc=${e.description}")
                if (e.reason == android.app.ApplicationExitInfo.REASON_ANR) {
                    val trace = e.traceInputStream?.bufferedReader()?.use { r ->
                        // Main thread section only, bounded.
                        val all = r.readText()
                        val start = all.indexOf("\"main\"")
                        if (start >= 0) all.substring(start, minOf(all.length, start + 4000)) else all.take(4000)
                    }
                    if (trace != null) LogFile.log("ExitInfo", "ANR main thread:\n$trace")
                }
            }
            exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong("last_exit_ts", it).apply() }
        } catch (e: Exception) {
            LogFile.log("ExitInfo", "exit info unavailable: ${e.message}")
        }
    }

    companion object {
        const val START_THREAD = "hopmap-start"
    }
}
