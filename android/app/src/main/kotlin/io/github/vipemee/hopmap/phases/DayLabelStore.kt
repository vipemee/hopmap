package io.github.vipemee.hopmap.phases

import io.github.vipemee.hopmap.days.Fix
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset

/**
 * PH-3 (owner decision 3B): the labels each UTC day was last uploaded with, and the [Phases.REFINE_VERSION] they came from.
 * A base never changes the labels of a day uploaded under a LOWER version until the owner taps "Re-analyse and share":
 * the stored runs of that day are written instead of fresh ones. Runs are label CHANGES (a few per day), so the store
 * stays small. Phone only, never uploaded. Pure; persistence is [io.github.vipemee.hopmap.auth.SecureStore.loadPhaseLabelStore].
 */
class DayLabelStore(val days: Map<String, Entry> = emptyMap()) {

    class Run(val ts: Long, val label: Label)
    class Entry(val version: Int, val runs: List<Run>) {
        /** The label in force at [ts]: the last run at or before it. */
        fun labelAt(ts: Long): Label? = runs.lastOrNull { it.ts <= ts }?.label
    }

    /** Days uploaded under a version below [current]: what "Re-analyse and share" would change. */
    fun pendingDays(current: Int = Phases.REFINE_VERSION): Int = days.values.count { it.version < current }

    fun toJson(): String {
        val o = JSONObject()
        for ((d, e) in days) {
            val runs = JSONArray()
            for (r in e.runs) runs.put(JSONArray().put(r.ts).put(r.label.activity).put(r.label.phaseId).put(r.label.conf ?: -1).put(if (r.label.refined) 1 else 0))
            o.put(d, JSONObject().put("v", e.version).put("r", runs))
        }
        return o.toString()
    }

    companion object {
        fun dayOf(ts: Long): String = Instant.ofEpochMilli(ts).atZone(ZoneOffset.UTC).toLocalDate().toString()

        fun fromJson(s: String?): DayLabelStore = try {
            if (s.isNullOrEmpty()) DayLabelStore() else {
                val o = JSONObject(s)
                val m = LinkedHashMap<String, Entry>()
                for (d in o.keys()) {
                    val e = o.getJSONObject(d)
                    val a = e.getJSONArray("r")
                    val runs = (0 until a.length()).map { i ->
                        val r = a.getJSONArray(i)
                        Run(r.getLong(0), Label(Phases.clean(r.getString(1)), r.getLong(2), r.getInt(3).takeIf { it >= 0 }, r.getInt(4) == 1))
                    }
                    m[d] = Entry(e.getInt("v"), runs)
                }
                DayLabelStore(m)
            }
        } catch (e: Exception) { DayLabelStore() }
    }
}

/** What a base writes: fresh labels, except for days uploaded under a lower version (unless [relabelAll]). */
object BaseLabels {
    class Out(val labels: List<Label>, val store: DayLabelStore, val keptOldDays: Int)

    fun compute(fixes: List<Fix>, fresh: PhaseLabeler.Result, store: DayLabelStore, relabelAll: Boolean, current: Int = Phases.REFINE_VERSION): Out {
        val labels = ArrayList<Label>(fixes.size)
        val newDays = LinkedHashMap<String, DayLabelStore.Entry>()
        val freshRuns = LinkedHashMap<String, ArrayList<DayLabelStore.Run>>()
        val kept = LinkedHashSet<String>()
        var prevFresh: Label? = null
        var prevDay = ""
        for (i in fixes.indices) {
            val t = fixes[i].t
            val day = DayLabelStore.dayOf(t)
            val entry = store.days[day]
            val useOld = !relabelAll && entry != null && entry.version < current
            if (useOld) {
                kept += day
                labels += entry!!.labelAt(t) ?: Label.NONE
                continue
            }
            val l = fresh.labels[i]
            labels += l
            val runs = freshRuns.getOrPut(day) { ArrayList() }
            // The first point of a day is always a run (so a day's runs never depend on the day before); then label changes only.
            if (day != prevDay || l != prevFresh) runs += DayLabelStore.Run(t, l)
            prevFresh = l; prevDay = day
        }
        for (d in fixes.map { DayLabelStore.dayOf(it.t) }.distinct()) {
            newDays[d] = if (d in kept) store.days.getValue(d) else DayLabelStore.Entry(current, freshRuns[d].orEmpty())
        }
        return Out(labels, DayLabelStore(newDays), kept.size)
    }
}
