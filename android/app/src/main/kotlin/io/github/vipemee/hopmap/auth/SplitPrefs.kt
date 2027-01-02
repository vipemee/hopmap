package io.github.vipemee.hopmap.auth

import android.content.SharedPreferences

/**
 * CR-I1: the stored values of the app, in several files that look like one. Android writes a whole preference file again for every change, so
 * what changes at every check of the recording is kept apart from the account, the pairing and the settings ([main]).
 *
 * Moving the values of an existing install ([Part.adopt]) never loses one and never goes back to an older one (an old MLS state would use
 * message keys twice): the old file is the truth until the new one was verified AND marked [USED]; from then on the new file is.
 */
internal class SplitPrefs(private val main: SharedPreferences, private val parts: List<Part>) : SharedPreferences {

    /** [holds]: which keys live in this file. [name]: for the note in the old file when something went wrong. */
    class Part(val prefs: SharedPreferences, name: String = "part", val holds: (String) -> Boolean) {
        private val doubt = DOUBT + name

        /**
         * Takes over what [main] still holds. [onDisk]: the new file, read from the disk, has everything. [step] is called between the steps
         * (tests stop the app there). False: not possible now, [main] stays the truth for this run of the app.
         *
         * [COPIED]: a copy that was not verified; a start that finds it copies again. [USED]: the new file is the truth, what [main] still has is
         * old. [DONE]: and nothing is left there. A write of [USED] that fails may still have reached the disk: then [main] gets a note that
         * takes the mark's word away. The note is in the same file as the newer values of this run, so they cannot be stored without it.
         */
        fun adopt(main: SharedPreferences, onDisk: () -> Boolean, step: (String) -> Unit = {}): Boolean {
            val doubted = main.contains(doubt)
            val mark = mark(main)
            if (!doubted && mark == DONE) return true
            if (doubted || mark != USED) {
                val e = prefs.edit().clear() // also what an earlier copy has and [main] no longer
                for ((k, v) in main.all.filterKeys(holds)) e.putAny(k, v)
                if (!e.putString(MARK, COPIED).commit() || !onDisk()) return false
                step("copied")
                // The note goes BEFORE the mark: once the new file is used, nothing may speak against it.
                if (doubted && !main.edit().remove(doubt).commit()) return false
                val used = try { prefs.edit().putString(MARK, USED).commit() } catch (e: RuntimeException) { false }
                if (!used) { main.edit().putBoolean(doubt, true).commit(); return false }
                step("used")
            }
            // What fails from here on changes nothing: tried again at the next start.
            try {
                val old = main.all.keys.filter(holds)
                if (old.isNotEmpty()) {
                    val e = main.edit()
                    old.forEach { e.remove(it) }
                    if (!e.commit()) return true
                    step("removed")
                }
                prefs.edit().putString(MARK, DONE).apply()
            } catch (e: RuntimeException) { /* an old value that cannot be read: it is not needed any more */ }
            return true
        }

        /** A mark that is there but cannot be read: the file is in use when [main] has none of its values; else nobody can tell, and nothing is guessed. */
        private fun mark(main: SharedPreferences): String? = try { prefs.getString(MARK, null) } catch (e: SecurityException) {
            if (main.all.keys.none(holds)) USED else throw IllegalStateException("two copies of a stored value, and no readable mark", e)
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
        out.putAll(main.all.filterKeys { of(it) === main && !it.startsWith(DOUBT) })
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
                    if (clear) {
                        e.clear()
                        // The marks outlive the values: USED, so that the next start also looks for old values left in [main].
                        if (file !== main) e.putString(MARK, USED) else main.all.keys.filter { it.startsWith(DOUBT) }.forEach { e.putBoolean(it, true) }
                    }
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
        const val USED = "used"
        const val DONE = "done"
        /** In the old file, followed by the name of a part: do not believe its mark. */
        const val DOUBT = "not_moved_"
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
        "nongps_ride", "vehicle_walks", "watch_state", "watch_group_tags", "last_published_ts", "days_upload_state", "phase_label_store", "phase_cursor",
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
