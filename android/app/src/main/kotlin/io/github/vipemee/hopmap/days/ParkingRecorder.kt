package io.github.vipemee.hopmap.days

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.store.TraceStore
import io.github.vipemee.hopmap.util.LogFile

/**
 * D5: the link between the pure [ParkingRule] and the encrypted store. Runs off the main thread. It reads the
 * filtered trace that is already stored: no GPS request, no notification, no network. The upload to the viewer
 * copy (setting parking_upload_enabled, default OFF, docs/DAYS.md 9.3) is not built.
 */
object ParkingRecorder {
    private const val TAG = "Parking"

    /**
     * Called by the location service when the movement state becomes "walking". Reads the recent filtered trace,
     * applies the rule and stores a new record when there is one. Counts only in the log, never coordinates.
     */
    fun onWalking(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        try {
            val p = SecureStore.loadParkingParams(context)
            val store = SecureStore.parkingStore(context)
            val rows = store.loadTraceRowsBetween(TraceStore.KIND_FILTERED, nowMs - p.lookbackMin * 60_000L, nowMs + 60_000L)
            val fixes = VehicleWalks.apply(rows.mapNotNull { FixParser.parse(it) }.sortedBy { it.t }, SecureStore.loadVehicleWalks(context))
            val rec = ParkingRule.find(fixes, p)
            if (rec == null) { LogFile.log(TAG, "no parking from ${fixes.size} points"); return false }
            if (rec.at <= SecureStore.loadParkingLastAt(context)) return true // already recorded (or forgotten): nothing more to look for
            // DS5: found late, when the car has already left that place again: remember it as seen, show nothing.
            if (ParkingRule.leftAt(rec, fixes, p) != null) { SecureStore.saveParkingLastAt(context, rec.at); LogFile.log(TAG, "parking found, but the car left it again"); return false }
            store.saveParking(rec.at, rec.toJson(), p.keep)
            SecureStore.saveParkingLastAt(context, rec.at)
            SecureStore.logEvent(context, "parking_recorded", "")
            io.github.vipemee.hopmap.sync.DaysUploadRunner.markDirty(context)
            LogFile.log(TAG, "parking recorded from ${fixes.size} points")
            return true
        } catch (e: Exception) {
            LogFile.log(TAG, "detection failed: ${e.message}")
            return false
        }
    }

    /** DS5: how often the trace was read for the record [awayFor] since the phone left its place. */
    private var awayFor = 0L
    private var awayChecks = 0

    /**
     * DS5: called with every accepted position. When the phone is away from the parked place by a real drive, the trace says whether it left by
     * car (whatever the movement state believed); then the parking is over and the record is deleted. The trace is read at most
     * [ParkingParams.leaveChecks] times per departure; otherwise only one distance is computed. Returns true when the car left.
     */
    @Synchronized
    fun onPosition(context: Context, geojson: String): Boolean {
        try {
            val rec = latest(context) ?: return false
            val here = FixParser.parse(geojson) ?: return false
            val p = SecureStore.loadParkingParams(context)
            if (p.leaveM <= 0.0) return false
            if (awayFor != rec.at) { awayFor = rec.at; awayChecks = 0 }
            val away = io.github.vipemee.hopmap.util.Geo.distanceM(rec.lat, rec.lon, here.lat, here.lon)
            if (away <= p.leaveM) { awayChecks = 0; return false }
            if (away < p.minDriveM || awayChecks >= p.leaveChecks) return false
            awayChecks++
            val store = SecureStore.parkingStore(context)
            val now = System.currentTimeMillis()
            val fixes = (store.loadTraceRowsBetween(TraceStore.KIND_FILTERED, maxOf(rec.at, now - p.lookbackMin * 60_000L), now + 60_000L).mapNotNull { FixParser.parse(it) } + here)
                .distinctBy { it.t }.sortedBy { it.t } // the newest point may still wait in the thinning
            if (ParkingRule.leftAt(rec, fixes, p) == null) return false
            store.clearParking()
            SecureStore.saveParkingLastAt(context, maxOf(rec.at, SecureStore.loadParkingLastAt(context)))
            SecureStore.logEvent(context, "parking_left", "")
            io.github.vipemee.hopmap.sync.DaysUploadRunner.markDirty(context)
            LogFile.log(TAG, "the car left the parked place: parking removed")
            return true
        } catch (e: Exception) {
            LogFile.log(TAG, "leaving check failed: ${e.javaClass.simpleName}")
            return false
        }
    }

    /** The latest parking record, or null. */
    fun latest(context: Context): ParkingRecord? =
        try { SecureStore.parkingStore(context).loadParking().firstNotNullOfOrNull { ParkingRecord.fromJson(it) } } catch (e: Exception) { null }

    /** D5-2: the owner marks the place by hand (long press on the map). */
    fun markManual(context: Context, lat: Double, lon: Double, nowMs: Long = System.currentTimeMillis()) {
        val rec = ParkingRule.manual(lat, lon, nowMs)
        SecureStore.parkingStore(context).saveParking(rec.at, rec.toJson(), SecureStore.loadParkingParams(context).keep)
        SecureStore.saveParkingLastAt(context, maxOf(rec.at, SecureStore.loadParkingLastAt(context)))
        io.github.vipemee.hopmap.sync.DaysUploadRunner.markDirty(context)
    }

    /** The owner forgets the parking: the records are deleted, and the detection will not bring them back. */
    fun forget(context: Context) {
        val store = SecureStore.parkingStore(context)
        store.clearParking()
        SecureStore.saveParkingLastAt(context, maxOf(System.currentTimeMillis(), SecureStore.loadParkingLastAt(context)))
        io.github.vipemee.hopmap.sync.DaysUploadRunner.markDirty(context)
    }
}
