package io.github.vipemee.hopmap.auth

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import io.github.vipemee.pond.LoginFlow
import java.security.SecureRandom

/**
 * At-rest storage of HopMap secrets: Murena app password, MLS state of the private trace,
 * and what the user chose for each group (the groups themselves are kept by pond-kit).
 *
 * EncryptedSharedPreferences: the AES-256-GCM master key is stored in the Android Keystore
 * (hardware-backed when the device allows it), and the preferences are encrypted
 * (AES256-SIV for keys, AES256-GCM for values). No secret is therefore ever
 * written in cleartext to /data/data: the only file in clear ([StoreFiles.RUNTIME]) has times, counters and the name of the movement state. Adapted from ShareMyLoc (SecureStore).
 */
object SecureStore {

    private const val TAG = "SecureStore"
    private const val PREFS_FILE = "hopmap_secure_prefs"

    // Murena account (Login Flow v2)
    private const val KEY_SERVER = "server"
    private const val KEY_LOGIN = "login_name"
    private const val KEY_APP_PASSWORD = "app_password"

    private const val KEY_DEVICE_ID = "device_id"
    /** Before device_id: the id of this phone, shared with its group. */
    private const val KEY_MEMBER_ID = "member_id"

    // Solo-mode MLS state (single-member MLS group, HopMap/solo/ folder of the account):
    // stored separately from the shared groups.
    private const val KEY_SOLO_MLS_STATE = "solo_mls_state_b64"

    // Was live sharing active when the app closed (restart on reopen)
    private const val KEY_SHARING_ACTIVE = "sharing_active"

    // Last published position (plaintext GeoJSON): mls-kmp cannot decrypt its own
    // messages after a state restore (transient sentKeys) -> local cache.
    private const val KEY_OWN_LAST_POSITION = "own_last_position_json"

    // Local plaintext trace (GeoJSON array of our own points): same MLS limitation
    // (our own hist/ blobs become unreadable after a state restore), so the solo trace
    // is also kept locally, purged according to the chosen retention (ADR 9/15).
    private const val KEY_OWN_TRACE = "own_trace_json"
    private const val KEY_OWN_TRACE_RAW = "own_trace_raw_json"

    // Offline queue of published positions (plaintext GeoJSON): if the WebDAV server
    // is unavailable (network down…), positions are stored locally and
    // re-sent in order as soon as the network is back (ADR 15).
    private const val KEY_PENDING_POSITIONS = "pending_positions_json" // legacy, migrated to TraceStore
    private const val KEY_EVENT_LOG_MAX = "event_log_max"

    // User's preferred history depth (days, 0 = unlimited): user setting in the settings
    // applied to the private history (hist/ purge).
    private const val KEY_USER_RETENTION_DAYS = "user_retention_days"

    // Cached: MasterKey.Builder.build() + EncryptedSharedPreferences.create() do Android
    // Keystore DISK I/O on every call (keyExists/getKey/cipher init) — recreating the
    // prefs object per access caused main-thread StrictMode violations and ANRs.
    // The instance is created once (warmed off the main thread by HopMapApp) and reused;
    // EncryptedSharedPreferences is thread-safe and caches its content in memory.
    @Volatile
    private var prefsInstance: SharedPreferences? = null

    @Throws(Exception::class)
    private fun prefs(context: Context): SharedPreferences {
        prefsInstance?.let { return it }
        synchronized(this) {
            prefsInstance?.let { return it }
            return open(context.applicationContext).also { prefsInstance = it }
        }
    }

    /**
     * CR-I1: the account, the pairing and the settings in [PREFS_FILE]; what changes at every check in files of its own (see [StoreFiles]),
     * all encrypted but the one with times and counters. [step]: for the tests, which stop the app between the steps of the move.
     */
    private fun open(app: Context, step: (String) -> Unit = {}): SharedPreferences {
        val masterKey = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        fun sealed(file: String) = EncryptedSharedPreferences.create(
            app, file, masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        fun plain(file: String) = app.getSharedPreferences(file, Context.MODE_PRIVATE)
        fun onDisk(file: String) = try {
            SplitPrefs.written(plain(file).all, java.io.File(app.dataDir, "shared_prefs/$file.xml").readText())
        } catch (e: java.io.IOException) { false }

        val main = sealed(PREFS_FILE)
        val parts = listOf(
            StoreFiles.MLS to SplitPrefs.Part(sealed(StoreFiles.MLS), StoreFiles.MLS) { it in StoreFiles.MLS_KEYS },
            StoreFiles.STATE to SplitPrefs.Part(sealed(StoreFiles.STATE), StoreFiles.STATE) { it in StoreFiles.STATE_KEYS || it.startsWith(StoreFiles.STATE_PREFIX) },
            StoreFiles.RUNTIME to SplitPrefs.Part(plain(StoreFiles.RUNTIME), StoreFiles.RUNTIME) { it in StoreFiles.RUNTIME_KEYS },
        ).filter { (file, part) ->
            try {
                part.adopt(main, { onDisk(file) }, step).also { if (!it) io.github.vipemee.hopmap.util.LogFile.log(TAG, "$file not in use yet: the values stay where they were") }
            } catch (e: SecurityException) { // a value of the old file cannot be read: it stays there, with the others
                io.github.vipemee.hopmap.util.LogFile.log(TAG, "$file not in use: ${io.github.vipemee.hopmap.util.LogFile.brief(e)}")
                false
            }
        }
        return SplitPrefs(main, parts.map { it.second })
    }

    /** For pond-kit: throws when it cannot be read, so that a failure never looks like a sign-out. */
    fun readAccount(context: Context): LoginFlow.Account? {
        val p = prefs(context)
        return LoginFlow.Account(
            p.getString(KEY_SERVER, null) ?: return null,
            p.getString(KEY_LOGIN, null) ?: return null,
            p.getString(KEY_APP_PASSWORD, null) ?: return null,
        )
    }

    fun loadAccount(context: Context): LoginFlow.Account? = try {
        readAccount(context)
    } catch (e: Exception) {
        Log.e(TAG, "Failed to read credentials encrypted", e)
        null
    }

    private const val KEY_SIGN_OUT_PENDING = "sign_out_pending"

    /** Null: signed out. Nothing uses the account any more; [clearAccountData] is still to be done, whatever happens. */
    fun saveAccount(context: Context, account: LoginFlow.Account?) {
        val e = prefs(context).edit()
        if (account != null) {
            e.putString(KEY_SERVER, account.server).putString(KEY_LOGIN, account.login).putString(KEY_APP_PASSWORD, account.appPassword)
        } else {
            e.remove(KEY_SERVER).remove(KEY_LOGIN).remove(KEY_APP_PASSWORD)
                .putBoolean(KEY_SHARING_ACTIVE, false).putBoolean(KEY_SIGN_OUT_PENDING, true)
        }
        check(e.commit()) { "account not stored" }
    }

    /** The app was stopped during a sign-out. */
    fun isSignOutPending(context: Context): Boolean = getBoolPref(context, KEY_SIGN_OUT_PENDING, false)

    /** Solo-mode MLS state (single-member group), base64-encoded. CR-B5: throws when it is not on disk (the result must not be used). */
    fun saveSoloMlsState(context: Context, state: ByteArray) {
        val ok = try {
            prefs(context).edit()
                .putString(KEY_SOLO_MLS_STATE, Base64.encodeToString(state, Base64.NO_WRAP))
                .commit() // synchronous: the epoch secrets must be on disk before we act on them
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store the solo MLS state encrypted", e)
            throw IllegalStateException("solo MLS state not stored", e)
        }
        check(ok) { "solo MLS state not stored (commit failed)" }
    }

    fun loadSoloMlsState(context: Context): ByteArray? {
        try {
            val b64 = prefs(context).getString(KEY_SOLO_MLS_STATE, null) ?: return null
            return Base64.decode(b64, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read the solo MLS state encrypted", e)
            return null
        }
    }

    /** Random identifier of this phone (128-bit hex): names HopMap/solo/<id>, reveals nothing about its owner. */
    @Synchronized
    fun getOrCreateMemberId(context: Context): String {
        try {
            val p = prefs(context)
            // Its own key, so that leaving a group does not change it, which would orphan the
            // solo history (A0-6). Migration: adopt the legacy shared value.
            p.getString(KEY_DEVICE_ID, null)?.let { return it }
            val hex = p.getString(KEY_MEMBER_ID, null) ?: run {
                val id = ByteArray(16)
                SecureRandom().nextBytes(id)
                id.joinToString("") { "%02x".format(it) }
            }
            p.edit().putString(KEY_DEVICE_ID, hex).commit()
            return hex
        } catch (e: Exception) {
            Log.e(TAG, "Failed to generate memberId", e)
            throw IllegalStateException("Secure storage unavailable", e)
        }
    }

    fun saveSharingActive(context: Context, active: Boolean) {
        try {
            prefs(context).edit().putBoolean(KEY_SHARING_ACTIVE, active).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store the sharing flag", e)
        }
    }

    /** BF1: epoch ms when recording was switched off (0 = recording is on or was never switched off). */
    fun loadRecordingOffSince(context: Context): Long = getLongPref(context, "recording_off_since", 0L)
    fun saveRecordingOffSince(context: Context, ms: Long) = putLongPref(context, "recording_off_since", ms)

    /** BF1-4 (setting): hours of "recording off" before a reminder notification; 0 = no reminder (default 2, owner answer bf-q2 = B). */
    fun loadRecordingReminderHours(context: Context): Int = getLongPref(context, "recording_reminder_hours", 2L).toInt()

    fun loadSharingActive(context: Context): Boolean {
        return try {
            prefs(context).getBoolean(KEY_SHARING_ACTIVE, false)
        } catch (e: Exception) {
            false
        }
    }

    fun saveOwnLastPosition(context: Context, geojson: String) {
        try {
            prefs(context).edit().putString(KEY_OWN_LAST_POSITION, geojson).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cache local position", e)
        }
    }

    /**
     * Animal look (index in AnimalStyles) of each device shown on a group's map, keyed by
     * "own:self" / "own:<memberId>" for my own phones and by the account for other people.
     * Stored so a phone keeps its animal for good (the viewer lists this as open).
     */
    fun loadMemberStyles(context: Context, groupId: String): Map<String, Int> = try {
        val o = org.json.JSONObject(prefs(context).getString("member_styles_" + groupId.lowercase(), null) ?: "{}")
        o.keys().asSequence().associateWith { o.getInt(it) }
    } catch (e: Exception) {
        emptyMap()
    }

    /** U7-2: the look (index in AnimalStyles, 0..7) the owner chose for this phone; 0 (the frog) until chosen. Stored on the phone only. */
    fun loadOwnStyle(context: Context): Int = try { prefs(context).getInt("own_style", 0).takeIf { it in 0..7 } ?: 0 } catch (e: Exception) { 0 }

    fun saveOwnStyle(context: Context, index: Int) { prefs(context).edit().putInt("own_style", index.coerceIn(0, 7)).apply() }

    /**
     * U7-3: when this phone joined [groupId] (epoch ms), sent as `hopmap_joined`: the time of the first call.
     */
    fun loadGroupJoinedAt(context: Context, groupId: String): Long {
        val key = "group_joined_at_" + groupId.lowercase()
        val p = prefs(context)
        val v = p.getLong(key, 0L)
        if (v > 0L) return v
        val now = System.currentTimeMillis()
        p.edit().putLong(key, now).apply()
        return now
    }

    /** Devices hidden from a group's map through the "Phones and people" panel. */
    fun loadHiddenDevices(context: Context, groupId: String): Set<String> =
        prefs(context).getStringSet("hidden_devices_" + groupId.lowercase(), emptySet())?.toSet() ?: emptySet()

    fun saveHiddenDevices(context: Context, groupId: String, hidden: Set<String>) {
        prefs(context).edit().putStringSet("hidden_devices_" + groupId.lowercase(), hidden).apply()
    }

    fun saveMemberStyles(context: Context, groupId: String, styles: Map<String, Int>) {
        try {
            val o = org.json.JSONObject()
            styles.forEach { (k, v) -> o.put(k, v) }
            prefs(context).edit().putString("member_styles_" + groupId.lowercase(), o.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store the member styles", e)
        }
    }

    fun loadOwnLastPosition(context: Context): String? {
        return try {
            prefs(context).getString(KEY_OWN_LAST_POSITION, null)
        } catch (e: Exception) {
            null
        }
    }

    // --- Trace, event log and offline queue: encrypted SQLite store (A0-2, store/TraceStore.kt) ---

    @Volatile private var legacyMigrated = false

    /**
     * The store, after a one-time import of the legacy JSON blobs that used to live in these
     * encrypted prefs. The legacy keys are deleted only once the import has committed.
     */
    private fun store(context: Context): io.github.vipemee.hopmap.store.TraceStore {
        val store = io.github.vipemee.hopmap.store.TraceStore.get(context)
        if (!legacyMigrated) synchronized(this) {
            if (!legacyMigrated) {
                val p = prefs(context)
                val keys = listOf(KEY_OWN_TRACE, KEY_OWN_TRACE_RAW, KEY_EVENT_LOG, KEY_PENDING_POSITIONS)
                if (keys.any { p.contains(it) }) {
                    fun arr(k: String) = p.getString(k, null)?.let { runCatching { JSONArray(it) }.getOrNull() }
                    val ok = store.importLegacy(arr(KEY_OWN_TRACE), arr(KEY_OWN_TRACE_RAW), arr(KEY_EVENT_LOG), arr(KEY_PENDING_POSITIONS))
                    if (ok) {
                        val e = p.edit()
                        keys.forEach { e.remove(it) }
                        e.commit()
                        clearPhaseLabels(context) // PH-3: the label memory goes with the trace
                        // Counts only, never content.
                        io.github.vipemee.hopmap.util.LogFile.log(
                            TAG,
                            "legacy data moved to the encrypted store: filtered=${store.loadTrace(0).length()} " +
                                "raw=${store.loadTrace(1).length()} events=${store.loadEvents().length()} pending=${store.pendingCount()}",
                        )
                    }
                }
                legacyMigrated = true
            }
        }
        return store
    }

    /**
     * FILTERED trace (displayed on the map): a point is added only when it becomes the displayed
     * "current position" (PositionPolicy) — not when discarded in favor of a previous,
     * more accurate one. Same timestamp = replaced; retention purge in the same transaction.
     */
    fun saveOwnTracePoint(context: Context, geojson: String, retentionDays: Int = 0) {
        try { store(context).appendTrace(io.github.vipemee.hopmap.store.TraceStore.KIND_FILTERED, geojson, retentionDays) }
        catch (e: Exception) { Log.e(TAG, "Failed to cache local trace", e) }
    }

    /**
     * RAW trace (unfiltered): EVERY measured point is recorded here, including the inaccurate
     * ones discarded by the display policy — for investigation/debugging.
     */
    fun saveOwnTracePointRaw(context: Context, geojson: String, retentionDays: Int = 0) {
        try {
            // F4-4: coarse measurements are counted, not stored; the raw trace is kept for a few days only.
            val maxAcc = loadRawMaxAccuracyM(context)
            if (maxAcc > 0f && io.github.vipemee.hopmap.trace.RawPolicy.isCoarse(geojson, maxAcc)) {
                io.github.vipemee.hopmap.util.UsageStats.global.rawCoarseNotStored()
                return
            }
            store(context).appendTrace(
                io.github.vipemee.hopmap.store.TraceStore.KIND_RAW, geojson,
                io.github.vipemee.hopmap.trace.RawPolicy.retentionDays(retentionDays, loadRawRetentionDays(context)),
            )
        }
        catch (e: Exception) { Log.e(TAG, "Failed to cache raw trace", e) }
    }

    private fun isoNowUtc(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date())

    /**
     * Appends a non-position EVENT to the RAW trace (wake-ups, movement-state changes, manual
     * refreshes…): a GeoJSON Feature with null geometry and an "event" property, so the trace
     * keeps a timeline of what triggered the different sampling rates.
     */
    fun saveOwnTraceEvent(context: Context, event: String, detail: String = "", retentionDays: Int = 0) {
        try {
            val f = JSONObject()
                .put("type", "Feature")
                .put("geometry", JSONObject.NULL)
                .put("properties", JSONObject()
                    .put("timestamp", isoNowUtc())
                    .put("event", event)
                    .put("detail", detail))
            store(context).appendTrace(io.github.vipemee.hopmap.store.TraceStore.KIND_RAW, f.toString(), retentionDays)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to cache trace event", e)
        }
    }

    /**
     * CR-B1: false while the trace database cannot be opened (its data key cannot be unwrapped now). Then [loadOwnTrace]
     * returns an empty trace that is NOT the real one: nothing built from it may be uploaded (it would replace the copies).
     */
    fun traceStoreAvailable(context: Context): Boolean =
        try { store(context).writableDatabase; true } catch (e: Exception) { false }

    /** Local FILTERED trace (GeoJSON JSONArray) — the one displayed on the map. */
    fun loadOwnTrace(context: Context): JSONArray =
        try { store(context).loadTrace(io.github.vipemee.hopmap.store.TraceStore.KIND_FILTERED) } catch (e: Exception) { JSONArray() }

    /**
     * CR-I3: the filtered points whose UTC day lies in [fromMs]..[toMs] (window = [TraceWindow]); only those rows are
     * decrypted and parsed. [window] null = the whole trace (unparseable bound).
     */
    fun loadOwnTraceWindow(context: Context, window: LongArray?): JSONArray {
        if (window == null) return loadOwnTrace(context)
        return try {
            val arr = JSONArray()
            for (row in store(context).loadTraceRowsBetween(io.github.vipemee.hopmap.store.TraceStore.KIND_FILTERED, window[0], window[1])) {
                try { arr.put(JSONObject(row)) } catch (_: Exception) { }
            }
            arr
        } catch (e: Exception) { JSONArray() }
    }

    /** F4-1: the filtered trace as stored JSON text per feature, in time order (no parse). */
    fun loadOwnTraceRows(context: Context): List<String> =
        try { store(context).loadTraceRows(io.github.vipemee.hopmap.store.TraceStore.KIND_FILTERED) } catch (e: Exception) { emptyList() }

    /** F4-5: row count and a small sample of the newest rows of a trace kind (size estimate of the export). */
    fun traceCountAndSample(context: Context, raw: Boolean, sampleSize: Int): Pair<Int, List<JSONObject>> =
        try {
            val kind = if (raw) io.github.vipemee.hopmap.store.TraceStore.KIND_RAW else io.github.vipemee.hopmap.store.TraceStore.KIND_FILTERED
            val s = store(context)
            Pair(s.countTrace(kind), s.sampleTrace(kind, sampleSize))
        } catch (e: Exception) {
            Pair(0, emptyList())
        }

    /** Local RAW trace (GeoJSON JSONArray) — every measured point, unfiltered. */
    fun loadOwnTraceRaw(context: Context): JSONArray =
        try { store(context).loadTrace(io.github.vipemee.hopmap.store.TraceStore.KIND_RAW) } catch (e: Exception) { JSONArray() }

    /** Overwrites the FILTERED trace (used once to rebuild it from the raw history). */
    fun saveOwnTrace(context: Context, points: JSONArray) {
        try { store(context).replaceTrace(io.github.vipemee.hopmap.store.TraceStore.KIND_FILTERED, points) }
        catch (e: Exception) { Log.e(TAG, "Failed to overwrite local trace", e) }
    }

    private const val KEY_FILTERED_TRACE_REBUILT = "filtered_trace_rebuilt"

    fun loadFilteredTraceRebuilt(context: Context): Boolean =
        try { prefs(context).getBoolean(KEY_FILTERED_TRACE_REBUILT, false) } catch (e: Exception) { false }

    fun saveFilteredTraceRebuilt(context: Context, v: Boolean) {
        try { prefs(context).edit().putBoolean(KEY_FILTERED_TRACE_REBUILT, v).apply() } catch (e: Exception) {}
    }

    // Legacy prefs key of the event log (only read once, by the migration).
    private const val KEY_EVENT_LOG = "event_log_json"

    /** Max number of entries kept in the diagnostic event log (setting, default 500). */
    fun loadEventLogMax(context: Context): Int = getLongPref(context, KEY_EVENT_LOG_MAX, 500L).toInt()

    /** Appends a timestamped event to the diagnostic event log (capped). */
    fun logEvent(context: Context, type: String, detail: String = "") {
        try {
            val now = isoNowUtc()
            val routine = io.github.vipemee.hopmap.store.RoutineEvents
            val windowMs = (MvSettings.get(context, MvSettings.EVENT_GROUP_MIN) * 60_000f).toLong()
            if (type in routine.TYPES && windowMs > 0L && store(context).mergeEvent(routine.LOOK_BACK) { routine.merged(it, type, now, detail, windowMs) }) return
            val e = JSONObject().put("ts", now).put("type", type).put("detail", detail)
            store(context).appendEvent(e.toString(), loadEventLogMax(context))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to log event", e)
        }
    }

    /** The diagnostic event log (oldest first). */
    fun loadEvents(context: Context): JSONArray =
        try { store(context).loadEvents() } catch (e: Exception) { JSONArray() }

    /** Deletes both local traces (and the cached last position) — user-initiated. */
    fun clearOwnTrace(context: Context) {
        try {
            putBoolPref(context, "days_upload_dirty", true) // FX-D: the remote days and parking files go at the next slot
            io.github.vipemee.hopmap.location.FreeGps.forget(context) // M2: what waits for the next check is of the deleted trace
            store(context).clearTraces() // also the day summaries, the daily steps, the places and the upload queue (D1-3, CR-B2)
            // CR-B2: every stored value that holds an own position: the held-back thinning point, the
            // acceptance gate and implied-speed windows (last accepted coordinates), the last status.
            val e = prefs(context).edit()
            io.github.vipemee.hopmap.store.OwnTraceWipe.PREF_KEYS.forEach { e.remove(it) }
            e.commit()
            clearPhaseLabels(context) // PH-3: the label memory goes with the trace
            // D4 GPX and CR-S1 backup files hold coordinates: they go with the trace.
            io.github.vipemee.hopmap.util.ExportFiles.deleteAll(java.io.File(context.cacheDir, "exports"))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear local trace", e)
        }
    }

    /** Adds a position to the offline queue (most recent last). */
    fun enqueuePendingPosition(context: Context, geojson: String) {
        try { store(context).enqueuePending(geojson) }
        catch (e: Exception) { Log.e(TAG, "Failed to enqueue positions", e) }
    }

    /**
     * B1-4: keeps the upload queue within [loadUploadQueueMax]: above it the oldest points are thinned (the local trace
     * still has them). Returns "before->after" counts when something was dropped, else null; the caller logs it.
     */
    fun capPendingQueue(context: Context): Pair<Int, Int>? = try {
        val st = store(context)
        val cap = loadUploadQueueMax(context)
        if (st.pendingCount() <= cap) null
        else {
            val ids = st.pendingIds()
            val drop = io.github.vipemee.hopmap.sync.QueueCap.dropPlan(ids, cap)
            val gone = st.removePendingMany(drop)
            if (gone > 0) ids.size to (ids.size - gone) else null
        }
    } catch (e: Exception) { null }

    /** Oldest queued position (row id, GeoJSON) or null. Remove it with [removePendingPosition] once sent. */
    fun oldestPendingPosition(context: Context): Pair<Long, String>? =
        try { store(context).oldestPending() } catch (e: Exception) { null }

    fun pendingPositionBatch(context: Context, limit: Int): List<Pair<Long, String>> =
        try { store(context).pendingBatch(limit) } catch (e: Exception) { emptyList() }

    /**
     * A1-12 + F9-1: upload on a fixed, movement-independent schedule. ON by default since F9:
     * recording and uploading are separate, the network is used once per slot (default 5 min),
     * never once per recording cycle. Turning it off restores the old per-cycle upload (legacy).
     */
    fun loadFixedUploadEnabled(context: Context): Boolean = getBoolPref(context, "fixed_upload_enabled", true)

    fun saveFixedUploadEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("fixed_upload_enabled", on).commit()
    }

    /** A1-12 + F9-1: the upload slot length (ms), between 1 and 30 minutes, default 5. */
    /** OF-B3: the ONE sharing delay, for every movement state. With batched uploads off, a choice made for the old "stopped" refresh is kept. */
    fun loadFixedUploadIntervalMs(context: Context): Long {
        val oldIdx = if (loadFixedUploadEnabled(context)) -1L else getLongPref(context, KEY_STOPPED_HB_IDX, -1L)
        val def = if (oldIdx >= 0L) io.github.vipemee.hopmap.location.AdaptiveInterval.middleOf(oldIdx.toInt()) else 300_000L
        return io.github.vipemee.hopmap.sync.UploadSchedule.clampInterval(getLongPref(context, "fixed_upload_interval_ms", def))
    }

    /** F9-1: slot length while a group is active and the state is "vehicle" (live sharing), 0 = same as the base. */
    fun loadGroupVehicleUploadIntervalMs(context: Context): Long = getLongPref(context, "group_vehicle_upload_interval_ms", 0L) // OF-B3: was 60 s; the owner asked for one delay for every state

    /** F9-6 night mode. PENDING the owner's decision (q1): default OFF. */
    fun loadNightModeEnabled(context: Context): Boolean = getBoolPref(context, "night_mode_enabled", false)
    fun saveNightModeEnabled(context: Context, on: Boolean) { try { prefs(context).edit().putBoolean("night_mode_enabled", on).apply() } catch (e: Exception) { Log.e(TAG, "night mode", e) } }
    fun loadNightAfterMs(context: Context): Long = getLongPref(context, "night_after_ms", 3_600_000L)
    fun saveNightAfterMs(context: Context, ms: Long) = putLongPref(context, "night_after_ms", ms)
    fun saveNightIntervalMs(context: Context, ms: Long) = putLongPref(context, "night_interval_ms", ms)
    fun saveGroupVehicleUploadIntervalMs(context: Context, ms: Long) = putLongPref(context, "group_vehicle_upload_interval_ms", ms)
    fun loadNightIntervalMs(context: Context): Long = getLongPref(context, "night_interval_ms", 900_000L)

    /** When the movement state last became "stopped" (0 = not stopped); written by [saveMovementClass]. */
    fun loadStillSinceMs(context: Context): Long = getLongPref(context, "still_since_ms", 0L)

    /** R2: the place the phone lies still at, and whether its last fix says it moves (see [io.github.vipemee.hopmap.location.StillSince]). */
    fun loadStillState(context: Context) = io.github.vipemee.hopmap.location.StillSince.decode(loadStillSinceMs(context), getStringPrefOrNull(context, "still_state"))
    /** The same for the upload pace at night: 0 also while the last fix shows a move. */
    fun loadLyingSinceMs(context: Context): Long = loadStillState(context).let { if (it.moving != null) 0L else it.sinceMs }
    fun loadStillSinceParams(context: Context) = io.github.vipemee.hopmap.location.StillSince.Params(
        moveM = MvSettings.get(context, MvSettings.STILL_MOVE_M), moveNetM = MvSettings.get(context, MvSettings.STILL_MOVE_NET_M),
        walkingMps = loadWalkingSpeedMps(context), speedMaxAccM = loadVehicleGate(context).maxAccM, stopSeenMs = MvSettings.ms(context, MvSettings.STILL_STOP_SEEN_S),
    )

    /** R1: the last tries to start the recording service from the background. */
    fun loadServiceRestart(context: Context) = io.github.vipemee.hopmap.location.ServiceRestart.decode(getStringPrefOrNull(context, "service_restart"))
    fun saveServiceRestart(context: Context, s: io.github.vipemee.hopmap.location.ServiceRestart.State) = putStringPrefValue(context, "service_restart", io.github.vipemee.hopmap.location.ServiceRestart.encode(s))

    /** R3: the watch requests already read, so that a new process does not read the same message twice (it can be decrypted only once). */
    fun loadWatchTags(context: Context): String? = getStringPrefOrNull(context, "watch_group_tags")
    fun saveWatchTags(context: Context, v: String) = putStringPrefValue(context, "watch_group_tags", v)

    /** AT1: the after-trip watch (end time, checks in a row without a usable fix). */
    fun loadAfterTrip(context: Context) = io.github.vipemee.hopmap.location.AfterTripWatch.State(
        getLongPref(context, "after_trip_until_ts", 0L), getLongPref(context, "after_trip_coarse", 0L).toInt(),
    )
    fun saveAfterTrip(context: Context, s: io.github.vipemee.hopmap.location.AfterTripWatch.State) {
        putLongPref(context, "after_trip_until_ts", s.untilMs)
        putLongPref(context, "after_trip_coarse", s.coarse.toLong())
    }

    /** F9-1: when the solo (account) part of a slot last uploaded, and when the retention purge last ran. */
    fun loadLastSoloUploadTs(context: Context): Long = getLongPref(context, "last_solo_upload_ts", 0L)
    fun saveLastSoloUploadTs(context: Context, ts: Long) = putLongPref(context, "last_solo_upload_ts", ts)
    fun loadLastPurgeTs(context: Context): Long = getLongPref(context, "last_purge_ts", 0L)
    fun saveLastPurgeTs(context: Context, ts: Long) = putLongPref(context, "last_purge_ts", ts)
    fun loadPurgeIntervalMs(context: Context): Long = getLongPref(context, "purge_interval_ms", 6 * 3_600_000L)
    /** F9-1: SoloSync.prepare probes config.bin (a GET) at most this often per process and folder (default 6 h). */
    fun loadConfigCheckIntervalMs(context: Context): Long = getLongPref(context, "config_check_interval_ms", 6 * 3_600_000L)

    /**
     * F9-2 + B1-3: history layout written by this phone, 1 = one file per day (legacy), 2 = small per-batch files.
     * Default 2; a phone that stored the old default 1 is moved to 2 once (the owner can set 1 again afterwards).
     */
    fun loadHistLayout(context: Context): Int = try {
        val p = prefs(context)
        val stored = if (p.contains("hist_layout")) p.getLong("hist_layout", 1L) else null
        val r = io.github.vipemee.hopmap.sync.HistLayoutPolicy.resolve(stored, p.getBoolean("hist_layout_migrated", false))
        if (r.storeLayout || r.storeMigratedFlag) {
            val e = p.edit()
            if (r.storeLayout) e.putLong("hist_layout", r.layout.toLong())
            if (r.storeMigratedFlag) e.putBoolean("hist_layout_migrated", true)
            e.apply()
        }
        r.layout
    } catch (e: Exception) { 2 }
    fun saveHistLayout(context: Context, layout: Int) {
        putBoolPref(context, "hist_layout_migrated", true)
        putLongPref(context, "hist_layout", if (layout == 2) 2L else 1L)
    }

    /** B1-2/B1-3: UTC days (CSV) whose damaged day file was moved aside and whose rebuilt copy is not written yet. */
    fun loadHistRebuildPending(context: Context): Set<String> = try {
        (prefs(context).getString("hist_rebuild_pending", "") ?: "").split(',').filter { it.isNotBlank() }.toSet()
    } catch (e: Exception) { emptySet() }
    fun setHistRebuildPending(context: Context, day: String, pending: Boolean) {
        try {
            val s = loadHistRebuildPending(context).toMutableSet()
            if (pending) s.add(day) else s.remove(day)
            prefs(context).edit().putString("hist_rebuild_pending", s.sorted().joinToString(",")).apply()
        } catch (e: Exception) { Log.e(TAG, "hist rebuild pending", e) }
    }
    /** B1-3: the one-time check of the legacy day files of the last days (done after the move to layout 2). */
    fun loadHistLegacyChecked(context: Context): Boolean = getBoolPref(context, "hist_legacy_checked", false)
    fun saveHistLegacyChecked(context: Context, v: Boolean) = putBoolPref(context, "hist_legacy_checked", v)

    // ---- B1-4/B1-5: failing uploads --------------------------------------------------------------
    /** Waiting steps after consecutive deterministic upload failures, minutes CSV (default "5,10,20,60"). */
    // --- B3-1 / B3-2 / B3-3 / B3-4 (battery proxies) ---

    /** Network backoff steps (minutes) after a real connection error: 1, 2, 5, 15 by default. Empty = the defaults. */
    fun loadNetBackoffCsv(context: Context): String = try { prefs(context).getString("net_backoff_min", "") ?: "" } catch (e: Exception) { "" }
    fun saveNetBackoffCsv(context: Context, csv: String) { try { prefs(context).edit().putString("net_backoff_min", csv.trim()).apply() } catch (e: Exception) { Log.e(TAG, "net backoff", e) } }
    fun loadNetFailures(context: Context): Int = getLongPref(context, "net_failures", 0L).toInt()
    fun saveNetFailures(context: Context, n: Int) = putLongPref(context, "net_failures", n.toLong())
    fun loadNetLastFailureTs(context: Context): Long = getLongPref(context, "net_last_failure_ts", 0L)
    fun saveNetLastFailureTs(context: Context, v: Long) = putLongPref(context, "net_last_failure_ts", v)

    /** Minimum time between two significant-motion triggers that may advance a cycle (ms). */
    fun loadMotionCooldownMs(context: Context): Long = getLongPref(context, "motion_cooldown_ms", 180_000L)
    fun saveMotionCooldownMs(context: Context, v: Long) = putLongPref(context, "motion_cooldown_ms", v)

    /** One-time migration of the old "fixed upload OFF" to the paced schedule (B3-4). Returns true when it switched it on now. */
    fun migrateFixedUpload(context: Context): Boolean {
        if (getBoolPref(context, "fixed_upload_migrated", false)) return false
        prefs(context).edit().putBoolean("fixed_upload_migrated", true).commit()
        if (loadFixedUploadEnabled(context)) return false
        saveFixedUploadEnabled(context, true)
        return true
    }

    fun loadUploadBackoffCsv(context: Context): String = try { prefs(context).getString("upload_backoff_min", "") ?: "" } catch (e: Exception) { "" }
    fun saveUploadBackoffCsv(context: Context, csv: String) { try { prefs(context).edit().putString("upload_backoff_min", csv.trim()).apply() } catch (e: Exception) { Log.e(TAG, "backoff", e) } }
    fun loadUploadFailures(context: Context): Int = getLongPref(context, "upload_failures", 0L).toInt()
    fun saveUploadFailures(context: Context, n: Int) = putLongPref(context, "upload_failures", n.toLong())
    fun loadUploadLastFailureTs(context: Context): Long = getLongPref(context, "upload_last_failure_ts", 0L)
    fun saveUploadLastFailureTs(context: Context, ts: Long) = putLongPref(context, "upload_last_failure_ts", ts)
    /** Since when uploads fail for a reason other than the network (0 = they do not) and why ("corrupt" or "refused"). */
    fun loadUploadFailingSince(context: Context): Long = getLongPref(context, "upload_failing_since", 0L)
    fun saveUploadFailingSince(context: Context, ts: Long) = putLongPref(context, "upload_failing_since", ts)
    fun loadUploadFailingDetail(context: Context): String = try { prefs(context).getString("upload_failing_detail", "") ?: "" } catch (e: Exception) { "" }
    fun saveUploadFailingDetail(context: Context, v: String) { try { prefs(context).edit().putString("upload_failing_detail", v).apply() } catch (e: Exception) { Log.e(TAG, "failing", e) } }
    /** B1-4: most positions kept in the upload queue; above it the oldest are thinned (default 2000). */
    fun loadUploadQueueMax(context: Context): Int = getLongPref(context, "upload_queue_max", 2000L).toInt()
    fun saveUploadQueueMax(context: Context, v: Int) = putLongPref(context, "upload_queue_max", v.toLong())

    /** F9-4: viewer copy as base + delta files (default OFF until the viewer reads deltas). */
    fun loadViewerDeltaEnabled(context: Context): Boolean = getBoolPref(context, "viewer_delta_enabled", false)
    fun saveViewerDeltaEnabled(context: Context, on: Boolean) { try { prefs(context).edit().putBoolean("viewer_delta_enabled", on).apply() } catch (e: Exception) { Log.e(TAG, "viewer delta", e) } }
    /** F9-4: how often the whole viewer base is re-sealed when deltas are on (default 24 h). */
    fun loadViewerBaseIntervalMs(context: Context): Long = getLongPref(context, "viewer_base_interval_ms", 24 * 3_600_000L)
    fun loadViewerBaseId(context: Context): Long = getLongPref(context, "viewer_base_id", 0L)
    fun saveViewerBaseId(context: Context, id: Long) = putLongPref(context, "viewer_base_id", id)
    /** CR-B8 (setting): how many taken delta numbers (412) are skipped before the step fails. */
    fun loadViewerDeltaMaxSkips(context: Context): Int = getLongPref(context, "viewer_delta_max_skips", 20L).toInt()
    fun loadViewerDeltaSeq(context: Context): Long = getLongPref(context, "viewer_delta_seq", 0L)
    fun saveViewerDeltaSeq(context: Context, seq: Long) = putLongPref(context, "viewer_delta_seq", seq)
    /** Timestamp (ms) of the newest filtered point already in the viewer base or a delta. */
    fun loadViewerCoveredIso(context: Context): String = try { prefs(context).getString("viewer_covered_iso", "") ?: "" } catch (e: Exception) { "" }
    fun saveViewerCoveredIso(context: Context, iso: String) { try { prefs(context).edit().putString("viewer_covered_iso", iso).apply() } catch (e: Exception) { Log.e(TAG, "viewer covered", e) } }
    fun loadViewerLastUploadAt(context: Context): Long = getLongPref(context, "viewer_last_upload_at", 0L)
    fun saveViewerLastUploadAt(context: Context, ts: Long) = putLongPref(context, "viewer_last_upload_at", ts)

    /** CR-B3: steps of a "Delete all my trace" still to do on the server (see sync/ServerWipe), "" = none. Written synchronously. */
    fun loadServerWipePending(context: Context): String = try { prefs(context).getString("server_wipe_pending", "") ?: "" } catch (e: Exception) { "" }
    fun saveServerWipePending(context: Context, steps: String) {
        try { prefs(context).edit().putString("server_wipe_pending", steps).commit() } catch (e: Exception) { Log.e(TAG, "server wipe pending", e) }
    }
    /** M3: [io.github.vipemee.hopmap.sync.DataMode]; null = never chosen. [serverWipe]: the deletion asked with the switch, in the same write. */
    fun loadDataMode(context: Context): String? = try { prefs(context).getString("data_mode", null) } catch (e: Exception) { null }
    fun saveDataMode(context: Context, mode: String, serverWipe: String? = null) {
        prefs(context).edit().putString("data_mode", mode).apply { if (serverWipe != null) putString("server_wipe_pending", serverWipe) }.commit()
    }

    /** M3: the trace recorded without an account still has to be backed up (signed in while only the minimum is sent). */
    fun loadHistoryBackupDue(context: Context): Boolean = getBoolPref(context, "history_backup_due", false)
    fun saveHistoryBackupDue(context: Context, due: Boolean) = putBoolPref(context, "history_backup_due", due)

    fun loadViewerDeltaMinIntervalMs(context: Context): Long = getLongPref(context, "viewer_delta_min_interval_ms", 15 * 60_000L)

    fun saveFixedUploadIntervalMs(context: Context, ms: Long) {
        putLongPref(context, "fixed_upload_interval_ms", ms)
        putLongPref(context, "next_upload_slot_ts", 0L) // re-align on the new slot length
    }

    fun savePadBucketPosition(context: Context, bytes: Int) = putLongPref(context, "pad_bucket_position", bytes.toLong())

    fun savePadBucketTrace(context: Context, bytes: Int) = putLongPref(context, "pad_bucket_trace", bytes.toLong())

    fun saveLoginExtraHosts(context: Context, csv: String) {
        try { prefs(context).edit().putString(KEY_LOGIN_EXTRA_HOSTS, csv.trim()).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store login hosts", e) }
    }

    /** A1-12: most queued points sent in one fixed slot (the rest wait for the next slot). */
    fun loadFixedUploadBatchMax(context: Context): Int = getLongPref(context, "fixed_upload_batch_max", 500L).toInt()

    fun loadNextUploadSlotTs(context: Context): Long = getLongPref(context, "next_upload_slot_ts", 0L)

    fun saveNextUploadSlotTs(context: Context, ts: Long) {
        prefs(context).edit().putLong("next_upload_slot_ts", ts).apply()
    }

    fun removePendingPosition(context: Context, id: Long) {
        try { store(context).removePending(id) }
        catch (e: Exception) { Log.e(TAG, "Failed to dequeue a position", e) }
    }

    fun pendingPositionCount(context: Context): Int =
        try { store(context).pendingCount() } catch (e: Exception) { 0 }

    /** Positions pending upload (GeoJSON JSONArray, chronological order) — for the diagnostic export. */
    fun loadPendingPositions(context: Context): JSONArray =
        try { store(context).loadPending() } catch (e: Exception) { JSONArray() }

    /** User's preferred history depth (days, 0 = unlimited). Default: 30 d. */
    fun saveUserRetentionDays(context: Context, days: Int) {
        try {
            prefs(context).edit().putInt(KEY_USER_RETENTION_DAYS, days).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store user retention", e)
        }
    }

    fun loadUserRetentionDays(context: Context): Int {
        return try {
            prefs(context).getInt(KEY_USER_RETENTION_DAYS, 30)
        } catch (e: Exception) {
            30
        }
    }

    // OF-B1/B2: one target delay per movement state (ms). The preset indices below are what installs up to beta37 stored.
    private const val KEY_TARGET_VEHICLE = "interval_target_vehicle_ms"
    private const val KEY_TARGET_WALKING = "interval_target_walking_ms"
    private const val KEY_TARGET_STOPPED = "interval_target_stopped_ms"
    private const val KEY_INTERVAL_VEHICLE = "interval_preset_vehicle"
    private const val KEY_INTERVAL_WALKING = "interval_preset_walking"
    private const val KEY_INTERVAL_STOPPED = "interval_preset_stopped"

    fun saveIntervalTargets(context: Context, t: io.github.vipemee.hopmap.location.AdaptiveInterval.Targets) {
        try {
            prefs(context).edit()
                .putLong(KEY_TARGET_VEHICLE, t.vehicleMs)
                .putLong(KEY_TARGET_WALKING, t.walkingMs)
                .putLong(KEY_TARGET_STOPPED, t.stoppedMs)
                .apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store the interval targets", e)
        }
    }

    /** The targets in force; an install that never chose any gets them from its old ranges ([io.github.vipemee.hopmap.location.AdaptiveInterval.fromOldPresets]). */
    fun loadIntervalTargets(context: Context): io.github.vipemee.hopmap.location.AdaptiveInterval.Targets {
        return try {
            val p = prefs(context)
            val old = io.github.vipemee.hopmap.location.AdaptiveInterval.fromOldPresets(
                p.getInt(KEY_INTERVAL_VEHICLE, io.github.vipemee.hopmap.location.AdaptiveInterval.OLD_DEFAULT_VEHICLE),
                p.getInt(KEY_INTERVAL_WALKING, io.github.vipemee.hopmap.location.AdaptiveInterval.OLD_DEFAULT_WALKING),
                p.getInt(KEY_INTERVAL_STOPPED, io.github.vipemee.hopmap.location.AdaptiveInterval.OLD_DEFAULT_STOPPED),
            )
            fun ms(key: String, def: Long) = p.getLong(key, def).coerceIn(io.github.vipemee.hopmap.location.AdaptiveInterval.MIN_MS, io.github.vipemee.hopmap.location.AdaptiveInterval.MAX_MS)
            io.github.vipemee.hopmap.location.AdaptiveInterval.Targets(ms(KEY_TARGET_VEHICLE, old.vehicleMs), ms(KEY_TARGET_WALKING, old.walkingMs), ms(KEY_TARGET_STOPPED, old.stoppedMs))
        } catch (e: Exception) {
            io.github.vipemee.hopmap.location.AdaptiveInterval.ACCURATE
        }
    }

    // --- User-editable reference values (AGENTS.md rule: thresholds, timeouts, max ages,
    // intervals and caps are SETTINGS, never hardcoded constants) ---
    private const val KEY_LOCATION_TIMEOUT_S = "location_timeout_s"
    private const val KEY_LOCATION_MAX_WAIT_MS = "location_max_wait_ms"
    private const val KEY_GOOD_ACCURACY_M = "good_accuracy_m"
    private const val KEY_FUSED_INTERVAL_MS = "fused_interval_ms"
    private const val KEY_FUSED_MIN_INTERVAL_MS = "fused_min_interval_ms"
    private const val KEY_MAX_ACCURACY_M = "max_accuracy_m"
    private const val KEY_MAX_SPEED_MPS = "max_speed_mps"
    private const val KEY_STATIONARY_MARGIN_M = "stationary_margin_m"
    private const val KEY_STILL_THRESHOLD_MPS2 = "still_threshold_mps2"
    private const val KEY_STILL_AFTER_MS = "still_after_ms"
    private const val KEY_VEHICLE_SPEED_MPS = "vehicle_speed_mps"
    private const val KEY_WALKING_SPEED_MPS = "walking_speed_mps"
    private const val KEY_MAP_POLL_MS = "map_poll_ms"
    private const val KEY_TRACE_MIN_WIDTH_M = "trace_min_width_m"
    private const val KEY_MOVEMENT_CLASS = "movement_class"
    private const val KEY_MOVEMENT_CANDIDATE = "movement_candidate"
    private const val KEY_MOVEMENT_CANDIDATE_SINCE = "movement_candidate_since"
    private const val KEY_UPGRADE_CONFIRM_MS = "movement_upgrade_confirm_ms"
    private const val KEY_DOWNGRADE_AFTER_MS = "movement_downgrade_after_ms"
    private const val KEY_SPEED_MAX_AGE_MS = "speed_max_age_ms"
    private const val KEY_LAST_INTERVAL_MS = "last_interval_ms"
    private const val KEY_MURENA_HTTP_TIMEOUT_MS = "murena_http_timeout_ms"
    private const val KEY_DAV_HTTP_TIMEOUT_MS = "dav_http_timeout_ms"
    private const val KEY_LOGIN_POLL_INTERVAL_MS = "login_poll_interval_ms"
    private const val KEY_LOGIN_POLL_MAX_ATTEMPTS = "login_poll_max_attempts"
    private const val KEY_LOGIN_EXTRA_HOSTS = "login_extra_hosts"

    private const val KEY_LAST_PUBLISHED_TS = "last_published_ts"
    private const val KEY_HIST_APPEND_MAX_ATTEMPTS = "hist_append_max_attempts"
    private const val KEY_STOPPED_HB_IDX = "stopped_hb_idx"
    private const val KEY_NEXT_HB_DUE_TS = "next_hb_due_ts"
    private const val KEY_NEXT_FIX_DUE_TS = "next_fix_due_ts"
    private const val KEY_HELP_TOUR_SHOWN = "help_tour_shown"
    private const val KEY_MOTION_CYCLE_MIN_INTERVAL_MS = "motion_cycle_min_interval_ms"
    private const val KEY_LAST_CYCLE_TS = "last_cycle_ts"
    private const val KEY_LOG_MAX_BYTES = "log_max_bytes"
    private const val KEY_GAP_DETECT_FACTOR = "gap_detect_factor"
    private const val KEY_RECEIVER_WORK_TIMEOUT_MS = "receiver_work_timeout_ms"
    private const val KEY_USE_ALARM_CLOCK = "use_alarm_clock"
    private const val KEY_WATCHDOG_BLOCK_MS = "watchdog_block_ms"
    private const val KEY_VIEWER_PASSPHRASE = "viewer_passphrase"
    private const val KEY_VIEWER_RESEALED_AT = "viewer_resealed_at"
    private const val KEY_VIEWER_RESEAL_INTERVAL_MS = "viewer_reseal_interval_ms"
    private const val KEY_PAIRING_CLOCK_SKEW_MS = "pairing_clock_skew_ms"
    private const val KEY_LAST_STEP_COUNT = "last_step_count"
    private const val KEY_PAIRING_MAX_TTL_SEC = "pairing_max_ttl_sec"

    /** Epoch ms of the newest position successfully published to pos/ (group or solo) — out-of-order guard. */
    /**
     * [scope] separates the destinations: "" = solo; a group uses "<groupId>@<epoch>". One shared
     * value let the solo publish (first in each cycle) make the group publish look "not newer"
     * and skip it, and a new MLS epoch must force a re-publish (a joiner cannot read older epochs).
     */
    fun saveLastPublishedTs(context: Context, tsMs: Long, scope: String = "") =
        putLongPref(context, if (scope.isEmpty()) KEY_LAST_PUBLISHED_TS else KEY_LAST_PUBLISHED_TS + "_" + scope, tsMs)
    fun loadLastPublishedTs(context: Context, scope: String = ""): Long =
        getLongPref(context, if (scope.isEmpty()) KEY_LAST_PUBLISHED_TS else KEY_LAST_PUBLISHED_TS + "_" + scope, 0L)

    /** Max attempts of a conflicted hist/ append before giving up (re-read + retry). */
    fun loadHistAppendMaxAttempts(context: Context): Int =
        getLongPref(context, KEY_HIST_APPEND_MAX_ATTEMPTS, 3L).toInt()

    /** Next due timestamp (epoch ms) of a heartbeat (cheap re-publish, no GPS) / of a full GPS cycle. */
    fun saveNextHbDueTs(context: Context, ts: Long) = putLongPref(context, KEY_NEXT_HB_DUE_TS, ts)
    fun loadNextHbDueTs(context: Context): Long = getLongPref(context, KEY_NEXT_HB_DUE_TS, 0L)
    fun saveNextFixDueTs(context: Context, ts: Long) = putLongPref(context, KEY_NEXT_FIX_DUE_TS, ts)
    fun loadNextFixDueTs(context: Context): Long = getLongPref(context, KEY_NEXT_FIX_DUE_TS, 0L)

    fun saveHelpTourShown(context: Context, shown: Boolean) =
        putLongPref(context, KEY_HELP_TOUR_SHOWN, if (shown) 1L else 0L)
    fun loadHelpTourShown(context: Context): Boolean = getLongPref(context, KEY_HELP_TOUR_SHOWN, 0L) == 1L

    /** BF2 (settings): retries of a motion-triggered cycle that got no acceptable fix, delay between them, and the GPS wait of a retry. */
    fun loadMotionRetryMax(context: Context): Int = getLongPref(context, "motion_retry_max", 3L).toInt()
    fun loadMotionRetryDelayMs(context: Context): Long = getLongPref(context, "motion_retry_delay_ms", 45_000L)
    fun loadMotionRetryWaitS(context: Context): Long = getLongPref(context, "motion_retry_wait_s", 30L)

    /** Min delay between two cycles (any trigger) — debounces the significant-motion storm. */
    fun loadMotionCycleMinIntervalMs(context: Context): Long =
        getLongPref(context, KEY_MOTION_CYCLE_MIN_INTERVAL_MS, 60_000L)

    /** Timestamp of the last daemon/foreground cycle (for the motion debounce). */
    fun saveLastCycleTs(context: Context, ts: Long) = putLongPref(context, KEY_LAST_CYCLE_TS, ts)
    fun loadLastCycleTs(context: Context): Long = getLongPref(context, KEY_LAST_CYCLE_TS, 0L)
    /** ST2: the last position check (a cycle that tried for a fix): its time and what it got (gps, coarse, none). Never written by a heartbeat. */
    fun saveLastCheck(context: Context, ts: Long, src: String) {
        try { prefs(context).edit().putLong("last_check_ts", ts).putString("last_check_src", src).apply() } catch (e: Exception) { Log.e(TAG, "last check", e) }
    }
    fun loadLastCheckTs(context: Context): Long = getLongPref(context, "last_check_ts", 0L)
    fun loadLastCheckSrc(context: Context): String? = try { prefs(context).getString("last_check_src", null) } catch (e: Exception) { null }

    // ---- F6: watch request (docs/WATCH-REQUEST.md); every number is a setting ----------------

    /** Accept watch requests (default on; the owner can refuse them). */
    fun loadWatchEnabled(context: Context): Boolean = getBoolPref(context, "watch_enabled", true)
    fun saveWatchEnabled(context: Context, on: Boolean) {
        try { prefs(context).edit().putBoolean("watch_enabled", on).apply() } catch (e: Exception) { Log.e(TAG, "watch enabled", e) }
    }
    fun loadWatchClockSkewMs(context: Context): Long = getLongPref(context, "watch_clock_skew_ms", 5 * 60_000L)
    fun loadWatchLeaseMaxMs(context: Context): Long = getLongPref(context, "watch_lease_max_ms", 10 * 60_000L)
    fun saveWatchLeaseMaxMs(context: Context, ms: Long) = putLongPref(context, "watch_lease_max_ms", ms)
    fun loadWatchBudgetPerHourMs(context: Context): Long = getLongPref(context, "watch_budget_per_hour_ms", 30 * 60_000L)
    fun saveWatchBudgetPerHourMs(context: Context, ms: Long) = putLongPref(context, "watch_budget_per_hour_ms", ms)
    /** While watched: how often the request file is looked at (default 60 s), and the pace of fresh fixes (default 20 s). */
    fun loadWatchCheckMs(context: Context): Long = getLongPref(context, "watch_check_ms", 60_000L)
    fun saveWatchCheckMs(context: Context, ms: Long) = putLongPref(context, "watch_check_ms", ms)
    fun loadWatchFixIntervalMs(context: Context): Long = getLongPref(context, "watch_fix_interval_ms", 20_000L).coerceAtLeast(5_000L)
    fun saveWatchFixIntervalMs(context: Context, ms: Long) = putLongPref(context, "watch_fix_interval_ms", ms)
    /** The persisted lease state (JSON of WatchRequest.State) and when the request file was last looked at. */
    fun loadWatchStateJson(context: Context): String? = try { prefs(context).getString("watch_state", null) } catch (e: Exception) { null }
    fun saveWatchStateJson(context: Context, json: String) {
        try { prefs(context).edit().putString("watch_state", json).apply() } catch (e: Exception) { Log.e(TAG, "watch state", e) }
    }
    fun loadWatchLastCheckTs(context: Context): Long = getLongPref(context, "watch_last_check_ts", 0L)
    fun saveWatchLastCheckTs(context: Context, ts: Long) = putLongPref(context, "watch_last_check_ts", ts)
    /** Set when a lease was just granted: the receiver then takes a fix at once. Read and cleared by [takeWatchJustGranted]. */
    fun saveWatchJustGranted(context: Context, on: Boolean) {
        try { prefs(context).edit().putBoolean("watch_just_granted", on).apply() } catch (e: Exception) { Log.e(TAG, "watch granted", e) }
    }
    fun takeWatchJustGranted(context: Context): Boolean = try {
        val v = prefs(context).getBoolean("watch_just_granted", false)
        if (v) prefs(context).edit().putBoolean("watch_just_granted", false).apply()
        v
    } catch (e: Exception) { false }
    /** Time of the last fresh position sent as a watch answer (so each fix is sent once). */
    fun loadWatchLastAnswerFixTs(context: Context): Long = getLongPref(context, "watch_last_answer_fix_ts", 0L)
    fun saveWatchLastAnswerFixTs(context: Context, ts: Long) = putLongPref(context, "watch_last_answer_fix_ts", ts)

    // ---- F10: status report (docs/STATUS-REPORT.md) -----------------------------------------

    /** While still: how often the status is renewed when nothing changed (default 5 min since OD-1, was 30). */
    fun loadStatusHeartbeatMs(context: Context): Long = getLongPref(context, "status_heartbeat_ms", io.github.vipemee.hopmap.location.AdaptiveInterval.DEFAULT_STATUS_HEARTBEAT_MS)
    fun saveStatusHeartbeatMs(context: Context, ms: Long) = putLongPref(context, "status_heartbeat_ms", ms)
    fun loadStatusSlackPercent(context: Context): Int = getLongPref(context, "status_slack_percent", 75L).toInt()
    fun loadStatusMinSlackMs(context: Context): Long = getLongPref(context, "status_min_slack_ms", 120_000L)
    /** Share the battery level in the status (default OFF). */
    fun loadStatusBattery(context: Context): Boolean = getBoolPref(context, "status_battery", false)
    fun saveStatusBattery(context: Context, on: Boolean) {
        try { prefs(context).edit().putBoolean("status_battery", on).apply() } catch (e: Exception) { Log.e(TAG, "status battery", e) }
    }
    fun loadStatusBatteryLowPct(context: Context): Int = getLongPref(context, "battery_low_pct", 5L).toInt()
    /** The last status written (JSON, without padding) and its sequence number. */
    fun loadLastStatusJson(context: Context): String? = try { prefs(context).getString("last_status_json", null) } catch (e: Exception) { null }
    fun saveLastStatusJson(context: Context, json: String) {
        try { prefs(context).edit().putString("last_status_json", json).apply() } catch (e: Exception) { Log.e(TAG, "status", e) }
    }
    fun loadStatusSeq(context: Context): Long = getLongPref(context, "status_seq", 0L)
    fun saveStatusSeq(context: Context, v: Long) = putLongPref(context, "status_seq", v)
    /** F2: the boot this phone is in now: the system boot counter and the boot time from the uptime clock. */
    fun currentBoot(context: Context): io.github.vipemee.hopmap.sync.GaspPolicy.Boot = io.github.vipemee.hopmap.sync.GaspPolicy.Boot(
        try { android.provider.Settings.Global.getInt(context.contentResolver, "boot_count", -1) } catch (e: Exception) { -1 },
        System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime(),
    )
    /**
     * A pending last-gasp reason (battery_low, shutdown, location_off, permission_revoked). F2: a "shutdown" gasp of an earlier boot (or
     * saved before the boot was recorded) is dropped here, so the first status after a restart no longer says last_gasp.
     */
    fun loadGasp(context: Context): String? {
        val stored = try { prefs(context).getString("status_gasp", null) } catch (e: Exception) { null } ?: return null
        val p = prefs(context)
        val sb = if (p.contains("status_gasp_boot_ms")) io.github.vipemee.hopmap.sync.GaspPolicy.Boot(p.getInt("status_gasp_boot_count", -1), p.getLong("status_gasp_boot_ms", 0L)) else null
        val now = currentBoot(context)
        val keep = io.github.vipemee.hopmap.sync.GaspPolicy.effective(stored, sb, now)
        if (keep == null) {
            io.github.vipemee.hopmap.util.LogFile.log(TAG, "last gasp '$stored' dropped: saved in boot ${sb?.count ?: "unknown"}, now boot ${now.count}")
            saveGasp(context, null)
        }
        return keep
    }
    fun saveGasp(context: Context, v: String?) {
        try {
            val b = currentBoot(context)
            prefs(context).edit().apply {
                if (v == null) { remove("status_gasp"); remove("status_gasp_boot_count"); remove("status_gasp_boot_ms") }
                else { putString("status_gasp", v); putInt("status_gasp_boot_count", b.count); putLong("status_gasp_boot_ms", b.epochMs) }
            }.apply()
            if (v != null) io.github.vipemee.hopmap.util.LogFile.log(TAG, "last gasp '$v' saved, boot ${b.count}")
        } catch (e: Exception) { Log.e(TAG, "gasp", e) }
    }
    /** F2: the warning the owner dismissed (see GaspPolicy.dismissKey), "" = none. */
    fun loadWarningDismissed(context: Context): String? = try { prefs(context).getString("status_warning_dismissed", null) } catch (e: Exception) { null }
    fun saveWarningDismissed(context: Context, key: String?) {
        try { prefs(context).edit().apply { if (key == null) remove("status_warning_dismissed") else putString("status_warning_dismissed", key) }.apply() } catch (e: Exception) { Log.e(TAG, "dismiss", e) }
    }
    fun loadOfflineSince(context: Context): Long = getLongPref(context, "offline_since", 0L)
    fun saveOfflineSince(context: Context, ts: Long) = putLongPref(context, "offline_since", ts)
    /** When the current reason started (so "since" survives restarts). */
    fun loadReasonSince(context: Context): Long = getLongPref(context, "status_reason_since", 0L)
    fun saveReasonSince(context: Context, ts: Long) = putLongPref(context, "status_reason_since", ts)
    fun loadReasonCode(context: Context): String = try { prefs(context).getString("status_reason_code", "none") ?: "none" } catch (e: Exception) { "none" }
    fun saveReasonCode(context: Context, v: String) {
        try { prefs(context).edit().putString("status_reason_code", v).apply() } catch (e: Exception) { Log.e(TAG, "reason", e) }
    }
    /** Group mode: when this phone last wrote its watch request, and how often it renews it (default 4 min). */
    fun loadWatchRequestRenewMs(context: Context): Long = getLongPref(context, "watch_request_renew_ms", 4 * 60_000L)
    fun loadWatchRequestLeaseMs(context: Context): Long = getLongPref(context, "watch_request_lease_ms", 10 * 60_000L)
    fun loadWatchRequestLastTs(context: Context): Long = getLongPref(context, "watch_request_last_ts", 0L)
    fun saveWatchRequestLastTs(context: Context, ts: Long) = putLongPref(context, "watch_request_last_ts", ts)
    /** The group the last request was written to. */
    fun loadWatchRequestGroup(context: Context): String? = try { prefs(context).getString("watch_request_group", null) } catch (e: Exception) { null }
    fun saveWatchRequestGroup(context: Context, id: String) { try { prefs(context).edit().putString("watch_request_group", id).apply() } catch (e: Exception) { } }

    // ---- F5: long gaps while stopped -------------------------------------------------------

    /** The foreground loop waits in slices of this length (default 60 s) and re-reads the stored due time. */
    fun loadServiceSliceMs(context: Context): Long = getLongPref(context, "service_slice_ms", 60_000L).coerceAtLeast(5_000L)

    /** F5-3: the sync alarm runs the cycle itself when the foreground service is overdue by more than this (default 120 s). */
    fun loadServiceOverdueGraceMs(context: Context): Long = getLongPref(context, "service_overdue_grace_ms", 120_000L)
    fun saveServiceOverdueGraceMs(context: Context, ms: Long) = putLongPref(context, "service_overdue_grace_ms", ms)

    /** F5-2: a sync alarm delivered later than this after its scheduled time counts as late (default 120 s). */
    fun loadAlarmLateMs(context: Context): Long = getLongPref(context, "alarm_late_ms", 120_000L)

    /** F5-2: a trace point that stood still at least this long shows "Stayed here from .. to .." (default 10 min). */
    fun loadTraceStayMinMs(context: Context): Long = getLongPref(context, "trace_stay_min_ms", 600_000L)

    /** The same skip reason is logged again only after this long (default 1 h). */
    fun loadSkipRepeatMs(context: Context): Long = getLongPref(context, "skip_repeat_ms", 3_600_000L)

    /** Retry delay of the sync alarm while a fix is overdue (default 60 s). */
    fun loadOverdueRetryMs(context: Context): Long = getLongPref(context, "overdue_retry_ms", 60_000L)

    /** F5-5: also arm the exact alarm (alarm icon) while stopped. Default OFF; the cheapest fix if Doze delays the wake-ups. */
    fun loadStoppedAlarmClock(context: Context): Boolean = getBoolPref(context, "stopped_alarm_clock", false)
    fun saveStoppedAlarmClock(context: Context, on: Boolean) {
        try { prefs(context).edit().putBoolean("stopped_alarm_clock", on).apply() } catch (e: Exception) { Log.e(TAG, "stopped alarm clock", e) }
    }

    /** When the next sync alarm was asked to fire (epoch ms): the lateness of a delivery is "now minus this". */
    fun saveAlarmScheduledTs(context: Context, ts: Long) = putLongPref(context, "alarm_scheduled_ts", ts)
    fun loadAlarmScheduledTs(context: Context): Long = getLongPref(context, "alarm_scheduled_ts", 0L)

    /** Last cycle skipped on purpose: a reason code from [io.github.vipemee.hopmap.location.GapReason] and when. */
    fun saveCycleSkip(context: Context, reason: String, ts: Long) {
        try { prefs(context).edit().putString("last_skip_reason", reason).putLong("last_skip_ts", ts).apply() } catch (e: Exception) { Log.e(TAG, "skip", e) }
    }
    fun loadSkipReason(context: Context): String? = try { prefs(context).getString("last_skip_reason", null) } catch (e: Exception) { null }
    fun loadSkipTs(context: Context): Long = getLongPref(context, "last_skip_ts", 0L)

    /** The reason of the gap that ended with the current cycle: stamped once on the first point after the gap. */
    fun savePendingGapReason(context: Context, reason: String?) {
        try { prefs(context).edit().apply { if (reason == null) remove("pending_gap_reason") else putString("pending_gap_reason", reason) }.apply() } catch (e: Exception) { Log.e(TAG, "gap reason", e) }
    }
    fun loadDenseGapMs(context: Context): Long = MvSettings.ms(context, MvSettings.DENSE_GAP)
    /** MV4: the no-GPS state: consecutive unusable cycles and when the streak began (0 = none). */
    fun loadNoFix(context: Context): LongArray = longArrayOf(getLongPref(context, "no_fix_streak", 0L), getLongPref(context, "no_fix_since", 0L))
    fun saveNoFix(context: Context, streak: Int, since: Long) {
        try { prefs(context).edit().putLong("no_fix_streak", streak.toLong()).putLong("no_fix_since", since).apply() } catch (e: Exception) { Log.e(TAG, "no fix", e) }
    }
    fun loadNoFixCycles(context: Context): Int = MvSettings.get(context, MvSettings.NOFIX_CYCLES).toInt()
    /** MV8: the still-stop rule (settings, Advanced). */
    /** MV12: the fix wait extension (setting). */
    class FixWaitExt(val enabled: Boolean, val waitMs: Long, val minSatellites: Int)
    fun loadFixWaitExtParams(context: Context) = FixWaitExt(MvSettings.flag(context, MvSettings.EXT_WAIT), MvSettings.ms(context, MvSettings.EXT_WAIT_S), MvSettings.get(context, MvSettings.EXT_MIN_SAT).toInt())
    fun loadStillStopParams(context: Context) = io.github.vipemee.hopmap.location.StillStop.Params(MvSettings.flag(context, MvSettings.STILL_STOP), MvSettings.flag(context, MvSettings.STILL_FIRST_CYCLE))
    fun loadNoFixIntervalMs(context: Context): Long = MvSettings.ms(context, MvSettings.NOFIX_INTERVAL)
    /** Since when there is no GPS signal (0 = there is). */
    fun loadNoGpsSince(context: Context): Long { val a = loadNoFix(context); return if (loadNoFixCycles(context) in 1..a[0].toInt()) a[1] else 0L }
    /**
     * OC7: "in a vehicle" and no position of any kind for a long time: since when (0 = not so). Only what is shown and sent changes ("no GPS
     * signal since", state unknown). The movement state is left alone: no stop, no parking and no "still since" is invented, and the ride goes
     * on with the first position.
     */
    fun loadVehicleLostSince(context: Context, nowMs: Long): Long = io.github.vipemee.hopmap.sync.StatusReport.vehicleLostSince(
        loadMovementClass(context),
        maxOf(loadLastFixSensorMs(context), loadOwnLastPosition(context)?.let { io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(it) } ?: 0L),
        nowMs, (MvSettings.get(context, MvSettings.VEHICLE_LOST_MIN) * 60_000f).toLong(),
    )
    /** MV5: the minute (epoch minutes) of the last history batch and the next free suffix of that minute. */
    fun loadHistNameHint(context: Context): LongArray = longArrayOf(getLongPref(context, "hist_name_minute", 0L), getLongPref(context, "hist_name_next", 0L))
    fun saveHistNameHint(context: Context, minute: Long, next: Long) {
        try { prefs(context).edit().putLong("hist_name_minute", minute).putLong("hist_name_next", next).apply() } catch (e: Exception) { Log.e(TAG, "hist name hint", e) }
    }
    fun peekGapReason(context: Context): String? = try { prefs(context).getString("pending_gap_reason", null) } catch (e: Exception) { null }

    /** GW4: [io.github.vipemee.hopmap.location.NonGpsRide.Kept], encrypted (it holds a position); null = nothing. Written only when it changes. */
    fun loadNonGpsRide(context: Context): String? = try { prefs(context).getString("nongps_ride", null) } catch (e: Exception) { null }
    fun saveNonGpsRide(context: Context, json: String?) {
        try {
            if (json == loadNonGpsRide(context)) return
            prefs(context).edit().apply { if (json == null) remove("nongps_ride") else putString("nongps_ride", json) }.apply()
        } catch (e: Exception) { Log.e(TAG, "non-GPS ride", e) }
    }

    /** MV3: the pending parking detection (see days/ParkingTrigger): since when, runs so far, last run. */
    fun loadParkingPending(context: Context): LongArray = longArrayOf(getLongPref(context, "parking_pending_since", 0L), getLongPref(context, "parking_pending_runs", 0L), getLongPref(context, "parking_pending_last", 0L))
    fun saveParkingPending(context: Context, since: Long, runs: Long, last: Long) {
        try { prefs(context).edit().putLong("parking_pending_since", since).putLong("parking_pending_runs", runs).putLong("parking_pending_last", last).apply() } catch (e: Exception) { Log.e(TAG, "parking pending", e) }
    }

    /** CR-B14: clears the pending gap reason; called only when the point that carries it was accepted. */
    fun clearGapReason(context: Context) = savePendingGapReason(context, null)

    /** Reads and clears the pending gap reason. */
    fun takeGapReason(context: Context): String? = try {
        val r = prefs(context).getString("pending_gap_reason", null)
        if (r != null) prefs(context).edit().remove("pending_gap_reason").apply()
        r
    } catch (e: Exception) { null }

    /** Declared quiet period last logged ("stopped 15-30 min"): the event is written again only when it changes. */
    fun loadQuietDeclared(context: Context): String = try { prefs(context).getString("quiet_declared", "") ?: "" } catch (e: Exception) { "" }
    fun saveQuietDeclared(context: Context, v: String) {
        try { prefs(context).edit().putString("quiet_declared", v).apply() } catch (e: Exception) { Log.e(TAG, "quiet", e) }
    }

    /** hopmap.log size cap before rotation to hopmap.log.old. */
    fun loadLogMaxBytes(context: Context): Long = getLongPref(context, KEY_LOG_MAX_BYTES, 2_097_152L)

    /** F1-1: max characters of one diagnostic log line (the rest becomes "[+N chars]"). */
    fun loadLogBlockMaxChars(context: Context): Int = getLongPref(context, "log_block_max_chars", 4000L).toInt()
    fun loadLogLineMaxChars(context: Context): Int = getLongPref(context, "log_line_max_chars", 400L).toInt()

    /** F1-2: number of log lines included in the export. */
    fun loadExportLogLines(context: Context): Int = getLongPref(context, "export_log_lines", 10000L).toInt()

    /** F1-3: interval (ms) between two writes of the usage counters to the log. */
    fun loadCycleRingLines(context: Context): Int = MvSettings.get(context, MvSettings.RING_LINES).toInt()
    fun loadLogThrottleMs(context: Context): Long = MvSettings.ms(context, MvSettings.LOG_THROTTLE)
    fun loadStatsIntervalMs(context: Context): Long = getLongPref(context, "stats_interval_ms", 3_600_000L)

    /** A4-10: "Reset" of the reference values (Debug): back to the built-in defaults. The basic and Advanced settings are kept. */
    fun resetAdvancedSettings(context: Context) {
        try {
            val e = prefs(context).edit()
            for (k in listOf(
                KEY_DAV_HTTP_TIMEOUT_MS, KEY_FUSED_INTERVAL_MS, KEY_GOOD_ACCURACY_M,
                KEY_LOCATION_MAX_WAIT_MS, KEY_LOCATION_TIMEOUT_S, KEY_LOGIN_EXTRA_HOSTS, KEY_LOGIN_POLL_INTERVAL_MS,
                KEY_LOGIN_POLL_MAX_ATTEMPTS, KEY_MAP_POLL_MS, KEY_MAX_ACCURACY_M, KEY_MAX_SPEED_MPS,
                KEY_DOWNGRADE_AFTER_MS, KEY_UPGRADE_CONFIRM_MS, KEY_MURENA_HTTP_TIMEOUT_MS, "pad_bucket_position",
                "pad_bucket_trace", "passive_max_accuracy_m", "passive_max_age_ms", KEY_SPEED_MAX_AGE_MS,
                KEY_STILL_AFTER_MS, KEY_STILL_THRESHOLD_MPS2, KEY_TRACE_MIN_WIDTH_M, "vehicle_gps_interval_ms",
                "vehicle_gps_min_distance_m", KEY_VEHICLE_SPEED_MPS, KEY_WALKING_SPEED_MPS, "next_upload_slot_ts",
                "non_gps_max_speed_mps", "gps_guard_ms", "stale_repeat_ms", "duplicate_window_ms", "duplicate_dist_m",
                "out_of_order_tolerance_ms", "vehicle_hold_ms", "vehicle_evidence_max_acc_m", "vehicle_evidence_gps_only", "vehicle_confirm_fixes", "vehicle_confirm_window_ms", "vehicle_hold_override_ms", "vehicle_implied_min_span_ms", "group_vehicle_upload_interval_ms", "night_after_ms", "night_interval_ms",
                "status_heartbeat_ms",
                "purge_interval_ms", "upload_backoff_min", "upload_queue_max", "net_backoff_min", "motion_cooldown_ms", "days_upload_min_interval_ms", "viewer_base_interval_ms", "gnss_steady_interval_ms", "gnss_steady_window", "gnss_steady_band_mps",
                "gnss_steady_bearing_deg", "gnss_stationary_speed_mps", "gnss_stationary_stop_ms",
                "trace_thin_min_dist_m", "trace_thin_turn_deg", "trace_thin_min_segment_m", "trace_thin_max_hold_ms", "trace_simplify_m", "trace_max_points", "trace_detail_zoom", "trace_detail_max_points", "raw_retention_days", "raw_max_accuracy_m", "export_simplify_m", "export_keep_gap_ms",
                "implied_good_acc_m", "implied_window", "implied_gap_ms", "implied_gap_max_ms", "implied_min_pairs",
                "day_stay_min_s", "day_stay_radius_m", "day_trip_min_dist_m", "day_hard_gap_s", "day_moving_min_kmh",
                "day_unlabeled_moving_kmh", "day_mode_min_s", "day_finalize_after_h", "day_slow_trip_kmh", "day_split_gap_s",
                "guess_walk_max_kmh", "guess_run_max_kmh", "guess_foot_max_kmh", "guess_bike_max_kmh", "guess_vehicle_fast_kmh",
                "guess_steps_foot", "guess_steps_none", "guess_steps_run", "guess_steps_min_s", "guess_min_moving_s", "guess_bike_nosteps_kmh", "guess_spike_kmh", "guess_spike_leg_m", "guess_spike_leg_min_kmh", "guess_spike_return", "guess_steps_unknown_penalty", "guess_steps_span_s",
                "stats_fast_percentile", "stats_slow_percentile", "progress_show_after_ms",
                "parking_walk_within_s", "parking_min_drive_s", "parking_min_drive_m", "parking_rest_kmh", "parking_keep", "parking_lookback_min", "parking_min_median_kmh", "return_advance_m", "return_simplify_m", "return_fix_interval_ms", "return_off_path_m", "return_max_waypoints", "return_lookahead",
            )) e.remove(k)
            for (s in io.github.vipemee.hopmap.auth.MvSettings.ALL) e.remove(s.key)
            e.commit()
            clearPhaseLabels(context) // PH-3: the label memory goes with the trace
        } catch (ex: Exception) {
            Log.e(TAG, "Failed to reset the advanced settings", ex)
        }
    }

    /** A2-3: keep the GNSS on continuously while in a vehicle. */
    fun loadVehicleContinuousGps(context: Context): Boolean =
        try { prefs(context).getBoolean("vehicle_continuous_gps", true) } catch (e: Exception) { true }

    fun saveVehicleContinuousGps(context: Context, on: Boolean) {
        try { prefs(context).edit().putBoolean("vehicle_continuous_gps", on).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store vehicle GPS mode", e) }
    }

    /** A2-3: interval (ms) and minimum distance (m) of the continuous vehicle GNSS request. */
    fun loadVehicleGpsIntervalMs(context: Context): Long = getLongPref(context, "vehicle_gps_interval_ms", 5_000L)

    fun saveVehicleGpsIntervalMs(context: Context, ms: Long) = putLongPref(context, "vehicle_gps_interval_ms", ms)

    fun loadVehicleGpsMinDistanceM(context: Context): Float = getFloatPref(context, "vehicle_gps_min_distance_m", 0f) // F7: time only (5 s), was 20 m: a crawl in a jam gave fixes 35-70 s apart

    fun saveVehicleGpsMinDistanceM(context: Context, m: Float) {
        try { prefs(context).edit().putFloat("vehicle_gps_min_distance_m", m).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store vehicle GPS distance", e) }
    }

    /** F3-2: duty-cycle of the vehicle GNSS request (all values are settings, see GnssDutyCycle). */
    fun loadGnssDutyParams(context: Context) = io.github.vipemee.hopmap.location.GnssDutyCycle.Params(
        relaxEnabled = getBoolPref(context, "gnss_relax_enabled", true),
        steadyMs = getLongPref(context, "gnss_steady_interval_ms", 10_000L),
        window = getLongPref(context, "gnss_steady_window", 6L).toInt(),
        steadyBandMps = getFloatPref(context, "gnss_steady_band_mps", 1.5f),
        steadyBearingDeg = getFloatPref(context, "gnss_steady_bearing_deg", 10f),
        stationarySpeedMps = getFloatPref(context, "gnss_stationary_speed_mps", 0.8f),
        stationaryStopMs = getLongPref(context, "gnss_stationary_stop_ms", 60_000L),
        fastSpeedMps = MvSettings.get(context, MvSettings.GNSS_FAST_SPEED),
        stationGraceMs = MvSettings.ms(context, MvSettings.GNSS_STATION_GRACE),
    )
    fun saveGnssRelaxEnabled(context: Context, on: Boolean) { try { prefs(context).edit().putBoolean("gnss_relax_enabled", on).apply() } catch (e: Exception) { Log.e(TAG, "gnss relax", e) } }
    fun saveGnssSteadyIntervalMs(context: Context, ms: Long) = putLongPref(context, "gnss_steady_interval_ms", ms)
    fun saveGnssStationaryStopMs(context: Context, ms: Long) = putLongPref(context, "gnss_stationary_stop_ms", ms)
    fun saveGnssSteadyBandMps(context: Context, v: Float) { try { prefs(context).edit().putFloat("gnss_steady_band_mps", v).apply() } catch (e: Exception) { Log.e(TAG, "gnss band", e) } }
    fun saveGnssSteadyBearingDeg(context: Context, v: Float) { try { prefs(context).edit().putFloat("gnss_steady_bearing_deg", v).apply() } catch (e: Exception) { Log.e(TAG, "gnss bearing", e) } }

    /** A2-4: a fix another app got at most this long ago (ms) is reused instead of starting the GPS. */
    fun loadPassiveMaxAgeMs(context: Context): Long = getLongPref(context, "passive_max_age_ms", 120_000L)

    fun savePassiveMaxAgeMs(context: Context, ms: Long) = putLongPref(context, "passive_max_age_ms", ms)

    /** A2-4: ... and only if its accuracy is at most this (metres). */
    fun loadPassiveMaxAccuracyM(context: Context): Float = getFloatPref(context, "passive_max_accuracy_m", 30f)

    fun savePassiveMaxAccuracyM(context: Context, m: Float) {
        try { prefs(context).edit().putFloat("passive_max_accuracy_m", m).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store passive accuracy", e) }
    }

    /** Sensor time of the last fix HopMap used, so a borrowed fix is never our own old one again. */
    fun loadLastFixSensorMs(context: Context): Long = getLongPref(context, "last_fix_sensor_ms", 0L)

    fun saveLastFixSensorMs(context: Context, ms: Long) = putLongPref(context, "last_fix_sensor_ms", ms)

    /** A1-12: encrypted position payloads are padded to a multiple of this many bytes (0 = off). */
    fun loadPadBucketPosition(context: Context): Int = getLongPref(context, "pad_bucket_position", 1024L).toInt()

    /** A1-12: the sealed daily trace file is padded to a multiple of this many bytes (0 = off). */
    fun loadPadBucketTrace(context: Context): Int = getLongPref(context, "pad_bucket_trace", 16_384L).toInt()

    /** Gap detection: a recording gap is logged when last point age > factor × expected interval. */
    fun loadGapDetectFactor(context: Context): Float = getFloatPref(context, KEY_GAP_DETECT_FACTOR, 2.0f)

    /** Time budget (ms) after which the sync alarm broadcast is finished (goAsync) even if the cycle is still running. */
    fun loadReceiverWorkTimeoutMs(context: Context): Long =
        getLongPref(context, KEY_RECEIVER_WORK_TIMEOUT_MS, 25_000L)

    /** Accepted clock difference (ms) between the phone and the desktop app when checking a pairing QR expiry. */
    fun loadPairingClockSkewMs(context: Context): Long = getLongPref(context, KEY_PAIRING_CLOCK_SKEW_MS, 120_000L)

    /** Main-thread block duration (ms) above which the watchdog logs the main stack. */
    fun loadWatchdogBlockMs(context: Context): Long = getLongPref(context, KEY_WATCHDOG_BLOCK_MS, 5_000L)

    /**
     * Alarm type of the background sync wake-up. true = setAlarmClock (always delivered in Doze,
     * but shows an alarm icon and breaks Doze — kept as default because setAndAllowWhileIdle alone
     * was observed deferred > 1 h on /e/OS); false = setAndAllowWhileIdle only (battery-friendlier,
     * may be deferred by deep Doze).
     */
    fun loadUseAlarmClock(context: Context): Boolean = getBoolPref(context, KEY_USE_ALARM_CLOCK, true)
    fun saveUseAlarmClock(context: Context, v: Boolean) {
        try { prefs(context).edit().putBoolean(KEY_USE_ALARM_CLOCK, v).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store $KEY_USE_ALARM_CLOCK", e) }
    }

    /** Baseline of the hardware step counter at the last read (-1 = never read). */
    fun saveLastStepCount(context: Context, count: Long) = putLongPref(context, KEY_LAST_STEP_COUNT, count)
    fun loadLastStepCount(context: Context): Long = getLongPref(context, KEY_LAST_STEP_COUNT, -1L)

    /** D2: when the step counter was last read (epoch ms, 0 = never), to split a read across midnight. */
    fun saveLastStepMs(context: Context, ms: Long) = putLongPref(context, "last_step_ms", ms)
    fun loadLastStepMs(context: Context): Long = getLongPref(context, "last_step_ms", 0L)

    /** F1: when a step read last gave a non-zero count (epoch ms, 0 = never): the proof that the counter is alive, see StepEvidence. */
    fun saveLastStepNonZeroMs(context: Context, ms: Long) = putLongPref(context, "last_step_nonzero_ms", ms)
    fun loadLastStepNonZeroMs(context: Context): Long = getLongPref(context, "last_step_nonzero_ms", 0L)

    /**
     * D2-3: the owner has answered the steps question once ("No thanks" in our explanation, or any answer of the
     * system dialog). The one-line row of the Days screen then disappears for good; the Settings row stays and
     * a tap on it always asks again. Never set by itself, never asked at first launch.
     */
    fun saveStepsPromptDone(context: Context, v: Boolean) {
        try { prefs(context).edit().putBoolean("steps_prompt_done", v).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store steps_prompt_done", e) }
    }
    fun loadStepsPromptDone(context: Context): Boolean = getBoolPref(context, "steps_prompt_done", false)

    /** U4-2: show today's steps on the map (default on; the chip still needs the permission and a count above 0). */
    fun loadShowStepsChip(context: Context): Boolean = getBoolPref(context, "show_steps_chip", true)
    fun saveShowStepsChip(context: Context, v: Boolean) = putBoolPref(context, "show_steps_chip", v)

    /**
     * D2: adds daily steps (local date -> steps) to the encrypted day table. Always the REAL store: the
     * benchmark store of the debug build never receives step counts.
     */
    fun addDaySteps(context: Context, perDate: Map<String, Long>) {
        try {
            val s = store(context)
            for ((date, n) in perDate) s.addSteps(java.time.LocalDate.parse(date).toEpochDay(), n)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store daily steps", e)
        }
    }

    /**
     * D1: the store the Days screens read: the real one, or in a DEBUG build the synthetic benchmark store
     * when the bench switch is on (the switch is never set in a release build, see TraceBench).
     */
    fun daysStore(context: Context): io.github.vipemee.hopmap.store.TraceStore =
        if (io.github.vipemee.hopmap.trace.TraceBench.useBench) io.github.vipemee.hopmap.store.TraceStore.bench(context) else store(context)

    /** D5: the real store (never the synthetic benchmark store) holds the parking record. */
    fun parkingStore(context: Context): io.github.vipemee.hopmap.store.TraceStore = store(context)

    /** D8: the reference values of the way back (settings, Advanced; defaults in ReturnParams). */
    fun loadReturnParams(context: Context): io.github.vipemee.hopmap.days.ReturnParams {
        val d = io.github.vipemee.hopmap.days.ReturnParams()
        return io.github.vipemee.hopmap.days.ReturnParams(
            advanceM = getFloatPref(context, "return_advance_m", d.advanceM.toFloat()).toDouble(),
            simplifyM = getFloatPref(context, "return_simplify_m", d.simplifyM.toFloat()).toDouble(),
            fixIntervalMs = getLongPref(context, "return_fix_interval_ms", d.fixIntervalMs).coerceAtLeast(1000L),
            offPathM = getFloatPref(context, "return_off_path_m", d.offPathM.toFloat()).toDouble(),
            maxWaypoints = getLongPref(context, "return_max_waypoints", d.maxWaypoints.toLong()).toInt().coerceIn(0, 20),
            lookahead = getLongPref(context, "return_lookahead", d.lookahead.toLong()).toInt().coerceAtLeast(0),
        )
    }
    fun saveReturnFloat(context: Context, key: String, v: Float) = putFloatPref(context, key, v)
    fun saveReturnLong(context: Context, key: String, v: Long) = putLongPref(context, key, v)

    /** D5-1: the reference values of the parking detection (settings, Advanced; defaults in ParkingParams). */
    fun loadParkingParams(context: Context): io.github.vipemee.hopmap.days.ParkingParams {
        val d = io.github.vipemee.hopmap.days.ParkingParams()
        return io.github.vipemee.hopmap.days.ParkingParams(
            walkWithinS = getLongPref(context, "parking_walk_within_s", d.walkWithinS),
            minDriveS = getLongPref(context, "parking_min_drive_s", d.minDriveS),
            minDriveM = getFloatPref(context, "parking_min_drive_m", d.minDriveM.toFloat()).toDouble(),
            restKmh = getFloatPref(context, "parking_rest_kmh", d.restKmh.toFloat()).toDouble(),
            hardGapS = getLongPref(context, "day_hard_gap_s", d.hardGapS),
            goodAccM = loadGoodAccuracyM(context).toDouble(),
            keep = getLongPref(context, "parking_keep", d.keep.toLong()).toInt().coerceAtLeast(1),
            lookbackMin = getLongPref(context, "parking_lookback_min", d.lookbackMin),
            minMedianKmh = getFloatPref(context, "parking_min_median_kmh", d.minMedianKmh.toFloat()).toDouble(),
            walkNearS = MvSettings.get(context, MvSettings.PARK_NEAR_S).toLong(),
            nearM = MvSettings.get(context, MvSettings.PARK_NEAR_M).toDouble(),
            denseGapS = MvSettings.get(context, MvSettings.PARK_SOFT_GAP).toLong(),
            stoppedConfirmS = MvSettings.get(context, MvSettings.PARK_STOPPED).toLong(),
            walkSteps = MvSettings.get(context, MvSettings.PARK_WALK_STEPS).toLong(),
            footMaxKmh = MvSettings.get(context, MvSettings.STEPS_EXIT_MAX_MPS) * 3.6,
            leaveM = MvSettings.get(context, MvSettings.PARK_LEAVE_M).toDouble(),
            leaveChecks = MvSettings.get(context, MvSettings.PARK_LEAVE_CHECKS).toInt().coerceAtLeast(1),
            driveLegM = MvSettings.get(context, MvSettings.PARK_DRIVE_LEG_M).toDouble(),
            driveStepsPer100m = MvSettings.get(context, MvSettings.PARK_DRIVE_STEPS).toDouble(),
        )
    }
    fun saveParkingMinMedianKmh(context: Context, v: Float) = putFloatPref(context, "parking_min_median_kmh", v)
    fun saveParkingWalkWithinS(context: Context, v: Long) = putLongPref(context, "parking_walk_within_s", v)
    fun saveParkingMinDriveS(context: Context, v: Long) = putLongPref(context, "parking_min_drive_s", v)
    fun saveParkingMinDriveM(context: Context, v: Float) = putFloatPref(context, "parking_min_drive_m", v)
    fun saveParkingRestKmh(context: Context, v: Float) = putFloatPref(context, "parking_rest_kmh", v)
    fun saveParkingKeep(context: Context, v: Long) = putLongPref(context, "parking_keep", v)
    fun saveParkingLookbackMin(context: Context, v: Long) = putLongPref(context, "parking_lookback_min", v)

    /** D5: time of the latest parking already recorded by the detection (a repeated detection is not written twice, and a forgotten one does not come back). */
    fun loadParkingLastAt(context: Context): Long = getLongPref(context, "parking_last_at", 0L)
    fun saveParkingLastAt(context: Context, v: Long) = putLongPref(context, "parking_last_at", v)
    /** D1-1: the reference values of the segmentation (settings, Advanced; defaults in DayParams). */
    fun loadDayParams(context: Context): io.github.vipemee.hopmap.days.DayParams {
        val d = io.github.vipemee.hopmap.days.DayParams()
        return io.github.vipemee.hopmap.days.DayParams(
            stayMinS = getLongPref(context, "day_stay_min_s", d.stayMinS),
            stayRadiusM = getFloatPref(context, "day_stay_radius_m", d.stayRadiusM.toFloat()).toDouble(),
            tripMinDistM = getFloatPref(context, "day_trip_min_dist_m", d.tripMinDistM.toFloat()).toDouble(),
            hardGapS = getLongPref(context, "day_hard_gap_s", d.hardGapS),
            movingMinKmh = getFloatPref(context, "day_moving_min_kmh", d.movingMinKmh.toFloat()).toDouble(),
            unlabeledMovingKmh = getFloatPref(context, "day_unlabeled_moving_kmh", d.unlabeledMovingKmh.toFloat()).toDouble(),
            slowTripKmh = getFloatPref(context, "day_slow_trip_kmh", d.slowTripKmh.toFloat()).toDouble(),
            splitGapS = getLongPref(context, "day_split_gap_s", d.splitGapS),
            modeMinS = getLongPref(context, "day_mode_min_s", d.modeMinS),
            finalizeAfterH = getLongPref(context, "day_finalize_after_h", d.finalizeAfterH),
            guess = loadGuessParams(context),
        )
    }
    /** D6-1: the thresholds of the activity guess (settings, Advanced; defaults in GuessParams). */
    fun loadGuessParams(context: Context): io.github.vipemee.hopmap.days.GuessParams {
        val d = io.github.vipemee.hopmap.days.GuessParams()
        fun f(key: String, def: Double) = getFloatPref(context, key, def.toFloat()).toDouble()
        return io.github.vipemee.hopmap.days.GuessParams(
            walkMaxKmh = f("guess_walk_max_kmh", d.walkMaxKmh),
            runMaxKmh = f("guess_run_max_kmh", d.runMaxKmh),
            footMaxKmh = f("guess_foot_max_kmh", d.footMaxKmh),
            bikeMaxKmh = f("guess_bike_max_kmh", d.bikeMaxKmh),
            vehicleFastKmh = f("guess_vehicle_fast_kmh", d.vehicleFastKmh),
            stepsFootPerS = f("guess_steps_foot", d.stepsFootPerS),
            stepsNonePerS = f("guess_steps_none", d.stepsNonePerS),
            stepsRunPerS = f("guess_steps_run", d.stepsRunPerS),
            stepsMinS = getLongPref(context, "guess_steps_min_s", d.stepsMinS),
            minMovingS = getLongPref(context, "guess_min_moving_s", d.minMovingS),
            bikeNoStepsMinKmh = f("guess_bike_nosteps_kmh", d.bikeNoStepsMinKmh),
            spikeKmh = f("guess_spike_kmh", d.spikeKmh),
            spikeLegM = f("guess_spike_leg_m", d.spikeLegM),
            spikeLegMinKmh = f("guess_spike_leg_min_kmh", d.spikeLegMinKmh),
            spikeReturn = f("guess_spike_return", d.spikeReturn),
            stepsUnknownPenalty = f("guess_steps_unknown_penalty", d.stepsUnknownPenalty),
            stepsSpanS = getLongPref(context, "guess_steps_span_s", d.stepsSpanS),
        )
    }
    fun saveGuessFloat(context: Context, key: String, v: Float) = putFloatPref(context, key, v)
    fun saveGuessLong(context: Context, key: String, v: Long) = putLongPref(context, key, v)
    /** D7: the percentiles (fast above 50, slow below 50) shown on the Stats screen (settings, defaults 95 and 5). */
    fun loadStatsFastPercentile(context: Context): Int = getLongPref(context, "stats_fast_percentile", 95L).toInt().coerceIn(51, 99)
    fun loadStatsSlowPercentile(context: Context): Int = getLongPref(context, "stats_slow_percentile", 5L).toInt().coerceIn(1, 49)
    fun saveStatsFastPercentile(context: Context, v: Long) = putLongPref(context, "stats_fast_percentile", v)
    fun saveStatsSlowPercentile(context: Context, v: Long) = putLongPref(context, "stats_slow_percentile", v)
    /** D9: a task slower than this (ms, setting, default 400) shows a progress message; faster ones show nothing. */
    fun loadProgressShowAfterMs(context: Context): Long = getLongPref(context, "progress_show_after_ms", 400L).coerceIn(0L, 10_000L)
    fun saveProgressShowAfterMs(context: Context, v: Long) = putLongPref(context, "progress_show_after_ms", v)
    fun saveDayStayMinS(context: Context, v: Long) = putLongPref(context, "day_stay_min_s", v)
    fun saveDayStayRadiusM(context: Context, v: Float) = putFloatPref(context, "day_stay_radius_m", v)
    fun saveDayTripMinDistM(context: Context, v: Float) = putFloatPref(context, "day_trip_min_dist_m", v)
    fun saveDayHardGapS(context: Context, v: Long) = putLongPref(context, "day_hard_gap_s", v)
    fun saveDayMovingMinKmh(context: Context, v: Float) = putFloatPref(context, "day_moving_min_kmh", v)
    fun saveDayUnlabeledMovingKmh(context: Context, v: Float) = putFloatPref(context, "day_unlabeled_moving_kmh", v)
    fun saveDaySlowTripKmh(context: Context, v: Float) = putFloatPref(context, "day_slow_trip_kmh", v)
    fun saveDaySplitGapS(context: Context, v: Long) = putLongPref(context, "day_split_gap_s", v)
    fun saveDayModeMinS(context: Context, v: Long) = putLongPref(context, "day_mode_min_s", v)
    fun saveDayFinalizeAfterH(context: Context, v: Long) = putLongPref(context, "day_finalize_after_h", v)

    /**
     * Desktop pairing v2: the viewer passphrase (base64url of P) the trace is sealed with for the
     * paired desktop app. Kept in this encrypted store only; null = not paired.
     */
    fun saveViewerPassphrase(context: Context, passphrase: String) {
        try { prefs(context).edit().putString(KEY_VIEWER_PASSPHRASE, passphrase).commit() }
        catch (e: Exception) { Log.e(TAG, "Failed to store the viewer passphrase", e) }
    }
    fun loadViewerPassphrase(context: Context): String? =
        try { prefs(context).getString(KEY_VIEWER_PASSPHRASE, null) } catch (e: Exception) { null }
    fun clearViewerPassphrase(context: Context) {
        try { prefs(context).edit().remove(KEY_VIEWER_PASSPHRASE).remove(KEY_VIEWER_SEAL).remove(KEY_VIEWER_RESEALED_AT).commit() }
        catch (e: Exception) { Log.e(TAG, "Failed to clear the viewer passphrase", e) }
    }

    // --- CR-X3: the seal of the files for the paired viewer (docs/SEAL-V2.md) ---

    private const val KEY_VIEWER_SEAL = "viewer_seal"

    private fun viewerSealState(context: Context, passphrase: String) =
        io.github.vipemee.hopmap.sync.ViewerSeal.stateFor(prefs(context).getString(KEY_VIEWER_SEAL, null), passphrase)

    /** On disk when it returns; throws when it is not, or when [passphrase] is no longer that of the pairing. */
    @Synchronized
    private fun changeViewerSeal(
        context: Context, passphrase: String, change: (io.github.vipemee.hopmap.sync.ViewerSeal.State) -> io.github.vipemee.hopmap.sync.ViewerSeal.State,
    ): io.github.vipemee.hopmap.sync.ViewerSeal.State {
        check(prefs(context).getString(KEY_VIEWER_PASSPHRASE, null) == passphrase) { "not the current pairing" }
        val before = viewerSealState(context, passphrase)
        val after = change(before)
        if (after !== before) check(prefs(context).edit().putString(KEY_VIEWER_SEAL, after.toJson()).commit()) { "viewer seal not stored" }
        return after
    }

    /** How to seal a file for the viewer that holds [passphrase], now. */
    fun viewerSeal(context: Context, passphrase: String): io.github.vipemee.hopmap.sync.ViewerSeal = io.github.vipemee.hopmap.sync.ViewerSeal(
        passphrase, getOrCreateMemberId(context), viewerSealState(context, passphrase).version,
    ) { changeViewerSeal(context, passphrase) { it.with(gen = io.github.vipemee.hopmap.sync.ViewerSeal.nextGen(it.gen, System.currentTimeMillis())) }.gen }

    /** The viewer of this pairing reads seal version [declared]. True when this switched the phone to version 2. */
    fun noteViewerReadsSeal(context: Context, passphrase: String, declared: Int): Boolean {
        var switched = false
        changeViewerSeal(context, passphrase) { s -> io.github.vipemee.hopmap.sync.ViewerSeal.declared(s, declared, passphrase).also { switched = it !== s } }
        return switched
    }

    fun saveViewerBaseSealed(context: Context, seal: io.github.vipemee.hopmap.sync.ViewerSeal) {
        changeViewerSeal(context, seal.passphrase) { if (it.baseVersion == seal.version) it else it.with(baseVersion = seal.version) }
    }

    /** The base on the server is still of an older version than the one the phone writes now. */
    fun viewerBaseSealOutdated(context: Context): Boolean {
        val s = viewerSealState(context, loadViewerPassphrase(context) ?: return false)
        return s.baseVersion < s.version
    }

    fun saveViewerResealedAt(context: Context, ts: Long) = putLongPref(context, KEY_VIEWER_RESEALED_AT, ts)
    /** PH-2: send the activity labels to the owner's own desktop viewer (setting, default on); off = no label and no file field is written. */
    fun loadPhasesUploadEnabled(context: Context): Boolean = getBoolPref(context, "phases_upload_enabled", true)
    fun savePhasesUploadEnabled(context: Context, on: Boolean) = putBoolPref(context, "phases_upload_enabled", on)
    /** PH-3 (3B): the labels each UTC day was last uploaded with (phone only, never uploaded); see phases.DayLabelStore. */
    fun loadPhaseLabelStore(context: Context): String? = getStringPrefOrNull(context, "phase_label_store")
    fun savePhaseLabelStore(context: Context, json: String) = putStringPrefValue(context, "phase_label_store", json)
    /** The last phase of the last labelled upload ("id|activity|endTs"), so a phase that goes on keeps its id in the next delta. */
    fun loadPhaseCursor(context: Context): String? = getStringPrefOrNull(context, "phase_cursor")
    fun savePhaseCursor(context: Context, v: String) = putStringPrefValue(context, "phase_cursor", v)
    /** The owner tapped "Re-analyse and share": the next base re-labels every day with the current refine_version. */
    fun loadPhasesRelabelRequested(context: Context): Boolean = getBoolPref(context, "phases_relabel_requested", false)
    fun savePhasesRelabelRequested(context: Context, v: Boolean) = putBoolPref(context, "phases_relabel_requested", v)
    /** "Delete all my trace" and unpair-with-wipe: the label memory goes with the trace. */
    fun clearPhaseLabels(context: Context) {
        try { prefs(context).edit().remove("phase_label_store").remove("phase_cursor").remove("phases_relabel_requested").apply() } catch (e: Exception) { Log.e(TAG, "Failed to clear phase labels", e) }
    }
    /** Owner-chosen device name (Settings); empty = use the default "Maker Model" (util.DeviceName). Stored locally only. */
    /** OF-B6: the name the owner wants on the map; empty = none, and then nothing is sent to a group. */
    fun loadOwnUsername(context: Context): String = getStringPrefOrNull(context, "own_username").orEmpty()
    fun saveOwnUsername(context: Context, v: String) = putStringPrefValue(context, "own_username", io.github.vipemee.hopmap.util.DeviceName.clean(v))

    /** OF-B8: the owner's own switch for the step counter; it also needs the Android permission. */
    fun loadStepsEnabled(context: Context): Boolean = getBoolPref(context, "steps_enabled", true)
    fun saveStepsEnabled(context: Context, v: Boolean) = putBoolPref(context, "steps_enabled", v)

    fun loadDeviceNameCustom(context: Context): String? = getStringPrefOrNull(context, "device_name_custom")
    fun saveDeviceNameCustom(context: Context, v: String) = putStringPrefValue(context, "device_name_custom", v)
    fun loadViewerResealedAt(context: Context): Long = getLongPref(context, KEY_VIEWER_RESEALED_AT, 0L)
    /** How often (ms) the desktop app's sealed copy is refreshed while paired (setting, default 1 h). */
    fun loadViewerResealIntervalMs(context: Context): Long = getLongPref(context, KEY_VIEWER_RESEAL_INTERVAL_MS, 3_600_000L)

    /** Max accepted validity (s) of a pairing QR code (setting, default 10 min). */
    fun loadPairingMaxTtlSec(context: Context): Long = getLongPref(context, KEY_PAIRING_MAX_TTL_SEC, 600L)

    private fun getStringPrefOrNull(context: Context, key: String): String? =
        try { prefs(context).getString(key, null) } catch (e: Exception) { null }

    private fun putStringPrefValue(context: Context, key: String, v: String) {
        try { prefs(context).edit().putString(key, v).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store $key", e) }
    }

    private fun getLongPref(context: Context, key: String, def: Long): Long =
        try { prefs(context).getLong(key, def) } catch (e: Exception) { def }

    private fun putLongPref(context: Context, key: String, v: Long) {
        try { prefs(context).edit().putLong(key, v).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store $key", e) }
    }

    fun loadAdvFloat(context: Context, key: String, def: Float): Float = getFloatPref(context, key, def)
    /** CR-S1: how long a shared export file (plaintext backup, GPX) stays in cache/exports. */
    fun loadExportKeepMs(context: Context): Long = MvSettings.ms(context, MvSettings.EXPORT_KEEP_S)
    fun saveAdvFloat(context: Context, key: String, v: Float) = putFloatPref(context, key, v)

    private fun getFloatPref(context: Context, key: String, def: Float): Float =
        try { prefs(context).getFloat(key, def) } catch (e: Exception) { def }

    private fun putFloatPref(context: Context, key: String, v: Float) {
        try { prefs(context).edit().putFloat(key, v).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store $key", e) }
    }

    private fun getBoolPref(context: Context, key: String, def: Boolean): Boolean =
        try { prefs(context).getBoolean(key, def) } catch (e: Exception) { def }

    private fun putBoolPref(context: Context, key: String, v: Boolean) {
        try { prefs(context).edit().putBoolean(key, v).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store $key", e) }
    }

    // ---- FX-D: optional upload of the day summaries and of the parking record (docs/DAYS.md section 9), both OFF by default.
    fun loadDaysUploadEnabled(context: Context): Boolean = getBoolPref(context, "days_upload_enabled", false)
    fun saveDaysUploadEnabled(context: Context, on: Boolean) { putBoolPref(context, "days_upload_enabled", on); putBoolPref(context, "days_upload_dirty", true) }
    fun loadParkingUploadEnabled(context: Context): Boolean = getBoolPref(context, "parking_upload_enabled", false)
    fun saveParkingUploadEnabled(context: Context, on: Boolean) { putBoolPref(context, "parking_upload_enabled", on); putBoolPref(context, "days_upload_dirty", true) }
    /** A month file is written at most this often (ms, Advanced setting, default 60 minutes). */
    fun loadDaysUploadMinIntervalMs(context: Context): Long = getLongPref(context, "days_upload_min_interval_ms", 3_600_000L)
    fun saveDaysUploadMinIntervalMs(context: Context, ms: Long) = putLongPref(context, "days_upload_min_interval_ms", ms.coerceAtLeast(60_000L))
    /** Something may have changed (a day rebuilt, the parking record, a switch): the next slot looks. */
    fun loadDaysUploadDirty(context: Context): Boolean = getBoolPref(context, "days_upload_dirty", false)
    fun saveDaysUploadDirty(context: Context, on: Boolean) = putBoolPref(context, "days_upload_dirty", on)
    fun loadDaysUploadState(context: Context): String? = try { prefs(context).getString("days_upload_state", null) } catch (e: Exception) { null }
    fun saveDaysUploadState(context: Context, json: String) { try { prefs(context).edit().putString("days_upload_state", json).apply() } catch (e: Exception) { Log.e(TAG, "days upload state", e) } }
    fun loadDaysUploadRefreshedAt(context: Context): Long = getLongPref(context, "days_upload_refreshed_at", 0L)
    fun saveDaysUploadRefreshedAt(context: Context, ms: Long) = putLongPref(context, "days_upload_refreshed_at", ms)

    /** Max time (s) to wait for a location fix before falling back to the last known one. */
    fun saveLocationTimeoutS(context: Context, v: Long) = putLongPref(context, KEY_LOCATION_TIMEOUT_S, v)
    fun loadLocationTimeoutS(context: Context): Long = getLongPref(context, KEY_LOCATION_TIMEOUT_S, 15L)

    /** Max wait (ms) for a refined fix — a ceiling, not a fixed wait. */
    fun saveLocationMaxWaitMs(context: Context, v: Long) = putLongPref(context, KEY_LOCATION_MAX_WAIT_MS, v)
    fun loadLocationMaxWaitMs(context: Context): Long = getLongPref(context, KEY_LOCATION_MAX_WAIT_MS, 5_000L)

    /** Accuracy (m) below which a "complete" fix (speed+bearing) is accepted immediately. */
    fun saveGoodAccuracyM(context: Context, v: Float) = putFloatPref(context, KEY_GOOD_ACCURACY_M, v)
    fun loadGoodAccuracyM(context: Context): Float = getFloatPref(context, KEY_GOOD_ACCURACY_M, 20f)

    /** Fused provider request interval (ms). */
    fun saveFusedIntervalMs(context: Context, v: Long) = putLongPref(context, KEY_FUSED_INTERVAL_MS, v)
    fun loadFusedIntervalMs(context: Context): Long = getLongPref(context, KEY_FUSED_INTERVAL_MS, 5_000L)

    /** Fused provider min update interval (ms). */
    fun saveFusedMinIntervalMs(context: Context, v: Long) = putLongPref(context, KEY_FUSED_MIN_INTERVAL_MS, v)
    fun loadFusedMinIntervalMs(context: Context): Long = getLongPref(context, KEY_FUSED_MIN_INTERVAL_MS, 2_000L)

    /** Fixes with a declared accuracy worse than this (m) are rejected as artefacts. */
    fun saveMaxAccuracyM(context: Context, v: Float) = putFloatPref(context, KEY_MAX_ACCURACY_M, v)
    fun loadMaxAccuracyM(context: Context): Float = getFloatPref(context, KEY_MAX_ACCURACY_M, 100f)

    /** Implied speed (m/s) above which a jump between two fixes is a teleport artefact. */
    fun saveMaxSpeedMps(context: Context, v: Float) = putFloatPref(context, KEY_MAX_SPEED_MPS, v)
    fun loadMaxSpeedMps(context: Context): Float = getFloatPref(context, KEY_MAX_SPEED_MPS, 40f)
    fun loadMaxGpsSpeedMps(context: Context): Float = MvSettings.get(context, MvSettings.MAX_GPS_SPEED)
    fun loadMaxGpsSpeedAccM(context: Context): Float = MvSettings.get(context, MvSettings.MAX_GPS_SPEED_ACC)

    /** Extra margin (m) added to the accuracy circles in the stationary-jump check. */
    fun saveStationaryMarginM(context: Context, v: Float) = putFloatPref(context, KEY_STATIONARY_MARGIN_M, v)
    fun loadStationaryMarginM(context: Context): Float = getFloatPref(context, KEY_STATIONARY_MARGIN_M, 10f)

    /** Accelerometer deviation (m/s²) beyond sensor noise that counts as motion. */
    fun saveStillThresholdMps2(context: Context, v: Float) = putFloatPref(context, KEY_STILL_THRESHOLD_MPS2, v)
    fun loadStillThresholdMps2(context: Context): Float = getFloatPref(context, KEY_STILL_THRESHOLD_MPS2, 0.4f)

    /** Time (ms) without motion after which the device is considered "stopped". */
    fun saveStillAfterMs(context: Context, v: Long) = putLongPref(context, KEY_STILL_AFTER_MS, v)
    fun loadStillAfterMs(context: Context): Long = getLongPref(context, KEY_STILL_AFTER_MS, 90_000L)

    /** GPS speed (m/s) at/above which the device is considered in a vehicle. */
    fun saveVehicleSpeedMps(context: Context, v: Float) = putFloatPref(context, KEY_VEHICLE_SPEED_MPS, v)
    fun loadVehicleSpeedMps(context: Context): Float = getFloatPref(context, KEY_VEHICLE_SPEED_MPS, 4.0f) // B2-3: 4 m/s (14.4 km/h), a brisk jog or a GPS jump stays below

    /** GPS speed (m/s) at/above which the device is considered walking. */
    fun saveWalkingSpeedMps(context: Context, v: Float) = putFloatPref(context, KEY_WALKING_SPEED_MPS, v)
    fun loadWalkingSpeedMps(context: Context): Float = getFloatPref(context, KEY_WALKING_SPEED_MPS, 0.5f)

    /** Map refresh interval (ms) while the app is open. */
    fun saveMapPollMs(context: Context, v: Long) = putLongPref(context, KEY_MAP_POLL_MS, v)
    fun loadMapPollMs(context: Context): Long = getLongPref(context, KEY_MAP_POLL_MS, 20_000L)

    /** Minimum visible width (m) in trace mode. */
    fun saveTraceMinWidthM(context: Context, v: Float) = putFloatPref(context, KEY_TRACE_MIN_WIDTH_M, v)
    fun loadTraceMinWidthM(context: Context): Float = getFloatPref(context, KEY_TRACE_MIN_WIDTH_M, 150f)

    // --- Movement state machine (shared by the foreground loop and the daemon) ---

    /** [fixes]: the usable fixes of this cycle, in time order (R2: a phone that is somewhere else was not still). */
    fun saveMovementClass(
        context: Context, state: String, candidate: String?, candidateSinceMs: Long,
        fixes: List<io.github.vipemee.hopmap.location.StillSince.Fix> = emptyList(),
    ) {
        io.github.vipemee.hopmap.util.UsageStats.global.movementState(state)
        try {
            // F9-6: remember since when the phone has been "stopped" (night mode). Read BEFORE the write.
            val previous = prefs(context).getString(KEY_MOVEMENT_CLASS, null)
            val now = System.currentTimeMillis()
            val p = loadStillSinceParams(context)
            val before = loadStillState(context)
            val stopped = state == "stopped"
            var still = if (previous == "stopped") before else io.github.vipemee.hopmap.location.StillSince.State()
            if (fixes.isEmpty()) still = io.github.vipemee.hopmap.location.StillSince.next(still, stopped, null, now, p)
            for (f in fixes) still = io.github.vipemee.hopmap.location.StillSince.next(still, stopped, f, now, p)
            if (still != before) {
                prefs(context).edit().putLong("still_since_ms", still.sinceMs).putString("still_state", io.github.vipemee.hopmap.location.StillSince.encode(still)).apply()
                if (stopped && previous == "stopped" && before.sinceMs > 0L && still.sinceMs > before.sinceMs)
                    io.github.vipemee.hopmap.util.LogFile.log("StillSince", "the phone is at another place: still time restarted, ${(still.sinceMs - before.sinceMs) / 60_000} min later than before")
            }
            io.github.vipemee.hopmap.location.AfterTripWatch.noteStateChange(context, previous, state) // AT1
            prefs(context).edit()
                .putString(KEY_MOVEMENT_CLASS, state)
                .putString(KEY_MOVEMENT_CANDIDATE, candidate ?: "")
                .putLong(KEY_MOVEMENT_CANDIDATE_SINCE, candidateSinceMs)
                .apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store movement class", e)
        }
    }

    fun loadMovementClass(context: Context): String =
        try { prefs(context).getString(KEY_MOVEMENT_CLASS, null) ?: "walking" } catch (e: Exception) { "walking" }

    fun loadMovementCandidate(context: Context): String? =
        try {
            val c = prefs(context).getString(KEY_MOVEMENT_CANDIDATE, "") ?: ""
            c.ifEmpty { null }
        } catch (e: Exception) { null }

    fun loadMovementCandidateSince(context: Context): Long = getLongPref(context, KEY_MOVEMENT_CANDIDATE_SINCE, 0L)

    /** How long a higher movement state must be observed before switching up (fast upgrade). */
    fun saveMovementUpgradeConfirmMs(context: Context, v: Long) = putLongPref(context, KEY_UPGRADE_CONFIRM_MS, v)
    fun loadMovementUpgradeConfirmMs(context: Context): Long = getLongPref(context, KEY_UPGRADE_CONFIRM_MS, 60_000L)

    /** How long a lower movement state must be observed before switching down (slow downgrade). */
    fun saveMovementDowngradeAfterMs(context: Context, v: Long) = putLongPref(context, KEY_DOWNGRADE_AFTER_MS, v)
    fun loadMovementDowngradeAfterMs(context: Context): Long = getLongPref(context, KEY_DOWNGRADE_AFTER_MS, 300_000L)

    // --- F2 / F8: acceptance rule settings (location/PositionAcceptance) ---

    /** A non-GPS fix implying more than this speed (m/s) is rejected when the state is not vehicle. */
    fun saveNonGpsMaxSpeedMps(context: Context, v: Float) = putFloatPref(context, "non_gps_max_speed_mps", v)
    fun loadNonGpsMaxSpeedMps(context: Context): Float = getFloatPref(context, "non_gps_max_speed_mps", 10f)

    /** A non-GPS fix is refused when a GPS fix was seen less than this long before (ms, default 10 min). */
    fun saveGpsGuardMs(context: Context, v: Long) = putLongPref(context, "gps_guard_ms", v)
    fun loadGpsGuardMs(context: Context): Long = getLongPref(context, "gps_guard_ms", 600_000L)

    /** A non-GPS fix repeating earlier coordinates after this long (ms, default 2 min) is a stale cache. */
    fun saveStaleRepeatMs(context: Context, v: Long) = putLongPref(context, "stale_repeat_ms", v)
    fun loadStaleRepeatMs(context: Context): Long = getLongPref(context, "stale_repeat_ms", 120_000L)

    /** Two fixes at the same place closer in time than this (ms, default 2 s) are duplicates. */
    fun saveDuplicateWindowMs(context: Context, v: Long) = putLongPref(context, "duplicate_window_ms", v)
    fun loadDuplicateWindowMs(context: Context): Long = getLongPref(context, "duplicate_window_ms", 2_000L)

    /** "Same place" distance (m, default 1) for duplicates and repeated coordinates. */
    fun saveDuplicateDistM(context: Context, v: Float) = putFloatPref(context, "duplicate_dist_m", v)
    fun loadDuplicateDistM(context: Context): Float = getFloatPref(context, "duplicate_dist_m", 1f)

    /** A non-GPS fix older than the last accepted one by more than this (ms, default 5 s) is out of order. */
    fun saveOutOfOrderToleranceMs(context: Context, v: Long) = putLongPref(context, "out_of_order_tolerance_ms", v)
    fun loadOutOfOrderToleranceMs(context: Context): Long = getLongPref(context, "out_of_order_tolerance_ms", 5_000L)

    /** After the last vehicle-speed fix, a missing GPS speed keeps the vehicle state this long (ms, default 15 min). */
    fun saveVehicleHoldMs(context: Context, v: Long) = putLongPref(context, "vehicle_hold_ms", v)
    fun loadVehicleHoldMs(context: Context): Long = getLongPref(context, "vehicle_hold_ms", 900_000L)

    // --- B2-2 / B2-3: how much a vehicle-speed reading must prove (all Advanced settings, with Reset) ---

    fun loadVehicleGate(context: Context): io.github.vipemee.hopmap.location.VehicleGate = io.github.vipemee.hopmap.location.VehicleGate(
        maxAccM = getFloatPref(context, "vehicle_evidence_max_acc_m", 30f),
        gpsOnly = getLongPref(context, "vehicle_evidence_gps_only", 1L) != 0L,
        confirmFixes = getLongPref(context, "vehicle_confirm_fixes", 2L).toInt().coerceAtLeast(1),
        confirmWindowMs = getLongPref(context, "vehicle_confirm_window_ms", 180_000L),
        holdOverrideMs = getLongPref(context, "vehicle_hold_override_ms", 120_000L),
        impliedMinSpanMs = getLongPref(context, "vehicle_implied_min_span_ms", 15_000L),
        probation = MvSettings.flag(context, MvSettings.PROBATION),
        probationMaxAccM = MvSettings.get(context, MvSettings.PROBATION_ACC),
        probationDelayMs = MvSettings.ms(context, MvSettings.PROBATION_DELAY),
        probationMax = MvSettings.get(context, MvSettings.PROBATION_MAX).toInt().coerceIn(1, 3),
        twoChecksNow = MvSettings.flag(context, MvSettings.TWO_CHECKS),
        stepStaleMs = MvSettings.ms(context, MvSettings.STEP_STALE_S),
        noStepsMps = MvSettings.get(context, MvSettings.NO_STEPS_MPS),
        noStepsDispFactor = MvSettings.get(context, MvSettings.NO_STEPS_FACTOR),
        noStepsMinDtMs = MvSettings.ms(context, MvSettings.NO_STEPS_MIN_S),
        bikeSpeedMps = MvSettings.get(context, MvSettings.BIKE_SPEED),
        bikeMaxStepsPerS = MvSettings.get(context, MvSettings.BIKE_MAX_STEPS),
        farMaxAccM = MvSettings.get(context, MvSettings.FAR_ACC),
        farMinSpeedMps = MvSettings.get(context, MvSettings.FAR_SPEED),
        farDisplacementFactor = MvSettings.get(context, MvSettings.FAR_FACTOR),
        slowSpeedMps = MvSettings.get(context, MvSettings.SLOW_SPEED),
        slowFixes = MvSettings.get(context, MvSettings.SLOW_FIXES).toInt().coerceAtLeast(1),
        slowWindowMs = MvSettings.ms(context, MvSettings.SLOW_WINDOW),
        fastDowngradeMs = MvSettings.ms(context, MvSettings.FAST_DOWNGRADE),
        walkNeedsEvidence = MvSettings.flag(context, MvSettings.WALK_EVIDENCE),
        holdShortMs = MvSettings.ms(context, MvSettings.HOLD_SHORT_S),
        holdFastMps = MvSettings.get(context, MvSettings.HOLD_FAST_MPS),
        holdFastHits = MvSettings.get(context, MvSettings.HOLD_FAST_HITS).toInt().coerceAtLeast(1),
        lowSatMax = MvSettings.get(context, MvSettings.LOWSAT_MAX).toInt(),
        lowSatMs = MvSettings.ms(context, MvSettings.LOWSAT_S),
        slowImpliedMps = MvSettings.get(context, MvSettings.SLOW_IMPLIED_MPS),
        slowImpliedSpanMs = MvSettings.ms(context, MvSettings.SLOW_IMPLIED_SPAN_S),
        oneSlowDowngradeMs = MvSettings.ms(context, MvSettings.ONE_SLOW_DOWNGRADE_S),
        dispMinDtMs = MvSettings.ms(context, MvSettings.DISP_MIN_DT_S),
        dispFactor = MvSettings.get(context, MvSettings.DISP_FACTOR),
        dispMinMps = MvSettings.get(context, MvSettings.DISP_MIN_MPS),
        dispMaxAccM = MvSettings.get(context, MvSettings.DISP_MAX_ACC),
        walkStepsPerS = MvSettings.get(context, MvSettings.WALK_STEPS),
        confirmDistFactor = MvSettings.get(context, MvSettings.CONFIRM_BY_DISTANCE),
        walkProbation = MvSettings.flag(context, MvSettings.WALK_PROBATION),
        stepsExitPerS = MvSettings.get(context, MvSettings.STEPS_EXIT_PER_S),
        stepsExitFixes = MvSettings.get(context, MvSettings.STEPS_EXIT_FIXES).toInt().coerceAtLeast(1),
        stepsExitMinSteps = MvSettings.get(context, MvSettings.STEPS_EXIT_MIN).toInt(),
        stepsExitMaxMps = MvSettings.get(context, MvSettings.STEPS_EXIT_MAX_MPS),
        stepsExitMaxPerS = MvSettings.get(context, MvSettings.STEPS_EXIT_MAX_PER_S),
        stepsExitMaxGapMs = MvSettings.ms(context, MvSettings.STEPS_EXIT_GAP_S),
        zeroDispMinMps = MvSettings.get(context, MvSettings.ZERO_DISP_MIN),
        zeroDispMaxMps = MvSettings.get(context, MvSettings.ZERO_DISP_MAX),
    )
    fun saveVehicleEvidenceMaxAccM(context: Context, v: Float) = putFloatPref(context, "vehicle_evidence_max_acc_m", v)
    fun saveVehicleEvidenceGpsOnly(context: Context, v: Long) = putLongPref(context, "vehicle_evidence_gps_only", v)
    fun saveVehicleConfirmFixes(context: Context, v: Long) = putLongPref(context, "vehicle_confirm_fixes", v)
    fun saveVehicleConfirmWindowMs(context: Context, v: Long) = putLongPref(context, "vehicle_confirm_window_ms", v)
    fun saveVehicleHoldOverrideMs(context: Context, v: Long) = putLongPref(context, "vehicle_hold_override_ms", v)
    fun saveVehicleImpliedMinSpanMs(context: Context, v: Long) = putLongPref(context, "vehicle_implied_min_span_ms", v)

    /** The state kept between two evaluations besides class, candidate and hold time (B2-2, B2-3). */
    fun loadMovementAux(context: Context): LongArray = longArrayOf(
        getLongPref(context, "vehicle_hits", 0L), getLongPref(context, "vehicle_last_hit_at", 0L),
        getLongPref(context, "walk_evidence_since", 0L), getLongPref(context, "walk_evidence_at", 0L),
        getLongPref(context, "slow_hits", 0L), getLongPref(context, "slow_last_at", 0L),
        getLongPref(context, "fast_hits", 0L), getLongPref(context, "low_sat_since", 0L),
        getLongPref(context, "off_vehicle_since", 0L), getLongPref(context, "walk_since", 0L), getLongPref(context, "walk_last", 0L),
        getLongPref(context, "step_hits", 0L), getLongPref(context, "step_hit_steps", 0L), getLongPref(context, "step_hit_at", 0L),
        getLongPref(context, "step_partial", 0L), getLongPref(context, "step_partial_dt", 0L), getLongPref(context, "step_partial_at", 0L),
        getLongPref(context, "gps_hit_at", 0L),
    )
    /** The movement state machine as it was left by the last cycle (state, candidate, hold and evidence counters): one place for the service loop and the alarm daemon. */
    fun restoreMovementMachine(context: Context): io.github.vipemee.hopmap.location.MovementStateMachine =
        io.github.vipemee.hopmap.location.MovementStateMachine(
            state = io.github.vipemee.hopmap.location.MovementState.fromLabel(loadMovementClass(context)),
            candidate = loadMovementCandidate(context)?.let { io.github.vipemee.hopmap.location.MovementState.fromLabel(it) },
            candidateSinceMs = loadMovementCandidateSince(context),
            lastVehicleSpeedAtMs = loadLastVehicleSpeedAtMs(context),
        ).also { m ->
            loadMovementAux(context).let { a ->
                m.vehicleHits = a[0].toInt(); m.lastHitAtMs = a[1]; m.walkEvidenceSinceMs = a[2]; m.walkEvidenceAtMs = a[3]
                m.slowHits = a[4].toInt(); m.lastSlowAtMs = a[5]; m.fastHits = a[6].toInt(); m.lowSatSinceMs = a[7]
                m.offVehicleSinceMs = a[8]; m.walkSinceMs = a[9]; m.walkLastMs = a[10]
                m.stepHits = a[11].toInt(); m.stepHitSteps = a[12]; m.lastStepHitAtMs = a[13]
                m.partialSteps = a[14]; m.partialDtMs = a[15]; m.partialAtMs = a[16]
                m.lastGpsHitAtMs = a[17]
            }
        }
    fun saveMovementAux(context: Context, m: io.github.vipemee.hopmap.location.MovementStateMachine) {
        try {
            prefs(context).edit().putLong("vehicle_hits", m.vehicleHits.toLong()).putLong("vehicle_last_hit_at", m.lastHitAtMs)
                .putLong("walk_evidence_since", m.walkEvidenceSinceMs).putLong("walk_evidence_at", m.walkEvidenceAtMs).putLong("slow_hits", m.slowHits.toLong()).putLong("slow_last_at", m.lastSlowAtMs).putLong("fast_hits", m.fastHits.toLong()).putLong("low_sat_since", m.lowSatSinceMs)
                .putLong("off_vehicle_since", m.offVehicleSinceMs).putLong("walk_since", m.walkSinceMs).putLong("walk_last", m.walkLastMs)
                .putLong("step_hits", m.stepHits.toLong()).putLong("step_hit_steps", m.stepHitSteps).putLong("step_hit_at", m.lastStepHitAtMs)
                .putLong("step_partial", m.partialSteps).putLong("step_partial_dt", m.partialDtMs).putLong("step_partial_at", m.partialAtMs)
                .putLong("gps_hit_at", m.lastGpsHitAtMs).apply()
        } catch (e: Exception) { Log.e(TAG, "movement aux", e) }
    }

    /** VE3: the walks that began while the state still said "vehicle" (times only), kept as long as the trace ([retentionDays], 0 = no limit). */
    fun loadVehicleWalks(context: Context): List<io.github.vipemee.hopmap.location.VehicleWalk> =
        io.github.vipemee.hopmap.days.VehicleWalks.decode(getStringPrefOrNull(context, "vehicle_walks"))
    fun addVehicleWalk(context: Context, w: io.github.vipemee.hopmap.location.VehicleWalk, retentionDays: Int) {
        putStringPrefValue(context, "vehicle_walks", io.github.vipemee.hopmap.days.VehicleWalks.encode(io.github.vipemee.hopmap.days.VehicleWalks.add(loadVehicleWalks(context), w, retentionDays)))
        io.github.vipemee.hopmap.util.LogFile.log("VehicleWalk", "the walk began ${(w.endMs - w.fromMs) / 1000} s before the vehicle state ended")
    }

    /** OC2: since when the alarm's looks at the accelerometer were all still (0 = not). */
    fun loadSampledStillSince(context: Context): Long = getLongPref(context, "sampled_still_since", 0L)
    fun saveSampledStillSince(context: Context, v: Long) = putLongPref(context, "sampled_still_since", v)

    /** F6/F7: what the last cycle leaves for the next planning: the coarse-retry state (see NextCycle) and a displacement seen while stopped. */
    fun loadCoarseRetry(context: Context): Int = getLongPref(context, "coarse_retry", 0L).toInt()
    fun saveCoarseRetry(context: Context, v: Int) = putLongPref(context, "coarse_retry", v.toLong())
    fun loadDisplacementSeen(context: Context): Boolean = getBoolPref(context, "displacement_seen", false)
    fun saveDisplacementSeen(context: Context, v: Boolean) = putBoolPref(context, "displacement_seen", v)

    /** Time of the last fix at vehicle speed (persisted with the movement state; 0 = never). */
    fun loadLastVehicleSpeedAtMs(context: Context): Long = getLongPref(context, "last_vehicle_speed_at_ms", 0L)
    fun saveLastVehicleSpeedAtMs(context: Context, v: Long) = putLongPref(context, "last_vehicle_speed_at_ms", v)

    // --- F4: trace weight (storage, display, export) ---

    /** F4-3: in vehicle state a point is stored after this distance (m, default 25) since the last stored one; 0 = no thinning. */
    fun saveTraceThinMinDistM(context: Context, v: Float) = putFloatPref(context, "trace_thin_min_dist_m", v)
    fun loadTraceThinMinDistM(context: Context): Float = getFloatPref(context, "trace_thin_min_dist_m", 25f)

    /** F4-3: change of direction (degrees, default 20) that stores the held-back point as a corner. */
    fun saveTraceThinTurnDeg(context: Context, v: Float) = putFloatPref(context, "trace_thin_turn_deg", v)
    fun loadTraceThinTurnDeg(context: Context): Float = getFloatPref(context, "trace_thin_turn_deg", 20f)

    /** F4-3: shortest segment (m, default 3) on each side of a corner. */
    fun saveTraceThinMinSegmentM(context: Context, v: Float) = putFloatPref(context, "trace_thin_min_segment_m", v)
    fun loadTraceThinMinSegmentM(context: Context): Float = getFloatPref(context, "trace_thin_min_segment_m", 3f)

    /** F4-3: a point is stored at least this often (ms, default 2 min) while thinning. */
    fun saveTraceThinMaxHoldMs(context: Context, v: Long) = putLongPref(context, "trace_thin_max_hold_ms", v)
    fun loadTraceThinMaxHoldMs(context: Context): Long = getLongPref(context, "trace_thin_max_hold_ms", 120_000L)

    /** F4-3: persisted thinning state (JSON, see trace/TraceThinning). */
    fun loadTraceThinState(context: Context): String? =
        try { prefs(context).getString("trace_thin_state", null) } catch (e: Exception) { null }

    fun saveTraceThinState(context: Context, json: String) {
        try { prefs(context).edit().putString("trace_thin_state", json).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store thinning state", e) }
    }

    /** F4-2: tolerance (m, default 10) of the simplified line drawn on the trace screen when zoomed out. */
    fun saveTraceSimplifyM(context: Context, v: Float) = putFloatPref(context, "trace_simplify_m", v)
    fun loadTraceSimplifyM(context: Context): Float = getFloatPref(context, "trace_simplify_m", 10f)

    /** UI-A3: the thresholds of the gaps and stays of the trace screen (Advanced settings). */
    fun loadTraceDesign(context: Context): io.github.vipemee.hopmap.trace.TraceDesign.Params = io.github.vipemee.hopmap.trace.TraceDesign.Params(
        gapMs = MvSettings.ms(context, MvSettings.TRACE_GAP_S), samePlaceM = MvSettings.get(context, MvSettings.TRACE_GAP_SAME_M).toDouble(),
        gapLongMs = (MvSettings.get(context, MvSettings.TRACE_GAP_LONG_H) * 3_600_000f).toLong(), gapMaxMps = MvSettings.get(context, MvSettings.TRACE_GAP_MPS).toDouble(),
        gapMinDistM = MvSettings.get(context, MvSettings.TRACE_GAP_MIN_M).toDouble(), stayMinMs = loadTraceStayMinMs(context),
        stayMinRadiusM = MvSettings.get(context, MvSettings.TRACE_STAY_R_MIN).toDouble(), stayMaxRadiusM = MvSettings.get(context, MvSettings.TRACE_STAY_R_MAX).toDouble(),
    )

    /** F4-2: most points of the simplified line (default 4000). */
    fun saveTraceMaxPoints(context: Context, v: Int) = putLongPref(context, "trace_max_points", v.toLong())
    fun loadTraceMaxPoints(context: Context): Int = getLongPref(context, "trace_max_points", 4000L).toInt()

    /** F4-2: zoom level from which the detail line is shown (default 14). */
    fun saveTraceDetailZoom(context: Context, v: Float) = putFloatPref(context, "trace_detail_zoom", v)
    fun loadTraceDetailZoom(context: Context): Float = getFloatPref(context, "trace_detail_zoom", 14f)

    /** F4-2: most points (the newest) of the detail line (default 8000). */
    fun saveTraceDetailMaxPoints(context: Context, v: Int) = putLongPref(context, "trace_detail_max_points", v.toLong())
    fun loadTraceDetailMaxPoints(context: Context): Int = getLongPref(context, "trace_detail_max_points", 8_000L).toInt()

    /** F4-4: the RAW trace is kept this many days (default 7; 0 = as long as the trace retention). */
    fun saveRawRetentionDays(context: Context, v: Int) = putLongPref(context, "raw_retention_days", v.toLong())
    fun loadRawRetentionDays(context: Context): Int = getLongPref(context, "raw_retention_days", 7L).toInt()

    /** F4-4: a measurement with a worse accuracy (m, default 100) is counted but not stored in the raw trace; 0 = store all. */
    fun saveRawMaxAccuracyM(context: Context, v: Float) = putFloatPref(context, "raw_max_accuracy_m", v)
    fun loadRawMaxAccuracyM(context: Context): Float = getFloatPref(context, "raw_max_accuracy_m", 100f)

    /** F4-5: tolerance (m, default 10) used to simplify the filtered trace in the diagnostic export. */
    fun saveExportSimplifyM(context: Context, v: Float) = putFloatPref(context, "export_simplify_m", v)
    fun loadExportSimplifyM(context: Context): Float = getFloatPref(context, "export_simplify_m", 10f)

    /** F4-5: in the export, both sides of a time gap longer than this (ms, default 10 min) are always kept. */
    fun saveExportKeepGapMs(context: Context, v: Long) = putLongPref(context, "export_keep_gap_ms", v)
    fun loadExportKeepGapMs(context: Context): Long = getLongPref(context, "export_keep_gap_ms", 600_000L)

    // --- F11: speed between successive good fixes (location/ImpliedSpeed) ---

    /** Only fixes with an accuracy below this (m, default 30) feed the implied-speed window. */
    fun saveImpliedGoodAccM(context: Context, v: Float) = putFloatPref(context, "implied_good_acc_m", v)
    fun loadImpliedGoodAccM(context: Context): Float = getFloatPref(context, "implied_good_acc_m", 30f)

    /** Number of good fixes in the window (default 6; 0 switches the feature off). */
    fun saveImpliedWindow(context: Context, v: Int) = putLongPref(context, "implied_window", v.toLong())
    fun loadImpliedWindow(context: Context): Int = getLongPref(context, "implied_window", 6L).toInt()

    /** Time between two good fixes above which the interval is a gap (ms, default 2 min). */
    fun saveImpliedGapMs(context: Context, v: Long) = putLongPref(context, "implied_gap_ms", v)
    fun loadImpliedGapMs(context: Context): Long = getLongPref(context, "implied_gap_ms", 120_000L)

    /** A gap longer than this (ms, default 3 h) is not classified. */
    fun saveImpliedGapMaxMs(context: Context, v: Long) = putLongPref(context, "implied_gap_max_ms", v)
    fun loadImpliedGapMaxMs(context: Context): Long = getLongPref(context, "implied_gap_max_ms", 10_800_000L)

    /** Fix pairs needed before the window speed is trusted as evidence (default 3). */
    fun saveImpliedMinPairs(context: Context, v: Int) = putLongPref(context, "implied_min_pairs", v.toLong())
    fun loadImpliedMinPairs(context: Context): Int = getLongPref(context, "implied_min_pairs", 3L).toInt()

    /** Persisted window of good fixes (JSON, see ImpliedSpeed.toJson). */
    fun loadGoodFixWindow(context: Context): String? =
        try { prefs(context).getString("good_fix_window", null) } catch (e: Exception) { null }

    fun saveGoodFixWindow(context: Context, json: String) {
        try { prefs(context).edit().putString("good_fix_window", json).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store good fix window", e) }
    }

    /** Persisted state of the acceptance rule (JSON), see location/PositionGate. */
    fun loadAcceptanceState(context: Context): String? =
        try { prefs(context).getString("acceptance_state", null) } catch (e: Exception) { null }

    fun saveAcceptanceState(context: Context, json: String) {
        try { prefs(context).edit().putString("acceptance_state", json).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store acceptance state", e) }
    }

    /** GPS speed older than this is ignored by the movement state machine. */
    fun saveSpeedMaxAgeMs(context: Context, v: Long) = putLongPref(context, KEY_SPEED_MAX_AGE_MS, v)
    fun loadSpeedMaxAgeMs(context: Context): Long = getLongPref(context, KEY_SPEED_MAX_AGE_MS, 300_000L)

    /** Sampling interval (ms) that governed the acquisition of the last point (stamped on points). */
    fun saveLastIntervalMs(context: Context, v: Long) = putLongPref(context, KEY_LAST_INTERVAL_MS, v)
    fun loadLastIntervalMs(context: Context): Long = getLongPref(context, KEY_LAST_INTERVAL_MS, 0L)

    /** HTTP timeout (ms) of the Murena login-flow client. */
    fun saveMurenaHttpTimeoutMs(context: Context, v: Long) = putLongPref(context, KEY_MURENA_HTTP_TIMEOUT_MS, v)
    fun loadMurenaHttpTimeoutMs(context: Context): Long = getLongPref(context, KEY_MURENA_HTTP_TIMEOUT_MS, 15_000L)

    /** HTTP timeout (ms) of the WebDAV client. */
    fun saveDavHttpTimeoutMs(context: Context, v: Long) = putLongPref(context, KEY_DAV_HTTP_TIMEOUT_MS, v)
    fun loadDavHttpTimeoutMs(context: Context): Long = getLongPref(context, KEY_DAV_HTTP_TIMEOUT_MS, 20_000L)

    /** Login-flow polling interval (ms). */
    fun saveLoginPollIntervalMs(context: Context, v: Long) = putLongPref(context, KEY_LOGIN_POLL_INTERVAL_MS, v)
    fun loadLoginPollIntervalMs(context: Context): Long = getLongPref(context, KEY_LOGIN_POLL_INTERVAL_MS, 5_000L)

    /** Login-flow polling max attempts. */
    fun saveLoginPollMaxAttempts(context: Context, v: Int) {
        try { prefs(context).edit().putInt(KEY_LOGIN_POLL_MAX_ATTEMPTS, v).apply() } catch (e: Exception) { Log.e(TAG, "Failed to store $KEY_LOGIN_POLL_MAX_ATTEMPTS", e) }
    }
    fun loadLoginPollMaxAttempts(context: Context): Int =
        try { prefs(context).getInt(KEY_LOGIN_POLL_MAX_ATTEMPTS, 36) } catch (e: Exception) { 36 }

    /**
     * Extra hosts the sign-in page may navigate to, besides the server's own domain (A1-13):
     * comma-separated host names or ".suffix" entries, for self-hosted servers whose SSO lives on
     * another domain. Empty by default.
     */
    fun loadLoginExtraHosts(context: Context): List<String> =
        try {
            (prefs(context).getString(KEY_LOGIN_EXTRA_HOSTS, "") ?: "")
                .split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        } catch (e: Exception) { emptyList() }

    // --- The user's choices about each group -----------------------------------------------------

    private const val KEY_ACTIVE_GROUP = "active_group_id"
    /** Groups the user agreed to send this phone's position to (A1-7). Joining or creating one is not agreeing. */
    private const val KEY_GROUP_SHARE_CONSENT = "group_share_consent"
    private const val KEY_GROUP_SHARE_ASKED = "group_share_asked"
    private const val KEY_POSITIONS_TO_REMOVE = "positions_to_remove"

    private fun loadSet(context: Context, key: String): Set<String> =
        try { prefs(context).getStringSet(key, null)?.toSet().orEmpty() } catch (e: Exception) { emptySet() }

    /** On disk when it returns. */
    @Synchronized
    private fun change(context: Context, key: String, value: String, present: Boolean) {
        val before = loadSet(context, key)
        val after = if (present) before + value else before - value
        if (after != before) check(prefs(context).edit().putStringSet(key, after).commit()) { "$key not stored" }
    }

    /** The groups chosen for the map, the last one first: with another account the first ones may not be there. */
    fun loadActiveGroups(context: Context): List<String> =
        try { prefs(context).getString(KEY_ACTIVE_GROUP, null).orEmpty().split(',').filter { it.isNotEmpty() } } catch (e: Exception) { emptyList() }
    private fun saveActiveGroups(context: Context, ids: List<String>) = prefs(context).edit().putString(KEY_ACTIVE_GROUP, ids.joinToString(",")).apply()
    fun saveActiveGroup(context: Context, groupId: String) = saveActiveGroups(context, listOf(groupId) + (loadActiveGroups(context) - groupId))

    fun isGroupSharingEnabled(context: Context, groupId: String): Boolean = groupId in loadSet(context, KEY_GROUP_SHARE_CONSENT)

    /** The user's answer: not asked again. */
    fun setGroupSharingEnabled(context: Context, groupId: String, enabled: Boolean) {
        change(context, KEY_GROUP_SHARE_CONSENT, groupId, enabled)
        change(context, KEY_GROUP_SHARE_ASKED, groupId, true)
    }

    fun wasSharingAsked(context: Context, groupId: String): Boolean = groupId in loadSet(context, KEY_GROUP_SHARE_ASKED)

    fun forgetSharingAnswer(context: Context, groupId: String) {
        for (key in listOf(KEY_GROUP_SHARE_CONSENT, KEY_GROUP_SHARE_ASKED)) change(context, key, groupId, false)
    }

    /** Where this phone's position is still to be deleted: ids of groups, or addresses of files in groups of an earlier version. */
    fun loadPositionsToRemove(context: Context): Set<String> = loadSet(context, KEY_POSITIONS_TO_REMOVE)
    fun setPositionToRemove(context: Context, what: String, remove: Boolean) = change(context, KEY_POSITIONS_TO_REMOVE, what, remove)

    /** Left, deleted, or excluded from it. */
    fun forgetGroup(context: Context, groupId: String) {
        forgetSharingAnswer(context, groupId)
        setPositionToRemove(context, groupId, false)
        saveActiveGroups(context, loadActiveGroups(context) - groupId)
        val p = prefs(context)
        val e = p.edit()
        (io.github.vipemee.hopmap.ui.StyleKeys.purgeKeys(groupId) + "group_joined_at_$groupId").forEach { e.remove(it) }
        p.all.keys.filter { it.startsWith("${KEY_LAST_PUBLISHED_TS}_$groupId") }.forEach { e.remove(it) }
        e.apply()
    }

    // --- Groups of the versions before pond-kit (0.1.0-beta42 and earlier) -------------------------

    private const val KEY_OLD_GROUPS_FORGOTTEN = "old_groups_forgotten"
    private const val KEY_OLD_GROUPS_NOTICE = "old_groups_notice"

    /**
     * Once: those groups cannot be used any more, all this phone knew of them goes, at once or not at all.
     * What must survive is not touched: account, id of this phone, private trace and its MLS state, pairing,
     * settings. The position shared there is noted for deletion ([loadPositionsToRemove]). When there was a
     * group, the user has to be told ([hasOldGroupsNotice]).
     */
    @Synchronized
    fun forgetOldGroups(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_OLD_GROUPS_FORGOTTEN, false)) return
        getOrCreateMemberId(context) // may still be the id of the group
        fun positionFile(mode: String?, base: String?, member: String?): String? =
            if (mode != "ACCOUNT" || base.isNullOrEmpty() || member.isNullOrEmpty()) null else "${base.trimEnd('/')}/pos/$member.bin"
        val files = LinkedHashSet<String>()
        positionFile(p.getString("dav_mode", null), p.getString("webdav_base", null), p.getString(KEY_MEMBER_ID, null))?.let { files.add(it) }
        val sessions = try { JSONArray(p.getString("group_sessions", null) ?: "[]") } catch (e: Exception) { JSONArray() }
        for (i in 0 until sessions.length()) sessions.optJSONObject(i)?.let { s ->
            positionFile(s.optString("davMode"), s.optString("webdavBase"), s.optString("memberId"))?.let { files.add(it) }
        }
        val had = p.contains("group_id") || sessions.length() > 0 || p.contains("pending_invite_link")
        val e = p.edit()
        for (key in OLD_GROUP_KEYS) e.remove(key)
        // The names without an id belong to the map without a group: kept.
        p.all.keys.filter { key -> GROUP_PREFIXES.any { key.startsWith(it) && key.length > it.length } }.forEach { e.remove(it) }
        e.putStringSet(KEY_POSITIONS_TO_REMOVE, files).putBoolean(KEY_OLD_GROUPS_NOTICE, had).putBoolean(KEY_OLD_GROUPS_FORGOTTEN, true)
        check(e.commit()) { "old groups not removed" }
    }

    /** Groups of an earlier version were removed, and the user has not been told yet. */
    fun hasOldGroupsNotice(context: Context): Boolean = getBoolPref(context, KEY_OLD_GROUPS_NOTICE, false)
    fun clearOldGroupsNotice(context: Context) = prefs(context).edit().remove(KEY_OLD_GROUPS_NOTICE).apply()

    private val OLD_GROUP_KEYS = listOf(
        "group_server", "group_id", "group_name", KEY_MEMBER_ID, "role", "dav_mode", "webdav_base", "public_token", "public_password",
        "retention_days", "invite_link", "mls_state_b64", "group_config_json", "pending_group_creation", "pending_invite_link",
        "pending_bundle_b64", "group_sessions", "dismissed_invites", "expected_member_emails", "expected_member_shares",
        "member_id_by_email_hash", "invite_secrets", KEY_GROUP_SHARE_CONSENT, "group_share_consent_migrated", "mls_member_keys",
        "member_labels", "member_id_salt", "position_cache", "sync_etags_json", "engine_init_timeout_ms",
    )
    /** Followed by the id of a group. */
    private val GROUP_PREFIXES = listOf("mls_state_", "group_joined_at_", "member_styles_", "hidden_devices_", "${KEY_LAST_PUBLISHED_TS}_")

    // Startup configuration reminders dismissed by the user ("don't show again").
    private const val KEY_ONBOARDING_DISMISSED = "onboarding_dismissed"

    fun saveOnboardingDismissed(context: Context, dismissed: Boolean) {
        try {
            prefs(context).edit().putBoolean(KEY_ONBOARDING_DISMISSED, dismissed).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store the onboarding flag", e)
        }
    }

    fun loadOnboardingDismissed(context: Context): Boolean {
        return try {
            prefs(context).getBoolean(KEY_ONBOARDING_DISMISSED, false)
        } catch (e: Exception) {
            false
        }
    }

    // Welcome dialog shown once per install ("Later" or any dismissal sets it).
    private const val KEY_WELCOME_SHOWN = "welcome_shown"

    fun isWelcomeShown(context: Context): Boolean =
        try {
            prefs(context).getBoolean(KEY_WELCOME_SHOWN, false)
        } catch (e: Exception) {
            false
        }

    fun setWelcomeShown(context: Context) {
        try {
            prefs(context).edit().putBoolean(KEY_WELCOME_SHOWN, true).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to store welcome flag", e)
        }
    }

    /**
     * The end of a sign-out ([saveAccount] with null): removes what was bound to the Murena account (MLS
     * state of the private trace, offline queue, desktop pairing) but KEEPS the local trace (the primary
     * store, ADR 17), the event log, the id of this phone and the settings. The groups are only paused
     * (pond-kit): the choices about them stay, and the positions still to be deleted there.
     */
    fun clearAccountData(context: Context) {
        val p = prefs(context)
        // The offline queue belongs to the account: drop it too (it lives in the store).
        runCatching { store(context).clearPending() }
        val e = p.edit()
        for (key in listOf(
            KEY_SOLO_MLS_STATE, KEY_PENDING_POSITIONS, KEY_VIEWER_PASSPHRASE, KEY_VIEWER_SEAL, KEY_VIEWER_RESEALED_AT, KEY_LAST_PUBLISHED_TS,
            KEY_SIGN_OUT_PENDING,
        )) e.remove(key)
        // Those with an address are of an earlier version, and need this account's password.
        e.putStringSet(KEY_POSITIONS_TO_REMOVE, loadPositionsToRemove(context).filter { "://" !in it }.toSet())
        // The positions sent were deleted: the next one goes out even if it is not newer.
        p.all.keys.filter { it.startsWith("${KEY_LAST_PUBLISHED_TS}_") }.forEach { e.remove(it) }
        check(e.commit()) { "account data not removed" }
    }

    fun clearAll(context: Context) {
        try {
            prefs(context).edit().clear().apply()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear secrets", e)
        }
    }
}
