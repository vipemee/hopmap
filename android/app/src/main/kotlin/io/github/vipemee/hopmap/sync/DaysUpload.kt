package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.days.DaySummary
import io.github.vipemee.hopmap.days.ParkingRecord
import io.github.vipemee.hopmap.util.Padding
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * FX-D (owner decision q7 = yes): the optional upload of the day summaries and of the parking record to the desktop
 * viewer copy, exactly as docs/DAYS.md section 9. Two independent switches, both OFF by default:
 *
 * - days: `days/<yyyy-mm>.sealed`, one small file per local month, a full snapshot of the month with an increasing `seq`,
 *   rewritten (plain PUT) only when a day of that month changed and at most once per `minIntervalMs` (60 min). NO
 *   coordinates in these files (the summaries hold none; a test asserts it).
 * - parking: `parking.sealed`, the parking record (a coordinate), overwritten when it changes, deleted with the record.
 *
 * Sealed like the viewer-delta files ([ViewerSeal], the viewer passphrase). Switching a switch off removes the remote
 * files (best effort: a failed delete is retried at the next slot). The pure parts are unit-tested with an in-memory
 * WebDAV; this object knows nothing about Android.
 */
object DaysUpload {
    const val DAYS_FOLDER = "days"
    const val PARKING_FILE = "parking.sealed"

    class Settings(val daysEnabled: Boolean, val parkingEnabled: Boolean, val minIntervalMs: Long, val padBucket: Int = 0)

    /** What the phone remembers about the remote files (persisted as JSON in the encrypted preferences). */
    class State(
        val lastWriteMs: Long = 0L,
        /** month -> (seq, signature) of the file believed to be on the server. */
        val months: Map<String, Pair<Long, String>> = emptyMap(),
        val parkingSeq: Long = 0L,
        /** Signature of the parking file believed to be on the server, null = none. */
        val parkingSig: String? = null,
    ) {
        /** True when a remote file is believed to exist. */
        val hasRemote: Boolean get() = months.isNotEmpty() || parkingSig != null

        fun toJson(): String = JSONObject().put("lastWriteMs", lastWriteMs)
            .put("months", JSONObject().also { o -> months.forEach { (m, v) -> o.put(m, JSONObject().put("seq", v.first).put("sig", v.second)) } })
            .put("parkingSeq", parkingSeq).put("parkingSig", parkingSig ?: JSONObject.NULL).toString()

        companion object {
            fun fromJson(s: String?): State = try {
                if (s.isNullOrEmpty()) State() else {
                    val o = JSONObject(s)
                    val mo = o.optJSONObject("months") ?: JSONObject()
                    State(
                        o.optLong("lastWriteMs"),
                        mo.keys().asSequence().associateWith { mo.getJSONObject(it).let { x -> x.optLong("seq") to x.optString("sig") } },
                        o.optLong("parkingSeq"), if (o.isNull("parkingSig")) null else o.optString("parkingSig"),
                    )
                }
            } catch (e: Exception) { State() }
        }
    }

    class Result(val state: State, val written: List<String>, val deleted: List<String>, val deferred: Boolean, val failures: Int)

    fun monthOf(date: String) = date.substring(0, 7)

    /**
     * One day as it leaves the phone: the summary of section 3 WITHOUT the per-trip `hist`, the phone-only `guess_fp`
     * and the phone-only `empty`. (The summary holds no coordinate to begin with.)
     */
    fun dayForUpload(d: DaySummary, parkingTripStarts: Set<Long> = emptySet()): JSONObject {
        val o = d.toJson()
        o.remove("empty")
        // PH-4: the phase records of the day (no coordinates), the same stays and trips the day view shows.
        io.github.vipemee.hopmap.phases.DayPhases.of(d, parkingTripStarts).takeIf { it.isNotEmpty() }?.let { ps -> o.put("phases", JSONArray().also { a -> ps.forEach { a.put(io.github.vipemee.hopmap.phases.LabelCodec.phaseJson(it)) } }) }
        o.optJSONArray("trips")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).also { t ->
            t.remove("hist"); t.remove("guess_fp")
            if (!t.isNull("mode_user")) t.put("mode_user", io.github.vipemee.hopmap.days.ActivityStyle.canonical(t.getString("mode_user"))) // FB6
        } }
        return o
    }

    /** What makes a month "changed": the content of its days, not the revision counter or the build time. */
    fun signature(days: List<DaySummary>, parkingTripStarts: Set<Long> = emptySet()): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (d in days.sortedBy { it.date }) {
            val o = dayForUpload(d, parkingTripStarts); o.remove("rev"); o.remove("builtAt")
            md.update(o.toString().toByteArray(Charsets.UTF_8))
        }
        return md.digest().joinToString("") { "%02x".format(it) }.take(24)
    }

    fun monthEnvelope(month: String, seq: Long, exportedAtIso: String, days: List<DaySummary>, parkingTripStarts: Set<Long> = emptySet()): JSONObject =
        JSONObject().put("v", 1).put("kind", "hopmap-days").put("month", month).put("seq", seq).put("exportedAt", exportedAtIso)
            .put("days", JSONArray().also { a -> days.sortedBy { it.date }.forEach { a.put(dayForUpload(it, parkingTripStarts)) } })
            .also { io.github.vipemee.hopmap.phases.LabelCodec.putFileFields(it, 0L, null) } // PH-2: phases_version, refine_version

    fun parkingEnvelope(rec: ParkingRecord, seq: Long, exportedAtIso: String): JSONObject =
        JSONObject(rec.toJson()).put("seq", seq).put("exportedAt", exportedAtIso)

    fun parkingSignature(rec: ParkingRecord) = "${rec.at}:${rec.manual}"

    private fun seal(env: JSONObject, seal: ViewerSeal, name: String, bucket: Int): ByteArray =
        seal.seal(name, Padding.padJson(env.toString(), bucket).toByteArray(Charsets.UTF_8))

    /** CR-X3: the seal version is part of what makes a file "changed": after the switch every file is written again. Version 1 keeps the signatures of before. */
    private fun sealMark(version: Int) = if (version >= ViewerSeal.V2) "|s$version" else ""

    private fun outdated(signature: String, version: Int) = signature.substringAfter("|s", "1") != version.toString()

    /** A file on the server still has another seal than the one the phone writes now. */
    fun sealOutdated(state: State, version: Int, daysEnabled: Boolean, parkingEnabled: Boolean): Boolean =
        (daysEnabled && state.months.values.any { outdated(it.second, version) }) || (parkingEnabled && state.parkingSig?.let { outdated(it, version) } == true)

    private fun iso(ms: Long): String = java.time.Instant.ofEpochMilli(ms).toString().let { if (it.length > 20) it.substring(0, 19) + "Z" else it }

    /**
     * One upload slot. [days] are the stored summaries still in the retention, [parking] the latest record or null.
     * [viewer] null (not paired): nothing is written, but remote files are still removed when due. Network errors
     * are counted in `failures` and never thrown: the state keeps what is still true on the server, so the next slot retries.
     */
    fun sync(
        dav: WebDavClient, creds: DavCredentials, root: String, viewer: ViewerSeal?, settings: Settings,
        days: List<DaySummary>, parking: ParkingRecord?, state: State, nowMs: Long, parkingTripStarts: Set<Long> = emptySet(),
    ): Result {
        val written = ArrayList<String>()
        val deleted = ArrayList<String>()
        var failures = 0
        val months = LinkedHashMap(state.months)
        var lastWrite = state.lastWriteMs
        var pSeq = state.parkingSeq
        var pSig = state.parkingSig
        var deferred = false
        val mark = sealMark(viewer?.version ?: 1)

        fun del(url: String, label: String): Boolean =
            try { dav.delete(url, creds); deleted += label; true } catch (e: Exception) { failures++; false }

        // ---- days
        if (!settings.daysEnabled) {
            for (m in months.keys.toList()) if (del("$root/$DAYS_FOLDER/$m.sealed", "days/$m.sealed")) months.remove(m)
            if (months.isEmpty() && state.months.isNotEmpty()) runCatching { dav.delete("$root/$DAYS_FOLDER", creds) }
        } else if (viewer != null) {
            val byMonth = days.filter { !it.empty }.groupBy { monthOf(it.date) }
            // A month whose days are all gone (purged): its file goes.
            for (m in months.keys.toList()) if (m !in byMonth) if (del("$root/$DAYS_FOLDER/$m.sealed", "days/$m.sealed")) months.remove(m)
            val changed = byMonth.filter { (m, ds) -> months[m]?.second != signature(ds, parkingTripStarts) + mark }.keys.sorted()
            if (changed.isNotEmpty()) {
                // At a change of seal the files do not wait for their interval (docs/SEAL-V2.md section 4).
                val sealChanged = changed.any { m -> months[m]?.let { outdated(it.second, viewer.version) } == true }
                if (nowMs - lastWrite < settings.minIntervalMs && !sealChanged) {
                    deferred = true
                } else {
                    for (m in changed) {
                        val seq = (months[m]?.first ?: 0L) + 1
                        val bytes = seal(monthEnvelope(m, seq, iso(nowMs), byMonth.getValue(m), parkingTripStarts), viewer, "$DAYS_FOLDER/$m.sealed", settings.padBucket)
                        val url = "$root/$DAYS_FOLDER/$m.sealed"
                        try {
                            try {
                                dav.put(url, bytes, creds)
                            } catch (e: java.io.IOException) {
                                if (e.message?.contains("409") != true) throw e
                                dav.mkcol("$root/$DAYS_FOLDER", creds)
                                dav.put(url, bytes, creds)
                            }
                            months[m] = seq to signature(byMonth.getValue(m), parkingTripStarts) + mark
                            written += "days/$m.sealed"
                        } catch (e: Exception) { failures++ }
                    }
                    if (written.isNotEmpty()) lastWrite = nowMs
                }
            }
        }

        // ---- parking (own switch, no rate limit: it changes a few times a day at most)
        if (!settings.parkingEnabled || parking == null) {
            if (pSig != null && del("$root/$PARKING_FILE", PARKING_FILE)) pSig = null
        } else if (viewer != null && pSig != parkingSignature(parking) + mark) {
            try {
                val seq = pSeq + 1
                dav.put("$root/$PARKING_FILE", seal(parkingEnvelope(parking, seq, iso(nowMs)), viewer, PARKING_FILE, settings.padBucket), creds)
                pSeq = seq; pSig = parkingSignature(parking) + mark; written += PARKING_FILE
            } catch (e: Exception) { failures++ }
        }
        return Result(State(lastWrite, months, pSeq, pSig), written, deleted, deferred, failures)
    }

    /** Unpair, "Delete all my trace": every remote file of this feature goes (best effort), the memory of them with it. */
    fun removeAll(dav: WebDavClient, creds: DavCredentials, root: String, state: State): State {
        val months = LinkedHashMap(state.months)
        for (m in months.keys.toList()) try { dav.delete("$root/$DAYS_FOLDER/$m.sealed", creds); months.remove(m) } catch (e: Exception) { }
        runCatching { dav.delete("$root/$DAYS_FOLDER", creds) }
        var sig = state.parkingSig
        try { dav.delete("$root/$PARKING_FILE", creds); sig = null } catch (e: Exception) { }
        return State(state.lastWriteMs, months, state.parkingSeq, sig)
    }
}
