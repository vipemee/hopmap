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
