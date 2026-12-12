package io.github.vipemee.hopmap.sync

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.util.UsageStats

/**
 * B3-2: exponential backoff (1, 2, 5, 15 min, a setting) after a REAL connection error. While it waits, an upload slot does
 * nothing on the network: no request, no radio, no wake lock beyond the alarm that called it. It ends at the first answer
 * from a server, at a "network available" callback of the system, or at the first success.
 * A refusal or a damaged remote file is not a connection error (B1-4 handles those with its own backoff).
 */
object NetBackoff {
    private const val TAG = "NetBackoff"

    fun waiting(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        UploadBackoff.waiting(SecureStore.loadNetFailures(context), SecureStore.loadNetLastFailureTs(context), nowMs,
            UploadBackoff.parseNetSteps(SecureStore.loadNetBackoffCsv(context)))

    /** Counts [e] when it is a connection error; returns true when it was one. */
    fun noteFailure(context: Context, e: Exception, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!UploadFailure.meansOffline(UploadFailure.classify(e))) return false
        val n = SecureStore.loadNetFailures(context) + 1
        SecureStore.saveNetFailures(context, n)
        SecureStore.saveNetLastFailureTs(context, nowMs)
        val wait = UploadBackoff.delayMs(n, UploadBackoff.parseNetSteps(SecureStore.loadNetBackoffCsv(context)))
        LogFile.log(TAG, "connection error $n: uploads wait ${wait / 60_000} min")
        return true
    }

    /** A server answered or the system says a network is available. */
    fun reset(context: Context, why: String) {
        if (SecureStore.loadNetFailures(context) == 0) return
        SecureStore.saveNetFailures(context, 0)
        LogFile.log(TAG, "network backoff ends ($why)")
    }

    /** A slot skipped because of the backoff, counted for the hourly line. */
    fun noteSkippedSlot() { UsageStats.global.backedOffSlot() }

    /** Registered once by the application: a network that becomes available ends the wait. */
    fun installCallback(app: Context) {
        try {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { reset(app, "network available") }
            })
        } catch (e: Exception) {
            LogFile.log(TAG, "no network callback: ${e.message}")
        }
    }
}