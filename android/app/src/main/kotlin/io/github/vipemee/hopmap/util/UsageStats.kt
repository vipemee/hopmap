package io.github.vipemee.hopmap.util

import org.json.JSONObject

/**
 * F1-3: cheap hourly usage counters, to find out where the battery goes.
 *
 * Counters live in memory only and are written to the diagnostic log as ONE line (and cleared)
 * when an event arrives more than [intervalMs] after the last flush: no timer, no alarm, no extra
 * wake-up. If the process is killed, the partial hour is lost (acceptable for a diagnostic).
 * Nothing here ever holds a position, a login or a URL: only counts, durations and byte totals.
 */
class UsageStats(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val sink: (String) -> Unit = { LogFile.log("UsageStats", it) },
    @Volatile var intervalMs: Long = 3_600_000L,
) {
    /** MV6: extra text for the hourly line (the phone's battery level and plugged state); set once by the app. */
    @Volatile var extra: () -> String = { "" }
    private var windowStartMs = nowMs()
    private var cycles = 0
    private var cyclesBySource = LinkedHashMap<String, Int>()
    private var gnssWindowMs = 0L
    private var gnssContinuousSinceMs = 0L // 0 = off
    private var alarmWakes = 0
    private var freeSeen = 0 // M2: GPS positions of other apps that arrived
    private var freeKept = 0
    private var freeListenMs = 0L
    private var freeSinceMs = 0L // 0 = not listening
    private var rawCoarseNotStored = 0 // F4-4: coarse measurements counted but not stored in the raw trace
    private var thinnedOut = 0 // F4-3: vehicle points dropped by the thinning
    private var motionAccepted = 0 // B3-1: significant-motion triggers that advanced a cycle
    private var motionSuppressed = 0 // B3-1: triggers inside the cooldown (no cycle pulled forward)
    private var detectAccepted = 0 // AT2: of motionAccepted, those of the motion-detect sensor
    private var detectSuppressed = 0
    private var motionRetries = 0 // BF2: quick retries after a motion-triggered cycle with no acceptable fix
    private var coarseFixes = 0 // B3-3: cycles whose best fix was coarser than the maximum accuracy
    private var wastedGnssMs = 0L // B3-3: GPS-on time of those cycles
    private var backedOffSlots = 0 // B3-2: upload slots skipped by the network backoff
    private var histBatches = 0 // MV5: history batch files written
    private var histNamesTaken = 0 // MV5: conditional PUTs answered 412 (the name was taken)
    private val serviceStarts = LinkedHashMap<String, Int>() // N1: foreground service starts by cause
    private val http = LinkedHashMap<String, LongArray>() // kind -> [count, bytesOut, bytesIn]
    private val stateMs = LinkedHashMap<String, Long>()
    private var currentState: String? = null
    // F9-7: per-day upload counters by kind (own window of dayIntervalMs, separate from the hourly one).
    @Volatile var dayIntervalMs: Long = 86_400_000L
    private var dayStartMs = nowMs()
    private val dayUploads = LinkedHashMap<String, LongArray>() // kind -> [requests, bytes out]
    private var dayChecks = 0L
    private var dayChecksBytes = 0L
    private var daySlotsWithUpload = 0
    private var stateSinceMs = 0L

    /** One location acquisition. [source] = "continuous", "borrowed" or "fresh". */
    @Synchronized fun locationCycle(source: String) {
        maybeFlush() // the closing window is written first: this event belongs to the new one
        cycles++
        cyclesBySource[source] = (cyclesBySource[source] ?: 0) + 1
    }

    /** N1: one start of the location foreground service, by cause (user, app_open, system_restart, other). */
    @Synchronized fun serviceStart(cause: String) {
        maybeFlush()
        serviceStarts[cause] = (serviceStarts[cause] ?: 0) + 1
    }

    /** GNSS powered for a bounded acquisition window of [ms]. */
    @Synchronized fun gnssWindow(ms: Long) {
        maybeFlush() // the closing window is written first: this event belongs to the new one
        gnssWindowMs += ms.coerceAtLeast(0L)
    }

    @Synchronized fun continuousGnss(on: Boolean) {
        maybeFlush() // the closing window is written first: this event belongs to the new one
        val now = nowMs()
        if (on && gnssContinuousSinceMs == 0L) gnssContinuousSinceMs = now
        if (!on && gnssContinuousSinceMs != 0L) {
            gnssWindowMs += now - gnssContinuousSinceMs
            gnssContinuousSinceMs = 0L
        }
    }

    /** M2: a GPS position another app paid for; [kept]: it goes to the acceptance rule, else it came too soon after the last one. */
    @Synchronized fun freeGpsFix(kept: Boolean) {
        maybeFlush()
        freeSeen++
        if (kept) freeKept++
    }

    /** M2: how long HopMap listens for them (listening itself starts no GPS). */
    @Synchronized fun freeGpsListening(on: Boolean) {
        maybeFlush()
        val now = nowMs()
        if (on && freeSinceMs == 0L) freeSinceMs = now
        if (!on && freeSinceMs != 0L) { freeListenMs += now - freeSinceMs; freeSinceMs = 0L }
    }

    private fun freeListenedMs(now: Long) = freeListenMs + if (freeSinceMs != 0L) now - freeSinceMs else 0L

    @Synchronized fun alarmWake() {
        maybeFlush() // the closing window is written first: this event belongs to the new one
        alarmWakes++
    }

    /** F4-4: a coarse measurement was not stored in the raw trace. */
    @Synchronized fun rawCoarseNotStored() {
        maybeFlush()
        rawCoarseNotStored++
    }

    /** B3-1: a significant-motion trigger, [accepted] = it may advance a cycle. */
    @Synchronized fun motionTrigger(accepted: Boolean, motionDetect: Boolean = false) {
        maybeFlush()
        if (accepted) motionAccepted++ else motionSuppressed++
        if (motionDetect) { if (accepted) detectAccepted++ else detectSuppressed++ } // AT2: the share of the totals above
    }

    /** BF2: a retry cycle was scheduled after a motion-triggered cycle without an acceptable fix. */
    @Synchronized fun motionRetry() {
        maybeFlush()
        motionRetries++
    }

    /** B3-3: a cycle ended with no fix better than the maximum accuracy after [ms] of GPS time (wasted). */
    @Synchronized fun coarseCycle(ms: Long) {
        maybeFlush()
        coarseFixes++
        wastedGnssMs += ms.coerceAtLeast(0L)
    }

    /** B3-2: an upload slot did nothing because of the network backoff. */
    @Synchronized fun backedOffSlot() {
        maybeFlush()
        backedOffSlots++
    }

    /** F4-3: [n] vehicle points were dropped by the thinning (not stored, not queued). */
    @Synchronized fun thinnedOut(n: Int) {
        maybeFlush()
        thinnedOut += n
    }

    @Synchronized fun httpRequest(kind: String, bytesOut: Long, bytesIn: Long) {
        maybeFlush() // the closing window is written first: this event belongs to the new one
        val a = http.getOrPut(kind) { LongArray(3) }
        a[0]++
        a[1] += bytesOut.coerceAtLeast(0L)
        a[2] += bytesIn.coerceAtLeast(0L)
        // F9-7: uploads of the day by kind (successful or not, the bytes left the phone).
        if (kind.startsWith("PUT:")) {
            val u = dayUploads.getOrPut(uploadKind(kind)) { LongArray(2) }
            u[0]++
            u[1] += bytesOut.coerceAtLeast(0L)
        }
    }

    /** MV5: one history batch file was written; [namesTaken] names answered 412 before a free one was found. */
    @Synchronized fun histBatch(namesTaken: Int) {
        maybeFlush()
        histBatches++
        histNamesTaken += namesTaken
    }

    /** F9-7: a slot that really uploaded something (counted once per slot, not per request). */
    @Synchronized fun uploadSlot() {
        maybeFlush()
        daySlotsWithUpload++
    }

    /** F9-7: one conditional check request (the F6 watch request). */
    @Synchronized fun check(bytesOut: Long, bytesIn: Long) {
        maybeFlush()
        dayChecks++
        dayChecksBytes += bytesOut.coerceAtLeast(0L) + bytesIn.coerceAtLeast(0L)
    }

    private fun uploadKind(httpKind: String): String = when (httpKind.substringAfter(':').substringBefore('(')) {
        "pos" -> "position"
        "hist" -> "history"
        "viewer" -> "viewer_copy"
        "days" -> "days"
        "parking" -> "parking"
        "status" -> "status"
        "watch" -> "watch"
        else -> "other"
    }

    private fun flushDay(now: Long) {
        var n = 0L; var bytes = 0L
        for (u in dayUploads.values) { n += u[0]; bytes += u[1] }
        val sb = StringBuilder("daily upload counters over ${(now - dayStartMs) / 3_600_000} h: ")
        sb.append("uploads=$n slots_with_upload=$daySlotsWithUpload bytes_out=${bytes}B")
        if (dayUploads.isNotEmpty()) sb.append(dayUploads.entries.joinToString(prefix = " [", postfix = "]", separator = " ") { "${it.key}:${it.value[0]}/${it.value[1]}B" })
        sb.append(" checks=$dayChecks check_bytes=${dayChecksBytes}B")
        sink(sb.toString())
        dayStartMs = now
        dayUploads.clear()
        dayChecks = 0L
        dayChecksBytes = 0L
        daySlotsWithUpload = 0
    }

    /** The movement state was (re)written; time is attributed to the previous state. */
    @Synchronized fun movementState(state: String) {
        maybeFlush() // the closing window is written first: this event belongs to the new one
        val now = nowMs()
        accrueState(now)
        currentState = state
        stateSinceMs = now
    }

    private fun accrueState(now: Long) {
        val s = currentState ?: return
        if (now > stateSinceMs) stateMs[s] = (stateMs[s] ?: 0L) + (now - stateSinceMs)
        stateSinceMs = now
    }

    private fun maybeFlush() {
        val now = nowMs()
        if (now - dayStartMs >= dayIntervalMs) flushDay(now)
        if (now - windowStartMs >= intervalMs) flush(now)
    }

    /** Writes the line and starts a new window. */
    @Synchronized fun flush(now: Long = nowMs()) {
        val line = formatLine(now)
        sink(line)
        windowStartMs = now
        cycles = 0
        cyclesBySource = LinkedHashMap()
        gnssWindowMs = 0L
        if (gnssContinuousSinceMs != 0L) gnssContinuousSinceMs = now
        alarmWakes = 0
        freeSeen = 0; freeKept = 0; freeListenMs = 0L
        if (freeSinceMs != 0L) freeSinceMs = now
        rawCoarseNotStored = 0
        thinnedOut = 0
        motionAccepted = 0; motionSuppressed = 0; motionRetries = 0; coarseFixes = 0; wastedGnssMs = 0L; backedOffSlots = 0; histBatches = 0; histNamesTaken = 0; serviceStarts.clear()
        http.clear()
        stateMs.clear()
        if (currentState != null) stateSinceMs = now
    }

    private fun gnssTotalMs(now: Long) =
        gnssWindowMs + if (gnssContinuousSinceMs != 0L) now - gnssContinuousSinceMs else 0L

    private fun formatLine(now: Long): String {
        accrueState(now)
        val sb = StringBuilder("hourly counters over ${(now - windowStartMs) / 60_000} min: ")
        sb.append("location_cycles=$cycles")
        extra().let { if (it.isNotEmpty()) sb.append(' ').append(it) }
        if (cyclesBySource.isNotEmpty()) sb.append(cyclesBySource.entries.joinToString(prefix = " (", postfix = ")", separator = " ") { "${it.key}=${it.value}" })
        sb.append(" gnss_on_min=").append(fmt1(gnssTotalMs(now) / 60_000.0))
        sb.append(" alarm_wakes=$alarmWakes")
        freeListenedMs(now).let { if (it > 0L) sb.append(" free_gps_listen_min=${fmt1(it / 60_000.0)} free_gps_seen=$freeSeen free_gps_kept=$freeKept") }
        if (rawCoarseNotStored > 0) sb.append(" raw_coarse_not_stored=$rawCoarseNotStored")
        if (thinnedOut > 0) sb.append(" vehicle_points_thinned=$thinnedOut")
        if (motionAccepted + motionSuppressed > 0) sb.append(" motion_triggers=$motionAccepted motion_suppressed=$motionSuppressed")
        if (motionRetries > 0) sb.append(" motion_retries=$motionRetries")
        if (coarseFixes > 0) sb.append(" coarse_fix_cycles=$coarseFixes wasted_gnss_s=${wastedGnssMs / 1000}")
        if (backedOffSlots > 0) sb.append(" slots_backed_off=$backedOffSlots")
        if (histBatches > 0 || histNamesTaken > 0) sb.append(" hist_batches=$histBatches hist_names_taken=$histNamesTaken")
        if (serviceStarts.isNotEmpty()) sb.append(" service_starts=").append(serviceStarts.entries.joinToString(",") { "${it.key}:${it.value}" })
        val failed = http.entries.filter { it.key.endsWith("(failed)") }.sumOf { it.value[0] }
        if (failed > 0) sb.append(" http_failed=$failed")
        var n = 0L; var out = 0L; var inn = 0L
        for (a in http.values) { n += a[0]; out += a[1]; inn += a[2] }
        sb.append(" http=$n out=${out}B in=${inn}B")
        if (http.isNotEmpty()) sb.append(http.entries.joinToString(prefix = " [", postfix = "]", separator = " ") { "${it.key}:${it.value[0]}" })
        if (stateMs.isNotEmpty()) sb.append(" state_min=").append(stateMs.entries.joinToString(",") { "${it.key}:${fmt1(it.value / 60_000.0)}" })
        return sb.toString()
    }

    /** Counters of the current (unflushed) window, for the export. */
    @Synchronized fun snapshotJson(): JSONObject {
        val now = nowMs()
        accrueState(now)
        return JSONObject().apply {
            put("windowMinutes", (now - windowStartMs) / 60_000)
            put("locationCycles", cycles)
            put("gnssOnMinutes", gnssTotalMs(now) / 60_000.0)
            put("alarmWakes", alarmWakes)
            put("freeGpsListenMinutes", freeListenedMs(now) / 60_000.0); put("freeGpsSeen", freeSeen); put("freeGpsKept", freeKept)
            put("rawCoarseNotStored", rawCoarseNotStored)
            put("vehiclePointsThinned", thinnedOut)
            put("motionTriggers", motionAccepted); put("motionSuppressed", motionSuppressed)
            put("motionDetectTriggers", detectAccepted); put("motionDetectSuppressed", detectSuppressed)
            put("motionRetries", motionRetries)
            put("coarseFixCycles", coarseFixes); put("wastedGnssSeconds", wastedGnssMs / 1000)
            put("slotsBackedOff", backedOffSlots)
            put("histBatches", histBatches); put("histNamesTaken", histNamesTaken)
            put("http", JSONObject().also { h ->
                for ((k, a) in http) h.put(k, JSONObject().put("count", a[0]).put("bytesOut", a[1]).put("bytesIn", a[2]))
            })
            put("stateMinutes", JSONObject().also { s -> for ((k, v) in stateMs) s.put(k, v / 60_000.0) })
            put("uploadsToday", JSONObject().also { d ->
                d.put("windowHours", (now - dayStartMs) / 3_600_000)
                d.put("slotsWithUpload", daySlotsWithUpload)
                d.put("checks", dayChecks)
                d.put("checkBytes", dayChecksBytes)
                for ((k, u) in dayUploads) d.put(k, JSONObject().put("requests", u[0]).put("bytesOut", u[1]))
            })
        }
    }

    private fun fmt1(v: Double) = String.format(java.util.Locale.US, "%.1f", v)

    companion object {
        /** Process-wide instance used by the app. */
        val global = UsageStats()

        /** Short, path-free category of a request, for the counters ("PUT:pos", "PROPFIND:dav", "POST:ocs"). */
        fun httpKind(method: String, path: String): String {
            val p = path.lowercase()
            val cat = when {
                "/ocs/" in p -> "ocs"
                "/login/" in p || "/index.php" in p -> "login"
                "keystore.sealed" in p || "viewer-delta" in p -> "viewer"
                "/days/" in p -> "days"
                "parking.sealed" in p -> "parking"
                "watch.req" in p || "/watch/" in p -> "watch"
                "status.sealed" in p -> "status"
                "/pos" in p -> "pos"
                "/hist" in p -> "hist"
                "/mls" in p -> "mls"
                else -> "dav"
            }
            return "$method:$cat"
        }
    }
}
