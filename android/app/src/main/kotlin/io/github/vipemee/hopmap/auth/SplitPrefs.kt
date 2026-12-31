package io.github.vipemee.hopmap.auth

import android.content.SharedPreferences

/**
 * CR-I1: the stored values of the app, in several files that look like one. Android writes a whole preference file again for every change, so
 * what changes at every check of the recording is kept apart from the account, the pairing and the settings ([main]).
 *
 * Moving a value of an existing install ([Part.adopt]) never loses it: everything is copied with a mark in ONE write, the new file is read back
 * from the disk, and only then the old values are removed. A part without the mark is not used at all: until the copy has landed, the old
 * place stays the only one.
 */
internal class SplitPrefs(private val main: SharedPreferences, private val parts: List<Part>) : SharedPreferences {

    /** [holds]: which keys live in this file. */
    class Part(val prefs: SharedPreferences, val holds: (String) -> Boolean) {
        /**
         * Takes over what [main] still holds. [onDisk]: the new file, read from the disk, has everything. [step] is called between the steps
         * (tests stop the app there). False: not possible now, the part is not used in this run of the app.
         */
        fun adopt(main: SharedPreferences, onDisk: () -> Boolean, step: (String) -> Unit = {}): Boolean {
            val mark = prefs.getString(MARK, null)
            if (mark == DONE) return true
            val old = main.all.filterKeys(holds)
            if (mark == null) {
                val e = prefs.edit()
                for ((k, v) in old) e.putAny(k, v)
                if (!e.putString(MARK, COPIED).commit() || !onDisk()) return false
                step("copied")
            }
            // From here the new file is the only truth, also when the app stops before the old values are gone.
            if (old.isNotEmpty()) {
                val e = main.edit()
                old.keys.forEach { e.remove(it) }
                if (!e.commit()) return true // tried again at the next start
                step("removed")
            }
            prefs.edit().putString(MARK, DONE).apply()
            return true
        }
    }

    private fun of(key: String): SharedPreferences = parts.firstOrNull { it.holds(key) }?.prefs ?: main

    override fun getString(key: String, def: String?): String? = of(key).getString(key, def)
    override fun getStringSet(key: String, def: Set<String>?): Set<String>? = of(key).getStringSet(key, def)
    override fun getInt(key: String, def: Int): Int = of(key).getInt(key, def)
    override fun getLong(key: String, def: Long): Long = of(key).getLong(key, def)
    override fun getFloat(key: String, def: Float): Float = of(key).getFloat(key, def)
    override fun getBoolean(key: String, def: Boolean): Boolean = of(key).getBoolean(key, def)
    override fun contains(key: String): Boolean = of(key).contains(key)

    override fun getAll(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        out.putAll(main.all.filterKeys { of(it) === main })
        for (p in parts) out.putAll(p.prefs.all.filterKeys { it != MARK && p.holds(it) })
        return out
    }

    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = throw UnsupportedOperationException()
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = throw UnsupportedOperationException()

    private inner class Editor : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, Any>()
        private var clear = false

        private fun set(key: String, v: Any?): Editor { synchronized(changes) { changes[key] = v ?: REMOVED }; return this }
        override fun putString(key: String, v: String?) = set(key, v)
        override fun putStringSet(key: String, v: Set<String>?) = set(key, v?.toSet())
        override fun putInt(key: String, v: Int) = set(key, v)
        override fun putLong(key: String, v: Long) = set(key, v)
        override fun putFloat(key: String, v: Float) = set(key, v)
        override fun putBoolean(key: String, v: Boolean) = set(key, v)
        override fun remove(key: String) = set(key, null)
        override fun clear(): Editor { clear = true; return this }

        /**
         * The change of each file it touches, [main] LAST: a flag kept there ("still to be done") goes only after the rest. [skipEqual]: a value
         * that is stored already costs no write (an encrypted file would get other bytes for it); never for a commit, whose caller needs to know
         * that it is on the disk.
         */
        private fun editors(skipEqual: Boolean): List<SharedPreferences.Editor> = synchronized(changes) {
            val byFile = changes.entries.groupBy { of(it.key) }
            (parts.map { it.prefs } + main).mapNotNull { file ->
                var mine = byFile[file].orEmpty().map { it.key to it.value }
                if (skipEqual && !clear) mine = mine.filter { (k, v) -> !same(file, k, v) }
                if (mine.isEmpty() && !clear) return@mapNotNull null
                file.edit().also { e ->
                    if (clear) { e.clear(); if (file !== main) e.putString(MARK, DONE) }
                    for ((k, v) in mine) if (v === REMOVED) e.remove(k) else e.putAny(k, v)
                }
            }
        }

        override fun commit(): Boolean = editors(false).all { it.commit() }
        override fun apply() = editors(true).forEach { it.apply() }
    }

    companion object {
        const val MARK = "moved_here"
        const val COPIED = "copied"
        const val DONE = "done"
        private val REMOVED = Any()

        private fun same(p: SharedPreferences, key: String, v: Any): Boolean = try {
            when {
                !p.contains(key) -> v === REMOVED
                v is String -> p.getString(key, null) == v
                v is Long -> p.getLong(key, 0L) == v
                v is Int -> p.getInt(key, 0) == v
                v is Boolean -> p.getBoolean(key, false) == v
                v is Float -> p.getFloat(key, 0f) == v
                v is Set<*> -> p.getStringSet(key, null) == v
                else -> false
            }
        } catch (e: ClassCastException) { false }

        @Suppress("UNCHECKED_CAST")
        private fun SharedPreferences.Editor.putAny(k: String, v: Any?): SharedPreferences.Editor = when (v) {
            is String -> putString(k, v)
            is Long -> putLong(k, v)
            is Int -> putInt(k, v)
            is Boolean -> putBoolean(k, v)
            is Float -> putFloat(k, v)
            is Set<*> -> putStringSet(k, v as Set<String>)
            else -> remove(k)
        }

        /** Every value of [raw] (the preferences as Android holds them) is in the [text] of its file. */
        fun written(raw: Map<String, Any?>, text: String): Boolean = raw.all { (k, v) ->
            "name=\"$k\"" in text && (v !is String || v.any { it in "<>&\"'" || it.code !in 32..126 } || ">$v<" in text)
        }
    }
}

/**
 * Which value lives in which file (CR-I1). A key that is not named here stays with the account and the settings, encrypted: a new value is
 * never in plain by accident.
 */
internal object StoreFiles {
    /** The state of the encryption of the private trace: written once per batch, before the batch leaves. Encrypted. */
    const val MLS = "hopmap_mls"
    val MLS_KEYS = setOf("solo_mls_state_b64")

    /** What changes with the positions and the uploads, and tells a place, a member or a pairing. Encrypted. */
    const val STATE = "hopmap_state"
    val STATE_KEYS = setOf(
        "own_last_position_json", "trace_thin_state", "acceptance_state", "good_fix_window", "last_status_json", "still_state", "still_since_ms",
        "vehicle_walks", "watch_state", "watch_group_tags", "last_published_ts", "days_upload_state", "phase_label_store", "phase_cursor",
        "viewer_base_id", "viewer_delta_seq", "viewer_covered_iso", "viewer_last_upload_at", "viewer_resealed_at",
    )
    /** Followed by the id of a group. */
    const val STATE_PREFIX = "last_published_ts_"

    /** Times, counters and the name of a state ("walking"): no position, place, member, id or key. NOT encrypted. */
    const val RUNTIME = "hopmap_runtime"
    val RUNTIME_KEYS = setOf(
        // when the next check is due, and when the last one was
        "next_fix_due_ts", "next_hb_due_ts", "next_upload_slot_ts", "alarm_scheduled_ts", "last_cycle_ts", "last_interval_ms", "last_check_ts",
        "last_check_src", "last_skip_ts", "last_skip_reason", "pending_gap_reason", "quiet_declared", "service_restart",
        // the movement state and what it counts
        "movement_class", "movement_candidate", "movement_candidate_since", "vehicle_hits", "vehicle_last_hit_at", "walk_evidence_since",
        "walk_evidence_at", "slow_hits", "slow_last_at", "fast_hits", "low_sat_since", "off_vehicle_since", "walk_since", "walk_last", "step_hits",
        "step_hit_steps", "step_hit_at", "step_partial", "step_partial_dt", "step_partial_at", "gps_hit_at", "last_vehicle_speed_at_ms",
        "last_step_count", "last_step_ms", "last_step_nonzero_ms", "sampled_still_since",
        // no fix, retries, after a trip, the detection of a parking (when, never where)
        "no_fix_streak", "no_fix_since", "coarse_retry", "displacement_seen", "after_trip_until_ts", "after_trip_coarse", "last_fix_sensor_ms",
        "parking_pending_since", "parking_pending_runs", "parking_pending_last",
        // uploads: when, how many failures
        "last_solo_upload_ts", "last_purge_ts", "net_failures", "net_last_failure_ts", "upload_failures", "upload_last_failure_ts",
        "upload_failing_since", "offline_since", "hist_name_minute", "hist_name_next", "watch_last_check_ts", "watch_just_granted",
        "watch_last_answer_fix_ts", "status_seq", "status_reason_since", "status_reason_code", "days_upload_dirty", "days_upload_refreshed_at",
    )
}
