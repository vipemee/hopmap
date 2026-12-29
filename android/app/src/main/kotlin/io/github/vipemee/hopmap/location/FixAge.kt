package io.github.vipemee.hopmap.location

import android.content.Context
import android.location.Location
import android.os.SystemClock
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.sync.CheckSource

/**
 * R3: the age of a fix at the moment it is received. In the background Android hands out the same cached fix again and again, within
 * milliseconds: received now is not measured now. Pure except for the two wrappers at the end.
 */
object FixAge {
    /** By the clock that never jumps when the fix carries it ([fixElapsedNs] > 0), else by its wall time. Never negative. */
    fun ageMs(nowElapsedNs: Long, fixElapsedNs: Long, nowMs: Long, fixMs: Long): Long =
        (if (fixElapsedNs > 0L) (nowElapsedNs - fixElapsedNs) / 1_000_000L else nowMs - fixMs).coerceAtLeast(0L)

    /** [maxAgeMs] 0 = every fix counts as fresh (the older rule). */
    fun isOld(ageMs: Long, maxAgeMs: Long): Boolean = maxAgeMs > 0L && ageMs > maxAgeMs

    /**
     * Time and result of the last check after a cycle. A recent fix is a check made now. An old one is a check made when it was
     * measured, and never moves the last check back. [src]: what the fix is (CheckSource).
     */
    fun lastCheck(previousMs: Long, previousSrc: String?, fixMs: Long, src: String, old: Boolean, nowMs: Long): Pair<Long, String?> =
        if (!old) nowMs to src else if (fixMs > previousMs) minOf(fixMs, nowMs) to src else previousMs to previousSrc

    fun ageMs(loc: Location): Long = ageMs(SystemClock.elapsedRealtimeNanos(), loc.elapsedRealtimeNanos, System.currentTimeMillis(), loc.time)

    /** ST2 + R3: stores what this cycle's check got and when it was measured. True when the fix is old. */
    fun noteCheck(context: Context, loc: Location): Boolean {
        val old = isOld(context, loc)
        val src = CheckSource.classify(true, loc.provider, if (loc.hasAccuracy()) loc.accuracy else null, SecureStore.loadGoodAccuracyM(context))
        val (at, what) = lastCheck(SecureStore.loadLastCheckTs(context), SecureStore.loadLastCheckSrc(context), loc.time, src, old, System.currentTimeMillis())
        SecureStore.saveLastCheck(context, at, what ?: src)
        return old
    }

    fun isOld(context: Context, loc: Location): Boolean = isOld(ageMs(loc), MvSettings.ms(context, MvSettings.FIX_MAX_AGE_S))
}
