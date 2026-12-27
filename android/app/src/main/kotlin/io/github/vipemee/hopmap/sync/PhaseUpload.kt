package io.github.vipemee.hopmap.sync

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.days.DaysRepository
import io.github.vipemee.hopmap.days.Fix
import io.github.vipemee.hopmap.days.FixParser
import io.github.vipemee.hopmap.days.ParkingRecord
import io.github.vipemee.hopmap.phases.BaseLabels
import io.github.vipemee.hopmap.phases.DayLabelStore
import io.github.vipemee.hopmap.phases.Label
import io.github.vipemee.hopmap.phases.LabelCodec
import io.github.vipemee.hopmap.phases.PhaseLabeler

import io.github.vipemee.hopmap.util.LogFile
import org.json.JSONArray
import org.json.JSONObject

/**
 * PH-2 / PH-3: stamps the activity labels (docs/PHASES.md) into the features of a viewer-copy file just before it is sealed.
 * Labels are computed from the filtered trace only, on the phone, and never stored in the trace itself.
 * Switch: setting `phases_upload_enabled` (default on); when off nothing is stamped and no file field is written.
 */
object PhaseUpload {
    private const val TAG = "PhaseUpload"

    /** The file-level values to put in the envelope next to `filtered` (section 4); [apply] writes them. */
    class Meta(val completeUntilTs: Long, val tzOffsetMin: Int) {
        fun apply(env: JSONObject): JSONObject = LabelCodec.putFileFields(env, completeUntilTs, tzOffsetMin)
    }

    private fun tsOf(f: JSONObject): String = f.optJSONObject("properties")?.optString("timestamp", "") ?: ""

    private fun tzOffsetMin(): Int = java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000

    private class Parsed(val fixes: List<Fix>, val features: List<JSONObject>)

    private fun parse(context: Context, features: JSONArray): Parsed {
        val fixes = ArrayList<Fix>()
        val feats = ArrayList<JSONObject>()
        for (i in 0 until features.length()) {
            val f = features.optJSONObject(i) ?: continue
            val fix = FixParser.parse(f.toString()) ?: continue
            fixes += fix; feats += f
        }
        return Parsed(io.github.vipemee.hopmap.days.VehicleWalks.apply(fixes, SecureStore.loadVehicleWalks(context)), feats) // VE3: the same walk as the days
    }

    fun parkingTripStarts(context: Context): Set<Long> = try {
        SecureStore.parkingStore(context).loadParking().mapNotNull { ParkingRecord.fromJson(it) }.map { it.tripStart }.filter { it > 0L }.toSet()
    } catch (e: Exception) { emptySet() }

    /** The owner's trip corrections of the stored day summaries: trip start -> effective user mode. */
    private fun userModes(context: Context): Map<Long, String> = try {
        val m = HashMap<Long, String>()
        for (d in DaysRepository.loadSummaries(SecureStore.daysStore(context), DaysRepository.mergeTolMs(context))) for (t in d.trips) t.modeUser?.let { m[t.start] = it }
        m
    } catch (e: Exception) { emptyMap() }

    /** OF-C10: the places the owner removed in the day view, so the labels of the desktop copy say the same as the phone. */
    private fun removedStays(context: Context): List<LongRange> = try {
        SecureStore.daysStore(context).loadDays().mapNotNull { runCatching { io.github.vipemee.hopmap.days.DaySummary.fromJson(JSONObject(it.json)) }.getOrNull() }
            .flatMap { d -> d.stays.filter { it.removed }.map { it.start..it.end } }
    } catch (e: Exception) { emptyList() }

    private fun cursorOf(context: Context): PhaseLabeler.Cursor? {
        val s = SecureStore.loadPhaseCursor(context) ?: return null
        val p = s.split('|')
        return if (p.size == 3) PhaseLabeler.Cursor(p[0].toLongOrNull() ?: return null, p[1], p[2].toLongOrNull() ?: return null) else null
    }

    private fun saveCursor(context: Context, r: PhaseLabeler.Result) {
        val last = r.phases.lastOrNull() ?: return
        SecureStore.savePhaseCursor(context, "${last.phaseId}|${last.userActivity ?: last.activity}|${last.end}")
    }

    /** The whole trace of a BASE: stamps [filtered] in place; null when labelling is off or there is nothing to label. */
    fun stampBase(context: Context, filtered: JSONArray): Meta? {
        if (!SecureStore.loadPhasesUploadEnabled(context)) return null
        val parsed = parse(context, filtered)
        if (parsed.fixes.isEmpty()) return Meta(0L, tzOffsetMin())
        val fresh = PhaseLabeler.label(parsed.fixes, SecureStore.loadDayParams(context), parkingTripStarts(context), userModes(context), removedStays = removedStays(context))
        val relabel = SecureStore.loadPhasesRelabelRequested(context)
        val out = BaseLabels.compute(parsed.fixes, fresh, DayLabelStore.fromJson(SecureStore.loadPhaseLabelStore(context)), relabel)
        val byTs = HashMap<String, Label>()
        for (i in parsed.features.indices) byTs[tsOf(parsed.features[i])] = out.labels[i]
        LabelCodec.stamp(filtered) { f -> byTs[tsOf(f)] }
        SecureStore.savePhaseLabelStore(context, out.store.toJson())
        if (relabel) SecureStore.savePhasesRelabelRequested(context, false)
        saveCursor(context, fresh)
        LogFile.log(TAG, "base labelled: ${fresh.phases.size} phase(s), ${out.keptOldDays} day(s) kept with their uploaded labels" + if (relabel) " (re-analyse and share)" else "")
        return Meta(fresh.completeUntilTs, tzOffsetMin())
    }

    /**
     * A DELTA: [ctx] is the filtered trace of the window the delta was cut from (with context before the delta); only [delta]'s
     * features are stamped, with labels computed over [ctx] so a phase that goes on keeps its id (the cursor of the last upload).
     */
    fun stampDelta(context: Context, ctx: JSONArray, delta: JSONArray): Meta? {
        if (!SecureStore.loadPhasesUploadEnabled(context)) return null
        val parsed = parse(context, ctx)
        if (parsed.fixes.isEmpty()) return Meta(0L, tzOffsetMin())
        val r = PhaseLabeler.label(parsed.fixes, SecureStore.loadDayParams(context), parkingTripStarts(context), userModes(context), cursorOf(context), removedStays(context))
        val byTs = HashMap<String, Label>()
        for (i in parsed.features.indices) byTs[tsOf(parsed.features[i])] = r.labels[i]
        LabelCodec.stamp(delta) { f -> byTs[tsOf(f)] }
        saveCursor(context, r)
        return Meta(r.completeUntilTs, tzOffsetMin())
    }

    /** Days a "Re-analyse and share" tap would re-label (uploaded under a lower refine_version). */
    fun pendingDays(context: Context): Int = DayLabelStore.fromJson(SecureStore.loadPhaseLabelStore(context)).pendingDays()

    /** Number of UTC days the viewer copy holds labels for (for the tap screen). */
    fun labelledDays(context: Context): Int = DayLabelStore.fromJson(SecureStore.loadPhaseLabelStore(context)).days.size

}
