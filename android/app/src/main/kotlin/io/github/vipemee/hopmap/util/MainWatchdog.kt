package io.github.vipemee.hopmap.util

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.vipemee.hopmap.auth.SecureStore

/**
 * Main-thread watchdog: if the UI looper is blocked longer than the setting (the ANR threshold), the main thread's stack
 * goes to hopmap.log, so an "App not responding" leaves its culprit in the exportable log. The main looper only bumps a
 * tick; a background thread checks it and samples the main stack WHILE it is blocked.
 *
 * CR-I4: it runs only while an activity is visible (a service or alarm process that never shows a screen no longer wakes
 * a thread and the main looper every second), or always in debug builds. ApplicationExitInfo gives the real ANR traces.
 */
object MainWatchdog {
    private var visible = 0
    private var always = false
    @Volatile private var generation = 0 // a running thread stops when this changes
    private var running = false

    fun install(app: Application, alwaysOn: Boolean) {
        always = alwaysOn
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { if (++visible == 1) start(app) }
            override fun onActivityStopped(activity: Activity) { if (--visible <= 0) { visible = 0; if (!shouldRun(visible, always)) stop() } }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        if (always) start(app)
    }

    /** Pure rule, unit-tested: does the watchdog run for this state? */
    fun shouldRun(visibleActivities: Int, alwaysOn: Boolean): Boolean = alwaysOn || visibleActivities > 0

    @Synchronized private fun stop() {
        generation++
        running = false
    }

    @Synchronized private fun start(app: Application) {
        if (running) return
        running = true
        val gen = ++generation
        val mainThread = Looper.getMainLooper().thread
        val handler = Handler(Looper.getMainLooper())
        val lastTick = java.util.concurrent.atomic.AtomicLong(SystemClock.uptimeMillis())
        handler.post(object : Runnable {
            override fun run() {
                if (gen != generation) return
                lastTick.set(SystemClock.uptimeMillis())
                handler.postDelayed(this, 1000)
            }
        })
        Thread({
            var reported = 0L
            val thresholdMs = SecureStore.loadWatchdogBlockMs(app) // read here, off the main thread
            while (gen == generation) {
                try { Thread.sleep(1000) } catch (_: InterruptedException) { return@Thread }
                val tick = lastTick.get()
                val blockedMs = SystemClock.uptimeMillis() - tick
                if (blockedMs > thresholdMs && tick != reported) {
                    reported = tick
                    val frames = mainThread.stackTrace.take(16).joinToString(" <- ") { it.toString() }
                    LogFile.logBlock("Watchdog", "main thread blocked ${blockedMs} ms: $frames")
                }
            }
        }, "main-watchdog").apply { isDaemon = true }.start()
    }
}
