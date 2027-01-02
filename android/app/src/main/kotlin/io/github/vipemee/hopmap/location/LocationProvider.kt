package io.github.vipemee.hopmap.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.HandlerThread
import android.os.Looper
import androidx.core.content.ContextCompat
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.util.UsageStats
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Location WITHOUT any Google library (F-Droid, /e/OS, de-googled phones): only the platform
 * android.location.LocationManager — the AOSP FUSED_PROVIDER when present (API 31+), plus GPS
 * and NETWORK (on /e/OS, network = microG's location backends), all requested together, best
 * fix wins. Last-known lookups also read the free PASSIVE provider (fixes of other apps).
 * "Now" position: ALWAYS a fresh fix (never a cached one — a cached fix makes the effective
 * refresh cadence never better than the cache age). R3: Android itself delivers cached fixes to a
 * new listener, so a fix is judged by its own time (FixAge): an old one never ends the wait. The
 * newest old fix is returned ONLY when nothing newer came, with its own time (callers ask FixAge),
 * and serves the instant map display via lastKnown().
 *
 * Fix quality (like navigation apps): a single accuracy value never ends the wait early.
 * A fix is "qualified" (accepted immediately) only when it is complete (speed + bearing
 * present) with accuracy below the good-accuracy threshold; otherwise the best fix seen is
 * taken at the end of a max-wait window (a ceiling, not a fixed wait). Coarse fixes received
 * meanwhile are reported through onProvisional (displayed as provisional) and belong in the
 * RAW trace verbatim; only the qualified fix reaches the filtered trace.
 * All thresholds/timeouts are user settings (AGENTS.md rule), read from SecureStore.
 */
object LocationProvider {

    private const val TAG = "LocationProvider"

    /**
     * Dedicated background looper for the location callbacks: NEVER the main looper.
     * The onProvisional handlers do disk I/O (encrypted trace writes, log file) and must
     * not freeze the UI thread (ANR "HopMap ne répond pas"). UI callers hop to the main
     * thread themselves when they need to touch views.
     */
    private val callbackThread = HandlerThread("LocationCallbacks").also { it.start() }
    internal val callbackLooper: Looper = callbackThread.looper

    /**
     * A fix is "qualified" (ends the wait immediately) when it is complete — speed AND
     * bearing present, i.e. not a coarse network fix with only timestamp+accuracy — and its
     * accuracy is below the good-accuracy threshold. (A bare accuracy of 50 m let coarse
     * network fixes pass as final: wrong points published as "sharp 50 m".)
     */
    private fun isQualified(loc: Location, goodAccuracyM: Float, requireSpeed: Boolean): Boolean =
        loc.hasAccuracy() && loc.accuracy < goodAccuracyM && (!requireSpeed || loc.hasSpeed())

    /**
     * Keeps the most accurate fix seen; returns true when the wait can stop: either the fix
     * is qualified, or the max-wait ceiling elapsed since the first fix received.
     * GW1: a [held] fix (non-GPS, refused by the acceptance rule anyway) never ends the wait before the ceiling.
     */
    private fun keepBest(
        box: Array<Location?>,
        loc: Location,
        goodAccuracyM: Float,
        requireSpeed: Boolean,
        maxWaitMs: Long,
        firstFixAtMs: Long,
        maxAccuracyM: Float,
        held: (Location) -> Boolean,
    ): Boolean {
        fun candidate(l: Location) = GpsFirst.Candidate(l.provider == LocationManager.GPS_PROVIDER, if (l.hasAccuracy()) l.accuracy else null, held(l))
        if (GpsFirst.replaces(box[0]?.let { candidate(it) }, candidate(loc), maxAccuracyM)) box[0] = loc
        if (!held(loc) && isQualified(loc, goodAccuracyM, requireSpeed)) return true
        return firstFixAtMs > 0 && System.currentTimeMillis() - firstFixAtMs >= maxWaitMs
    }

    /** PS1: records where the fix came from (own_fresh, own_continuous, borrowed); buildGeoJson writes it as the point property `src`. */
    private fun tag(loc: Location, src: String): Location {
        loc.extras = (loc.extras ?: Bundle()).also { it.putString(PointSource.EXTRA, src) }
        return loc
    }

    /**
     * Platform providers to listen to, best first. NO Google Play Services (F-Droid, /e/OS,
     * de-googled phones): only android.location.LocationManager.
     * - FUSED_PROVIDER (API 31+) when the platform has one: AOSP fused provider (GPS + network);
     *   on a phone with Google services it is served by the system, without linking any GMS lib.
     * - GPS and NETWORK (on /e/OS, NETWORK = microG + BeaconDB/Mozilla-style backends).
     * All enabled ones are requested together; the best fix wins (keepBest).
     */
    private fun activeProviders(lm: LocationManager): List<String> {
        val out = mutableListOf<String>()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            try {
                if (lm.hasProvider(LocationManager.FUSED_PROVIDER) && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
                    out.add(LocationManager.FUSED_PROVIDER)
                }
            } catch (_: Exception) {
            }
        }
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (lm.isProviderEnabled(p)) out.add(p)
            } catch (_: Exception) {
            }
        }
        return out
    }

    /** M2: this app's own requests: how many are open, and when the last one ended. */
    private val ownOpen = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var ownClosedMs = 0L
    private fun ownOpened() { ownOpen.incrementAndGet() }
    private fun ownClosed() { ownClosedMs = System.currentTimeMillis(); ownOpen.decrementAndGet() }

    /** A position measured at [timeMs] answers a request of this app (or could: then it is not another app's gift). */
    fun isOwn(timeMs: Long): Boolean = ownOpen.get() > 0 || timeMs <= ownClosedMs

    /** F5: satellites used at the end of the last fresh-fix wait (the GNSS chip), and when. */
    @Volatile private var lastSatsUsed = -1
    @Volatile private var lastSatsAtMs = 0L

    /** F5: the satellites used by a fix wait that ended within [maxAgeMs], or null (a borrowed or continuous fix has no such measure). */
    fun satsUsedRecent(maxAgeMs: Long = 60_000L): Int? = lastSatsUsed.takeIf { it >= 0 && System.currentTimeMillis() - lastSatsAtMs in 0..maxAgeMs }

    /**
     * Always requests a FRESH fix (the last-known cache is never served here — see class doc).
     * onProvisional is called for each non-qualified (coarse) fix received while waiting, so the
     * caller can display it immediately marked as provisional and update it in place when a
     * refined fix arrives. When nothing new came, the newest fix Android knows is returned with its own time: ask
     * [FixAge.isOld] before taking it for the position of now. Throws only when there is no fix at all.
     */
    @Throws(Exception::class)
    fun getFreshLocation(
        context: Context,
        longWait: Boolean = false, // BF2: a retry after a coarse motion cycle waits longer for a real GPS fix
        longWaitMaxMs: Long = Long.MAX_VALUE, // GW4: the limit of that wait for an alarm
        onProvisional: ((Location) -> Unit)? = null,
    ): Location {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Location permission missing")
        }
        val timeoutS = if (longWait) minOf(SecureStore.loadMotionRetryWaitS(context), (longWaitMaxMs / 1000L).coerceAtLeast(1L)) else SecureStore.loadLocationTimeoutS(context)
        val maxWaitMs = if (longWait) timeoutS * 1000L else SecureStore.loadLocationMaxWaitMs(context)
        // A2-1: a speed is required to qualify only when the device is moving — a stationary
        // phone has no meaningful speed/bearing and used to keep the GPS on for the full window.
        // AT1: during the after-trip watch a speedless fix must not end the wait, it could not show that the ride goes on.
        val requireSpeed = MovementState.fromLabel(SecureStore.loadMovementClass(context)) != MovementState.STOPPED || AfterTripWatch.active(context)
        // MV12: the wait grows from 5 s to 10 s while 8 or more satellites are used and the state is not stopped (experiment, setting).
        val extP = SecureStore.loadFixWaitExtParams(context)
        val probeRef = java.util.concurrent.atomic.AtomicReference<GnssProbe?>(null)
        val extended = java.util.concurrent.atomic.AtomicBoolean(false)
        val waitNow = { FixWait.effectiveMaxWaitMs(maxWaitMs, extP.waitMs, probeRef.get()?.usedNow() ?: -1, extP.minSatellites, !requireSpeed && !io.github.vipemee.hopmap.auth.MvSettings.flag(context, io.github.vipemee.hopmap.auth.MvSettings.EXT_WAIT_STOPPED), extP.enabled).also { if (it > maxWaitMs) extended.set(true) } }
        val goodAccuracyM = SecureStore.loadGoodAccuracyM(context)

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        // A2-3: in a vehicle the GNSS request stays open — take its newest fix, no new request.
        ContinuousGnss.latestNewerThan(SecureStore.loadLastFixSensorMs(context), SecureStore.loadPassiveMaxAgeMs(context))?.let {
            LogFile.log(TAG, "position: continuous GNSS fix (age ${(System.currentTimeMillis() - it.time) / 1000} s, accuracy=${it.accuracy} m)")
            SecureStore.saveLastFixSensorMs(context, it.time)
            UsageStats.global.locationCycle("continuous")
            return tag(it, PointSource.OWN_CONTINUOUS)
        }
        // A2-4: a fix another app (navigation, sports…) obtained moments ago is free: reuse it
        // instead of powering the GPS. Only if it is recent, accurate, NEWER than the last fix
        // we used (never our own previous fix again), and carries a speed when one is needed.
        val borrowGpsOnly = io.github.vipemee.hopmap.auth.MvSettings.flag(context, io.github.vipemee.hopmap.auth.MvSettings.BORROW_GPS_ONLY)
        val borrowMaxAgeMs = io.github.vipemee.hopmap.auth.MvSettings.ms(context, io.github.vipemee.hopmap.auth.MvSettings.BORROW_MAX_AGE_S)
        borrowableFix(
            // F6: a fix borrowed from another app counts only as a GPS fix, at most [mv_borrow_max_age_s] old (a fused or older fix hid a car ride for 19 minutes)
            candidates = lastKnownAll(lm).filter { !borrowGpsOnly || it.provider == LocationManager.GPS_PROVIDER },
            nowMs = System.currentTimeMillis(),
            maxAgeMs = minOf(SecureStore.loadPassiveMaxAgeMs(context), if (borrowMaxAgeMs > 0L) borrowMaxAgeMs else Long.MAX_VALUE),
            maxAccuracyM = SecureStore.loadPassiveMaxAccuracyM(context),
            requireSpeed = requireSpeed,
            lastUsedSensorMs = SecureStore.loadLastFixSensorMs(context),
        )?.let {
            LogFile.log(TAG, "position: borrowed a fix from another app (provider=${it.provider}, age ${(System.currentTimeMillis() - it.time) / 1000} s, accuracy=${it.accuracy} m), GPS not started")
            SecureStore.saveLastFixSensorMs(context, it.time)
            UsageStats.global.locationCycle("borrowed")
            return tag(it, PointSource.BORROWED)
        }
        val t0 = System.currentTimeMillis()
        val box = arrayOfNulls<Location>(1)
        val firstFixAt = java.util.concurrent.atomic.AtomicLong(0L)
        val latch = CountDownLatch(1)
        val oldFix = java.util.concurrent.atomic.AtomicReference<Location?>(null)
        val maxAgeMs = io.github.vipemee.hopmap.auth.MvSettings.ms(context, io.github.vipemee.hopmap.auth.MvSettings.FIX_MAX_AGE_S)
        // GW1: a precise fused fix that the acceptance rule refuses anyway must not take the GPS its time to answer.
        val providers = activeProviders(lm)
        val maxAccM = SecureStore.loadMaxAccuracyM(context)
        val gpsFirst = io.github.vipemee.hopmap.auth.MvSettings.flag(context, io.github.vipemee.hopmap.auth.MvSettings.GPS_FIRST)
        val stateNow = MovementState.fromLabel(SecureStore.loadMovementClass(context))
        val lastGpsMs = PositionGate.lastGpsMs(context)
        val gpsGuardMs = SecureStore.loadGpsGuardMs(context)
        val heldSeen = java.util.concurrent.atomic.AtomicBoolean(false)
        val held = { l: Location -> GpsFirst.holds(gpsFirst, LocationManager.GPS_PROVIDER in providers, l.provider == LocationManager.GPS_PROVIDER, stateNow, lastGpsMs, l.time, gpsGuardMs) }
        val answers = GpsFacts.Answers()
        val gpsAgeBefore = lastKnownAgeMs(lm, LocationManager.GPS_PROVIDER)
        val listener = LocationListener { loc ->
            answers.add(loc.provider, System.currentTimeMillis() - t0, FixAge.ageMs(loc))
            // R3: a cached fix: neither an answer nor a provisional position. The wait goes on for a newer one.
            if (FixAge.isOld(FixAge.ageMs(loc), maxAgeMs)) {
                if (loc.time > (oldFix.get()?.time ?: 0L)) oldFix.set(loc)
                return@LocationListener
            }
            firstFixAt.compareAndSet(0L, System.currentTimeMillis())
            // Don't stop at the first (often coarse network) fix: report it as provisional,
            // keep the best one, and finish early only on a qualified fix or at the max-wait ceiling.
            if (!isQualified(loc, goodAccuracyM, requireSpeed)) {
                onProvisional?.let {
                    try {
                        it(loc)
                    } catch (e: Exception) {
                        LogFile.log(TAG, "provisional callback error: ${e.message}")
                    }
                }
            }
            if (held(loc)) heldSeen.set(true)
            if (keepBest(box, loc, goodAccuracyM, requireSpeed, waitNow(), firstFixAt.get(), maxAccM, held)) latch.countDown()
        }
        if (providers.isEmpty()) {
            throw Exception("No active location provider (location off?)")
        }
        // Continuous updates for the duration of the window (requestSingleUpdate is deprecated
        // and gave only ONE fix per provider, so a coarse first fix could never be refined).
        val intervalMs = SecureStore.loadFusedIntervalMs(context)
        ownOpened()
        for (p in providers) {
            try {
                lm.requestLocationUpdates(p, intervalMs, 0f, listener, callbackLooper)
            } catch (e: Exception) {
                LogFile.log(TAG, "requestLocationUpdates($p) failed: ${e.message}")
            }
        }
        // MV6: what the GNSS chip saw during the wait, logged only when the wait ends without a GPS fix
        val probe = if (LocationManager.GPS_PROVIDER in providers) GnssProbe.open(context, android.os.Handler(callbackLooper)) else null
        probeRef.set(probe)
        var satsUsed = -1
        try {
            // B3-3: the cap is enforced by the clock, not only when another fix happens to arrive (a lone coarse fix used
            // to leave the wait open until the 15 s timeout).
            while (true) {
                val left = FixWait.remainingMs(System.currentTimeMillis(), t0, firstFixAt.get(), box[0]?.takeIf { it.hasAccuracy() }?.accuracy, waitNow(), timeoutS * 1000L, maxAccM)
                if (left <= 0L || latch.await(minOf(left, 250L), TimeUnit.MILLISECONDS)) break
            }
        } finally {
            lm.removeUpdates(listener)
            ownClosed()
            satsUsed = probe?.usedNow() ?: -1
            if (satsUsed >= 0) { lastSatsUsed = satsUsed; lastSatsAtMs = System.currentTimeMillis() } // F5
            probe?.stop()?.let { gnss -> if (box[0]?.provider != LocationManager.GPS_PROVIDER) LogFile.log(TAG, GpsFacts.of(context, System.currentTimeMillis() - t0, longWait, box[0]?.provider, answers, gpsAgeBefore, gnss)) }
            UsageStats.global.gnssWindow(System.currentTimeMillis() - t0)
            UsageStats.global.locationCycle("fresh")
            val best = box[0]
            if (best == null || !best.hasAccuracy() || best.accuracy > SecureStore.loadMaxAccuracyM(context)) {
                UsageStats.global.coarseCycle(System.currentTimeMillis() - t0)
            }
        }
        box[0]?.let {
            LogFile.log(TAG, "fix wait: ${System.currentTimeMillis() - t0} ms (base $maxWaitMs ms, extended=${extended.get()}, satellites used=${satsUsed}, waited past non-GPS=${heldSeen.get()}), outcome=${if (it.provider == LocationManager.GPS_PROVIDER) "GPS" else "coarse"}")
            LogFile.log(TAG, "position: fresh fix in ${System.currentTimeMillis() - t0} ms, provider=${it.provider}, accuracy=${if (it.hasAccuracy()) it.accuracy else -1f} m (providers=${providers.joinToString()})")
            SecureStore.saveLastFixSensorMs(context, it.time)
            return tag(it, PointSource.OWN_FRESH)
        }
        listOfNotNull(oldFix.get(), bestLastKnown(lm)).maxByOrNull { it.time }?.let {
            LogFile.log(TAG, "position: nothing new in ${System.currentTimeMillis() - t0} ms, last known fix kept with its own time (age ${FixAge.ageMs(it) / 1000} s, provider=${it.provider})")
            SecureStore.saveLastFixSensorMs(context, maxOf(it.time, SecureStore.loadLastFixSensorMs(context)))
            return tag(it, if (it === oldFix.get()) PointSource.OWN_FRESH else PointSource.BORROWED)
        }
        throw Exception("No position available (location off?)")
    }

    /**
     * D8: a short fix lease for the arrow screen: the same platform providers as above, one fix every [intervalMs] (setting),
     * delivered on the background looper to [onFix]. Nothing is written anywhere; the caller judges each fix with the F2 rule
     * (PositionGate, commit=false). The lease lives only as long as the caller keeps it: close() removes the updates (the
     * arrow screen closes it when it pauses or finishes). Returns null without the location permission or without a provider.
     */
    fun openLease(context: Context, intervalMs: Long, onFix: (Location) -> Unit): AutoCloseable? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = activeProviders(lm)
        if (providers.isEmpty()) return null
        val listener = LocationListener { loc -> try { onFix(loc) } catch (e: Exception) { LogFile.log(TAG, "lease callback error: ${e.message}") } }
        val t0 = System.currentTimeMillis()
        var n = 0
        for (p in providers) {
            try { lm.requestLocationUpdates(p, intervalMs, 0f, listener, callbackLooper); n++ } catch (e: Exception) { LogFile.log(TAG, "lease requestLocationUpdates($p) failed: ${e.message}") }
        }
        if (n == 0) return null
        ownOpened()
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        LogFile.log(TAG, "fix lease opened ($n providers, ${intervalMs} ms)")
        return AutoCloseable {
            lm.removeUpdates(listener)
            if (open.getAndSet(false)) ownClosed()
            UsageStats.global.gnssWindow(System.currentTimeMillis() - t0)
            LogFile.log(TAG, "fix lease closed after ${(System.currentTimeMillis() - t0) / 1000} s")
        }
    }

    /** Last known position (no network/GPS wait) — immediate display on the map. */
    fun lastKnown(context: Context): Location? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return bestLastKnown(lm)
    }

    /** Newest last-known fix of any platform provider; PASSIVE includes fixes other apps obtained (free). */
    private fun bestLastKnown(lm: LocationManager): Location? = lastKnownAll(lm).maxByOrNull { it.time }

    private fun lastKnownAgeMs(lm: LocationManager, provider: String): Long? =
        try { lm.getLastKnownLocation(provider)?.let { FixAge.ageMs(it) } } catch (e: Exception) { null }

    /** Last-known fix of every platform provider (PASSIVE = whatever fix any app got last). */
    private fun lastKnownAll(lm: LocationManager): List<Location> {
        val providers = mutableListOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) providers.add(LocationManager.FUSED_PROVIDER)
        return providers.mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (e: Exception) { null } }
    }


    private fun borrowableFix(
        candidates: List<Location>,
        nowMs: Long,
        maxAgeMs: Long,
        maxAccuracyM: Float,
        requireSpeed: Boolean,
        lastUsedSensorMs: Long,
    ): Location? {
        if (maxAgeMs <= 0) return null
        return FixReuse.pickBorrowable(
            candidates.map { FixReuse.Fix(it, it.time, if (it.hasAccuracy()) it.accuracy else null, it.hasSpeed()) },
            nowMs, maxAgeMs, maxAccuracyM, requireSpeed, lastUsedSensorMs,
        )
    }

    /**
     * Serializes the position as GeoJSON (RFC 7946): geometry = Point [lon, lat, alt?],
     * properties = ISO-8601 UTC timestamp, accuracy_m (68% confidence radius), altitude_m,
     * speed_mps, bearing_deg, provider. This plaintext is then encrypted with MLS.
     */
    fun buildGeoJson(loc: Location): String {
        val feature = JSONObject()
        feature.put("type", "Feature")
        val coords = JSONArray()
        coords.put(loc.longitude)
        coords.put(loc.latitude)
        if (loc.hasAltitude()) {
            coords.put(loc.altitude)
        }
        val geom = JSONObject()
        geom.put("type", "Point")
        geom.put("coordinates", coords)
        feature.put("geometry", geom)
        val props = JSONObject()
        props.put("timestamp", geojsonTimestamp(loc.time))
        props.put("accuracy_m", if (loc.hasAccuracy()) loc.accuracy else JSONObject.NULL)
        if (loc.hasAltitude()) props.put("altitude_m", loc.altitude)
        if (loc.hasSpeed()) props.put("speed_mps", loc.speed)
        if (loc.hasBearing()) props.put("bearing_deg", loc.bearing)
        PointSource.write(props, loc.extras?.getString(PointSource.EXTRA)) // PS1: where the fix came from (optional)
        props.put("provider", loc.provider)
        feature.put("properties", props)
        return feature.toString() // CR-C7: compact, it is stored or padded as is
    }

    /**
     * Stamps a GeoJSON point with the sampling metadata for the export/history:
     * "sampling_interval_ms" = the adaptive interval that governed this acquisition,
     * "provisional" = true for coarse fixes received while waiting for a refined one, and
     * "movement" = the movement state (stopped/walking/vehicle) at acquisition time, so a
     * clicked point can show a motion-type icon.
     */
    fun stampGeoJson(geojson: String, intervalMs: Long?, provisional: Boolean = false, movement: String? = null, steps: Long? = null, gapMovement: String? = null, gapReason: String? = null): String {
        return try {
            val o = JSONObject(geojson)
            val p = o.optJSONObject("properties") ?: JSONObject().also { o.put("properties", it) }
            if (gapReason != null) p.put("gap_reason", gapReason)
            if (intervalMs != null && intervalMs > 0) p.put("sampling_interval_ms", intervalMs)
            if (provisional) p.put("provisional", true)
            if (movement != null) p.put("movement", movement)
            if (steps != null) p.put("steps", steps)
            if (gapMovement != null) p.put("gap_movement", gapMovement)
            o.toString()
        } catch (e: Exception) {
            geojson
        }
    }

    fun geojsonTimestamp(timeMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(timeMs))
    }
}
