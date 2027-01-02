package io.github.vipemee.hopmap.store

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local store for the personal trace (filtered + raw), the diagnostic event log and the offline
 * queue (work plan A0-2). Replaces whole-JSON blobs in EncryptedSharedPreferences, which were
 * decrypted, parsed and rewritten in full on every fix, flushed on the main thread (ANRs) and
 * lost points under concurrent read-modify-write.
 *
 * - Plain framework SQLite (no extra dependency, no native blob: F-Droid friendly), one row per
 *   item, appended in a transaction: each point is written once.
 * - Confidentiality: every row's content is AES-256-GCM encrypted with a non-exportable
 *   Android Keystore key. What is stored readable is only: the row kind, the UTC day number
 *   (for retention purges) and a keyed HMAC of the timestamp (for de-duplication). Exact times
 *   and coordinates are never stored in clear.
 * - One SQLiteOpenHelper connection, transactions for every multi-step change: concurrent
 *   writers (service, alarm receiver, UI) no longer overwrite each other.
 */
class TraceStore private constructor(context: Context, dbName: String = DB_NAME) :
    SQLiteOpenHelper(context, dbName, null, DB_VERSION) {

    companion object {
        private const val TAG = "TraceStore"
        private const val DB_NAME = "hopmap_store.db"
        private const val DB_VERSION = 4
        private const val ENC_KEY_ALIAS = "hopmap_store_enc_v1"
        private const val MAC_KEY_ALIAS = "hopmap_store_mac_v1"

        const val KIND_FILTERED = 0
        const val KIND_RAW = 1

        @Volatile private var instance: TraceStore? = null

        fun get(context: Context): TraceStore =
            instance ?: synchronized(this) {
                instance ?: TraceStore(context.applicationContext).also {
                    instance = it
                    it.startLegacyMigration()
                }
            }

        /** F4-1: separate database for synthetic benchmark data (debug builds only use it); never read by uploads. */
        const val BENCH_DB_NAME = "hopmap_bench.db"
        @Volatile private var benchInstance: TraceStore? = null

        fun bench(context: Context): TraceStore =
            benchInstance ?: synchronized(this) {
                benchInstance ?: TraceStore(context.applicationContext, BENCH_DB_NAME).also { benchInstance = it }
            }

        private val TS_FORMAT = ThreadLocal.withInitial {
            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        }

        /** Epoch ms of an ISO timestamp as the app writes them, or null. */
        fun parseTs(ts: String): Long? =
            if (ts.isEmpty()) null else runCatching { TS_FORMAT.get()!!.parse(ts)?.time }.getOrNull()

        /** UTC day number (days since 1970-01-01) of an epoch ms. */
        fun dayOf(ms: Long): Long = Math.floorDiv(ms, 86_400_000L)

        fun timestampOf(feature: JSONObject): String =
            feature.optJSONObject("properties")?.optString("timestamp", "") ?: ""

        /**
         * F2-5: points in TIME order (stable). A point whose timestamp is missing or unparsable
         * keeps its place (it inherits the time of the point before it). Points inserted late
         * (drained continuous fixes, flushed queue) no longer zigzag the displayed trace.
         */
        fun sortedByTime(points: List<JSONObject>): List<JSONObject> {
            var key = Long.MIN_VALUE
            val keyed = points.map { f ->
                parseTs(timestampOf(f))?.let { key = it }
                key to f
            }
            return keyed.sortedBy { it.first }.map { it.second } // sortedBy is stable
        }
    }

    // ------------------------------------------------------------------ schema

    override fun onCreate(db: SQLiteDatabase) {
        // trace: kind 0 = filtered (displayed), 1 = raw (every measurement + events).
        // day = UTC day of the point (NULL if its timestamp is unparsable), tsh = HMAC(ts) for
        // de-duplication (NULL = never deduplicated), data = nonce || AES-GCM(json).
        db.execSQL(
            "CREATE TABLE trace (id INTEGER PRIMARY KEY AUTOINCREMENT, kind INTEGER NOT NULL, " +
                "day INTEGER, tsh BLOB, data BLOB NOT NULL, enc INTEGER NOT NULL DEFAULT 0)",
        )
        db.execSQL("CREATE TABLE meta (k TEXT PRIMARY KEY, v BLOB NOT NULL)")
        db.execSQL("CREATE INDEX trace_kind_tsh ON trace(kind, tsh)")
        db.execSQL("CREATE INDEX trace_kind_day ON trace(kind, day)")
        db.execSQL("CREATE TABLE events (id INTEGER PRIMARY KEY AUTOINCREMENT, data BLOB NOT NULL)")
        db.execSQL("CREATE TABLE pending (id INTEGER PRIMARY KEY AUTOINCREMENT, data BLOB NOT NULL)")
        createDaysTables(db)
        createParkingTable(db)
    }

    /** D5: the parked-car records (coordinates, encrypted with the data key; the latest few, see [saveParking]). */
    private fun createParkingTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS parking (at INTEGER PRIMARY KEY, data BLOB NOT NULL)")
    }

    /** D1: day summaries, daily step totals and the local place table (all content encrypted with the data key). */
    private fun createDaysTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS days (day INTEGER PRIMARY KEY, rev INTEGER NOT NULL, final INTEGER NOT NULL, data BLOB NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS daysteps (day INTEGER PRIMARY KEY, data BLOB NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS places (id INTEGER PRIMARY KEY, lastday INTEGER NOT NULL, data BLOB NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Future versions migrate here, never drop user data.
        if (oldVersion < 2) {
            // F4-1: rows written from now on are encrypted with an in-process data key (itself wrapped by the
            // Keystore key): 0 = Keystore AES key (legacy, about 10 ms per row on a phone), 1 = data key.
            db.execSQL("ALTER TABLE trace ADD COLUMN enc INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v BLOB NOT NULL)")
        }
        if (oldVersion < 3) createDaysTables(db)
        if (oldVersion < 4) createParkingTable(db)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    // ------------------------------------------------------------------ crypto

    private val keyStore: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private val encKey: SecretKey by lazy {
        (keyStore.getKey(ENC_KEY_ALIAS, null) as SecretKey?) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(ENC_KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
    }

    private val macKey: SecretKey by lazy {
        (keyStore.getKey(MAC_KEY_ALIAS, null) as SecretKey?) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore")
            .apply { init(KeyGenParameterSpec.Builder(MAC_KEY_ALIAS, KeyProperties.PURPOSE_SIGN).build()) }
            .generateKey()
    }

    private fun encrypt(plain: String): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, encKey) // Keystore picks a fresh random 12-byte IV
        return c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
    }

    // F4-1: envelope encryption. Every Keystore operation costs a round trip to the secure hardware
    // (about 10 ms on the dev phone): reading 24,000 rows took 4 minutes. The rows now use a random
    // 256-bit data key that lives in memory; at rest it is stored wrapped by the (non-exportable)
    // Keystore key, so the confidentiality at rest is the same.
    @Volatile private var dataKeyHolder: SecretKey? = null
    private val dataKey: SecretKey get() = dataKeyHolder ?: error("data key not loaded")

    /**
     * Loads (or creates and stores) the wrapped data key. Runs in onOpen, never inside one of our own
     * transactions: a rolled-back creation would leave rows encrypted with a key that was never saved.
     */
    override fun onOpen(db: SQLiteDatabase) {
        if (dataKeyHolder != null || db.isReadOnly) return
        val existing = db.query("meta", arrayOf("v"), "k = ?", arrayOf("dk"), null, null, null)
            .use { c -> if (c.moveToNext()) c.getBlob(0) else null }
        // CR-B1: ask whether the wrapping key exists BEFORE touching encKey (its getter creates a missing key).
        val wrappingPresent = if (existing == null) null else runCatching { keyStore.containsAlias(ENC_KEY_ALIAS) }.getOrNull()
        var unwrapError: Throwable? = null
        val raw = if (existing == null || wrappingPresent == false) null else ksDecryptBytesOrError(existing).let { (k, e) -> unwrapError = e; k }
        when (DataKeyPolicy.decide(existing != null, raw, wrappingPresent)) {
            DataKeyPolicy.Decision.USE -> dataKeyHolder = javax.crypto.spec.SecretKeySpec(raw!!, "AES")
            DataKeyPolicy.Decision.CREATE -> dataKeyHolder = createDataKey(db)
            DataKeyPolicy.Decision.RETIRE_AND_CREATE -> {
                // The Keystore key is gone: nothing can unwrap the old data key any more. Keep its row for diagnostics.
                val name = DataKeyPolicy.retiredName(System.currentTimeMillis())
                db.beginTransaction()
                val key = try {
                    db.insertWithOnConflict("meta", null, ContentValues().apply { put("k", name); put("v", existing) }, SQLiteDatabase.CONFLICT_ABORT)
                        .also { if (it == -1L) throw TraceKeyUnavailableException("could not keep the old trace storage key") }
                    db.delete("meta", "k = ?", arrayOf("dk"))
                    createDataKey(db).also { db.setTransactionSuccessful() }
                } finally {
                    db.endTransaction()
                }
                io.github.vipemee.hopmap.util.LogFile.log(TAG, "trace data key: its Keystore key is gone, old wrapped key kept as $name, new key created (older rows are unreadable)")
                dataKeyHolder = key
            }
            DataKeyPolicy.Decision.FAIL -> {
                val why = unwrapError?.let { it.javaClass.simpleName } ?: "wrong key size"
                io.github.vipemee.hopmap.util.LogFile.log(TAG, "trace data key cannot be unwrapped now ($why, keystore key present=$wrappingPresent): store NOT opened, stored key kept, retried at the next access")
                throw TraceKeyUnavailableException("The trace storage key cannot be read now ($why); nothing was changed, it is retried later")
            }
        }
    }

    private fun createDataKey(db: SQLiteDatabase): SecretKey {
        val fresh = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        // CR-B1: CONFLICT_ABORT, never REPLACE: a stored key is never overwritten.
        val id = db.insertWithOnConflict("meta", null, ContentValues().apply { put("k", "dk"); put("v", ksEncryptBytes(fresh)) }, SQLiteDatabase.CONFLICT_ABORT)
        if (id == -1L) throw TraceKeyUnavailableException("A trace storage key already exists; not replaced")
        return javax.crypto.spec.SecretKeySpec(fresh, "AES")
    }

    private fun ksDecryptBytesOrError(blob: ByteArray): Pair<ByteArray?, Throwable?> = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, encKey, GCMParameterSpec(128, blob, 0, 12))
        c.doFinal(blob, 12, blob.size - 12) to null
    } catch (e: Exception) {
        null to e
    }

    private fun ksEncryptBytes(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, encKey)
        return c.iv + c.doFinal(plain)
    }

    private val rng = java.security.SecureRandom()

    private fun swEncrypt(plain: String): ByteArray {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val c = swCipher.get()!!
        c.init(Cipher.ENCRYPT_MODE, dataKey, GCMParameterSpec(128, iv))
        return iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
    }

    // One Cipher per thread: Cipher.getInstance (provider lookup) cost more than the decryption itself.
    private val swCipher = ThreadLocal.withInitial { Cipher.getInstance("AES/GCM/NoPadding") }

    private fun swDecrypt(blob: ByteArray): String? = runCatching {
        val c = swCipher.get()!!
        c.init(Cipher.DECRYPT_MODE, dataKey, GCMParameterSpec(128, blob, 0, 12))
        String(c.doFinal(blob, 12, blob.size - 12), Charsets.UTF_8)
    }.onFailure { Log.e(TAG, "row decrypt failed (skipped)", it) }.getOrNull()

    /** Decrypts a trace row according to its [enc] marker (2 = unreadable, skipped). */
    private fun decryptRow(blob: ByteArray, enc: Int): String? = when (enc) {
        1 -> swDecrypt(blob)
        0 -> decrypt(blob)
        else -> null
    }

    /**
     * Re-encrypts the legacy rows (enc = 0) with the data key, in small batches on a low priority thread,
     * so that the trace screen and the export stop paying the Keystore round trip per row.
     */
    private fun startLegacyMigration() {
        val t = Thread({
            try {
                while (migrateLegacyBatch(50) > 0) Thread.sleep(100)
            } catch (e: Exception) {
                Log.e(TAG, "legacy row migration stopped", e)
            }
        }, "trace-migrate")
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    /** Migrates up to [limit] legacy rows; returns how many were converted or marked unreadable (0 = nothing left or no progress). */
    fun migrateLegacyBatch(limit: Int): Int {
        val db = writableDatabase
        val rows = ArrayList<Triple<Long, ByteArray, Int>>()
        db.query("trace", arrayOf("id", "data"), "enc = 0", null, null, null, "id", limit.toString())
            .use { c -> while (c.moveToNext()) rows.add(Triple(c.getLong(0), c.getBlob(1), 0)) }
        if (rows.isEmpty()) return 0
        val converted = rows.map { (id, blob, _) ->
            val plain = decrypt(blob)
            val sw = plain?.let { swEncrypt(it) }
            // Verified before the legacy row is replaced: only a blob that decrypts back to the same text is written.
            if (sw != null && swDecrypt(sw) == plain) Triple(id, sw, 1) else Triple(id, null, if (plain == null) 2 else 0)
        }
        db.beginTransaction()
        try {
            for ((id, blob, enc) in converted) {
                db.update("trace", ContentValues().apply { if (blob != null) put("data", blob); put("enc", enc) }, "id = ? AND enc = 0", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return converted.count { it.third != 0 }
    }

    private fun decrypt(blob: ByteArray): String? = runCatching {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, encKey, GCMParameterSpec(128, blob, 0, 12))
        String(c.doFinal(blob, 12, blob.size - 12), Charsets.UTF_8)
    }.onFailure { Log.e(TAG, "row decrypt failed (skipped)", it) }.getOrNull()

    private fun tsHash(kind: Int, ts: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(macKey)
            doFinal("$kind|$ts".toByteArray(Charsets.UTF_8))
        }.copyOf(16)

    // ------------------------------------------------------------------ trace

    /**
     * Appends a point to the trace [kind]. A point with the same timestamp replaces the previous
     * one, except points flagged reused_last_known (each reuse is a distinct recording event).
     * [retentionDays] > 0 purges older points in the same transaction.
     */
    fun appendTrace(kind: Int, geojson: String, retentionDays: Int, nowMs: Long = System.currentTimeMillis()) {
        val point = JSONObject(geojson)
        val ts = timestampOf(point)
        val keepDuplicates = point.optJSONObject("properties")?.optBoolean("reused_last_known", false) == true
        val tsMs = parseTs(ts)
        val tsh = if (ts.isNotEmpty() && !keepDuplicates) tsHash(kind, ts) else null
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (tsh != null) deleteByHash(db, kind, tsh)
            db.insertOrThrow("trace", null, ContentValues().apply {
                put("kind", kind)
                if (tsMs != null) put("day", dayOf(tsMs)) else putNull("day")
                if (tsh != null) put("tsh", tsh) else putNull("tsh")
                put("data", swEncrypt(geojson))
                put("enc", 1)
            })
            if (retentionDays > 0) {
                purgeLocked(db, kind, nowMs - retentionDays * 86_400_000L)
                // D1-2: the summary of a day goes with the trace of that day, in the same transaction.
                if (kind == KIND_FILTERED) purgeDaysLocked(db, nowMs - retentionDays * 86_400_000L)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private val lastBoundaryPurgeMs = HashMap<Int, Long>()

    /** Deletes points of [kind] older than [cutoffMs]: whole days by index, the boundary day exactly. */
    private fun purgeLocked(db: SQLiteDatabase, kind: Int, cutoffMs: Long) {
        val cutoffDay = dayOf(cutoffMs)
        db.delete("trace", "kind = ? AND day IS NOT NULL AND day < ?", arrayOf(kind.toString(), cutoffDay.toString()))
        // The boundary day is read row by row: at most every 6 hours per kind (the day purge above is by index).
        if (cutoffMs - (lastBoundaryPurgeMs[kind] ?: 0L) < 6 * 3_600_000L && lastBoundaryPurgeMs.containsKey(kind)) return
        lastBoundaryPurgeMs[kind] = cutoffMs
        val stale = mutableListOf<Long>()
        db.query("trace", arrayOf("id", "data", "enc"), "kind = ? AND day = ?", arrayOf(kind.toString(), cutoffDay.toString()), null, null, null)
            .use { c ->
                while (c.moveToNext()) {
                    val json = decryptRow(c.getBlob(1), c.getInt(2)) ?: continue
                    val t = parseTs(timestampOf(JSONObject(json))) ?: continue
                    if (t < cutoffMs) stale += c.getLong(0)
                }
            }
        for (id in stale) db.delete("trace", "id = ?", arrayOf(id.toString()))
    }

    /** The trace [kind] in TIME order (GeoJSON features; insertion order breaks ties, see [sortedByTime]). */
    fun loadTrace(kind: Int): JSONArray {
        val t0 = System.nanoTime()
        var decryptNs = 0L
        var parseNs = 0L
        val list = mutableListOf<JSONObject>()
        readableDatabase.query("trace", arrayOf("data", "enc"), "kind = ?", arrayOf(kind.toString()), null, null, "id")
            .use { c ->
                while (c.moveToNext()) {
                    val a = System.nanoTime()
                    val json = decryptRow(c.getBlob(0), c.getInt(1))
                    val b = System.nanoTime()
                    decryptNs += b - a
                    if (json != null) runCatching { list.add(JSONObject(json)) }
                    parseNs += System.nanoTime() - b
                }
            }
        val t1 = System.nanoTime()
        val out = JSONArray()
        for (f in sortedByTime(list)) out.put(f)
        val t2 = System.nanoTime()
        // F4-1: counts and times only (never content); only for loads big enough to matter.
        if (list.size >= 1000) {
            io.github.vipemee.hopmap.util.LogFile.log(
                TAG,
                "load kind=$kind rows=${list.size} total=${(t2 - t0) / 1_000_000} ms (decrypt ${decryptNs / 1_000_000}, parse ${parseNs / 1_000_000}, sort ${(t2 - t1) / 1_000_000})",
            )
        }
        return out
    }

    /** The [n] newest rows of [kind] (for size estimates; decrypts only [n] rows). */
    fun sampleTrace(kind: Int, n: Int): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        readableDatabase.query("trace", arrayOf("data", "enc"), "kind = ?", arrayOf(kind.toString()), null, null, "id DESC", n.toString())
            .use { c -> while (c.moveToNext()) decryptRow(c.getBlob(0), c.getInt(1))?.let { runCatching { out.add(JSONObject(it)) } } }
        return out
    }

    /**
     * F4-1: the trace [kind] as the stored JSON TEXT of each feature, in time order, without parsing it
     * (parsing 24,000 features with org.json took 7 s on the dev phone). Time order uses the ISO timestamp
     * text, which sorts like the time; a row without a timestamp keeps its place after its predecessor.
     */
    fun loadTraceRows(kind: Int): List<String> {
        val t0 = System.nanoTime()
        var decryptNs = 0L
        val blobs = ArrayList<ByteArray>()
        val encs = ArrayList<Int>()
        readableDatabase.query("trace", arrayOf("data", "enc"), "kind = ?", arrayOf(kind.toString()), null, null, "id")
            .use { c -> while (c.moveToNext()) { blobs.add(c.getBlob(0)); encs.add(c.getInt(1)) } }
        val tQ = System.nanoTime()
        // In-memory AES-GCM on several cores (each worker thread has its own Cipher); the legacy Keystore rows
        // (enc = 0, until the background migration has converted them) stay slow but correct.
        val plain = arrayOfNulls<String>(blobs.size)
        java.util.stream.IntStream.range(0, blobs.size).parallel().forEach { i -> plain[i] = decryptRow(blobs[i], encs[i]) }
        decryptNs = System.nanoTime() - tQ
        val rows = ArrayList<String>(blobs.size)
        for (p in plain) if (p != null) rows.add(p)
        val t1 = System.nanoTime()
        var key = ""
        val keyed = rows.map { j -> (io.github.vipemee.hopmap.trace.TraceFields.timestamp(j)?.also { key = it } ?: key) to j }
        val out = keyed.sortedBy { it.first }.map { it.second } // sortedBy is stable
        val t2 = System.nanoTime()
        if (rows.size >= 1000) {
            io.github.vipemee.hopmap.util.LogFile.log(
                TAG,
                "load rows kind=$kind rows=${rows.size} total=${(t2 - t0) / 1_000_000} ms (query+decrypt ${(t1 - t0) / 1_000_000}, of which decrypt ${decryptNs / 1_000_000}, sort ${(t2 - t1) / 1_000_000})",
            )
        }
        return out
    }

    /** Row counts by encryption marker (0 = legacy Keystore row, 1 = data key, 2 = unreadable), for diagnostics. */
    fun encStats(): Map<Int, Int> {
        val m = LinkedHashMap<Int, Int>()
        readableDatabase.rawQuery("SELECT enc, COUNT(*) FROM trace GROUP BY enc", null).use { c -> while (c.moveToNext()) m[c.getInt(0)] = c.getInt(1) }
        return m
    }

    /** Number of rows of [kind] (cheap, no decryption). */
    fun countTrace(kind: Int): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM trace WHERE kind = ?", arrayOf(kind.toString())).use { c -> if (c.moveToNext()) c.getInt(0) else 0 }

    /** Replaces the whole trace [kind] (used once to rebuild the filtered trace from the raw one). */
    fun replaceTrace(kind: Int, points: JSONArray) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("trace", "kind = ?", arrayOf(kind.toString()))
            for (i in 0 until points.length()) {
                val f = points.optJSONObject(i) ?: continue
                val ts = timestampOf(f)
                val tsMs = parseTs(ts)
                val reused = f.optJSONObject("properties")?.optBoolean("reused_last_known", false) == true
                db.insertOrThrow("trace", null, ContentValues().apply {
                    put("kind", kind)
                    if (tsMs != null) put("day", dayOf(tsMs)) else putNull("day")
                    if (ts.isNotEmpty() && !reused) put("tsh", tsHash(kind, ts)) else putNull("tsh")
                    put("data", swEncrypt(f.toString()))
                    put("enc", 1)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clearTraces() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            // D1-3: "Delete all my trace" also deletes the day summaries, the steps and the place table;
            // D5 the parked-car records; CR-B2 the upload queue (else the deleted points are uploaded again).
            for (t in OwnTraceWipe.TABLES) db.delete(t, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ------------------------------------------------------------------ days (D1, D2)

    class StoredDay(val day: Long, val rev: Int, val final: Boolean, val json: String)
    class StoredPlace(val id: Int, val lastDay: Long, val json: String)

    /** Local day number (days since 1970 of the LOCAL date) of an instant, in the phone's zone. */
    private fun localDay(ms: Long): Long =
        java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()

    /** Deletes the summaries (and the places last seen before) of the days that lie wholly before [cutoffMs]. */
    private fun purgeDaysLocked(db: SQLiteDatabase, cutoffMs: Long) {
        val cutoffDay = localDay(cutoffMs)
        db.delete("days", "day < ?", arrayOf(cutoffDay.toString()))
        db.delete("daysteps", "day < ?", arrayOf(cutoffDay.toString()))
        // OF-C11: a place the owner named is kept, so the name is still there at the next visit; its name can be cleared in Days.
        val old = ArrayList<Int>()
        db.query("places", arrayOf("id", "data"), "lastday < ?", arrayOf(cutoffDay.toString()), null, null, null).use { c ->
            while (c.moveToNext()) {
                val named = swDecrypt(c.getBlob(1))?.let { runCatching { org.json.JSONObject(it).optString("name", "").isNotEmpty() }.getOrDefault(false) } ?: false
                if (!named) old.add(c.getInt(0))
            }
        }
        for (id in old) db.delete("places", "id = ?", arrayOf(id.toString()))
        db.delete("parking", "at < ?", arrayOf(cutoffMs.toString())) // D5: lives as long as the trace
    }

    /** Same purge, called when the Days screen opens (the retention setting may have been shortened). */
    fun purgeDaysBefore(cutoffMs: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try { purgeDaysLocked(db, cutoffMs); db.setTransactionSuccessful() } finally { db.endTransaction() }
    }

    fun loadDays(): List<StoredDay> {
        val rows = ArrayList<Triple<Long, Pair<Int, Boolean>, ByteArray>>()
        readableDatabase.query("days", arrayOf("day", "rev", "final", "data"), null, null, null, null, "day")
            .use { c -> while (c.moveToNext()) rows.add(Triple(c.getLong(0), c.getInt(1) to (c.getInt(2) != 0), c.getBlob(3))) }
        return rows.mapNotNull { (d, rf, blob) -> swDecrypt(blob)?.let { StoredDay(d, rf.first, rf.second, it) } }
    }

    fun saveDays(days: List<StoredDay>, places: List<StoredPlace>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (d in days) db.insertWithOnConflict("days", null, ContentValues().apply {
                put("day", d.day); put("rev", d.rev); put("final", if (d.final) 1 else 0); put("data", swEncrypt(d.json))
            }, SQLiteDatabase.CONFLICT_REPLACE)
            for (p in places) db.insertWithOnConflict("places", null, ContentValues().apply {
                put("id", p.id); put("lastday", p.lastDay); put("data", swEncrypt(p.json))
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadPlaces(): List<StoredPlace> {
        val rows = ArrayList<Triple<Int, Long, ByteArray>>()
        readableDatabase.query("places", arrayOf("id", "lastday", "data"), null, null, null, null, "id")
            .use { c -> while (c.moveToNext()) rows.add(Triple(c.getInt(0), c.getLong(1), c.getBlob(2))) }
        return rows.mapNotNull { (id, ld, blob) -> swDecrypt(blob)?.let { StoredPlace(id, ld, it) } }
    }

    // ------------------------------------------------------------------ parking (D5)

    /** Stores a parking record keyed by its time (same time = replaced) and keeps only the latest [keep]. */
    fun saveParking(at: Long, json: String, keep: Int) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict("parking", null, ContentValues().apply { put("at", at); put("data", swEncrypt(json)) }, SQLiteDatabase.CONFLICT_REPLACE)
            db.execSQL("DELETE FROM parking WHERE at NOT IN (SELECT at FROM parking ORDER BY at DESC LIMIT ?)", arrayOf<Any>(keep.coerceAtLeast(1)))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** The stored parking records as JSON text, newest first. */
    fun loadParking(): List<String> {
        val rows = ArrayList<ByteArray>()
        readableDatabase.query("parking", arrayOf("data"), null, null, null, null, "at DESC").use { c -> while (c.moveToNext()) rows.add(c.getBlob(0)) }
        return rows.mapNotNull { swDecrypt(it) }
    }

    /** B2-4: removes one parking record by its time. */
    fun deleteParking(at: Long) {
        writableDatabase.delete("parking", "at = ?", arrayOf(at.toString()))
    }

    fun clearParking() {
        writableDatabase.delete("parking", null, null)
    }

    /** D2: adds [n] steps to the local day [day] (read, add, write in one transaction). */
    fun addSteps(day: Long, n: Long) {
        if (n <= 0) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val old = db.query("daysteps", arrayOf("data"), "day = ?", arrayOf(day.toString()), null, null, null)
                .use { c -> if (c.moveToNext()) swDecrypt(c.getBlob(0))?.toLongOrNull() else null } ?: 0L
            db.insertWithOnConflict("daysteps", null, ContentValues().apply {
                put("day", day); put("data", swEncrypt((old + n).toString()))
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Daily step totals by local day number. */
    fun loadSteps(): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        val rows = ArrayList<Pair<Long, ByteArray>>()
        readableDatabase.query("daysteps", arrayOf("day", "data"), null, null, null, null, null)
            .use { c -> while (c.moveToNext()) rows.add(c.getLong(0) to c.getBlob(1)) }
        for ((d, b) in rows) swDecrypt(b)?.toLongOrNull()?.let { out[d] = it }
        return out
    }

    /** The UTC day numbers that hold at least one row of [kind] (index only, no decryption). */
    fun distinctTraceDays(kind: Int): List<Long> {
        val out = ArrayList<Long>()
        readableDatabase.rawQuery("SELECT DISTINCT day FROM trace WHERE kind = ? AND day IS NOT NULL ORDER BY day", arrayOf(kind.toString()))
            .use { c -> while (c.moveToNext()) out.add(c.getLong(0)) }
        return out
    }

    /**
     * The rows of [kind] whose UTC day lies in [fromMs]..[toMs], as stored JSON text in time order (decrypted
     * in parallel like [loadTraceRows]). The caller keeps what is inside the exact times.
     */
    fun loadTraceRowsBetween(kind: Int, fromMs: Long, toMs: Long): List<String> {
        val blobs = ArrayList<ByteArray>()
        val encs = ArrayList<Int>()
        readableDatabase.query("trace", arrayOf("data", "enc"), "kind = ? AND day >= ? AND day <= ?",
            arrayOf(kind.toString(), dayOf(fromMs).toString(), dayOf(toMs).toString()), null, null, "id")
            .use { c -> while (c.moveToNext()) { blobs.add(c.getBlob(0)); encs.add(c.getInt(1)) } }
        val plain = arrayOfNulls<String>(blobs.size)
        java.util.stream.IntStream.range(0, blobs.size).parallel().forEach { i -> plain[i] = decryptRow(blobs[i], encs[i]) }
        var key = ""
        val keyed = ArrayList<Pair<String, String>>(plain.size)
        for (p in plain) if (p != null) keyed.add((io.github.vipemee.hopmap.trace.TraceFields.timestamp(p)?.also { key = it } ?: key) to p)
        return keyed.sortedBy { it.first }.map { it.second } // stable
    }

    // ------------------------------------------------------------------ events

    /** Appends one event and keeps only the newest [cap]. */
    fun appendEvent(json: String, cap: Int) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val id = db.insertOrThrow("events", null, ContentValues().apply { put("data", encrypt(json)) })
            if (cap > 0) db.delete("events", "id <= ?", arrayOf((id - cap).toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** OC7: adds the event to a line among the newest [lookBack] that [merge] accepts; false = there is none. */
    fun mergeEvent(lookBack: Int, merge: (JSONObject) -> JSONObject?): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            var found: Pair<Long, JSONObject>? = null
            db.query("events", arrayOf("id", "data"), null, null, null, null, "id DESC", lookBack.toString()).use { c ->
                while (found == null && c.moveToNext())
                    found = decrypt(c.getBlob(1))?.let { runCatching { merge(JSONObject(it)) }.getOrNull() }?.let { c.getLong(0) to it }
            }
            val f = found ?: return false
            db.update("events", ContentValues().apply { put("data", encrypt(f.second.toString())) }, "id = ?", arrayOf(f.first.toString()))
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    fun loadEvents(): JSONArray {
        val out = JSONArray()
        readableDatabase.query("events", arrayOf("data"), null, null, null, null, "id")
            .use { c -> while (c.moveToNext()) decrypt(c.getBlob(0))?.let { runCatching { out.put(JSONObject(it)) } } }
        return out
    }

    // ------------------------------------------------------------------ offline queue

    fun enqueuePending(geojson: String) {
        writableDatabase.insertOrThrow("pending", null, ContentValues().apply { put("data", encrypt(geojson)) })
    }

    /** Oldest queued position (row id, GeoJSON), or null when the queue is empty. */
    fun oldestPending(): Pair<Long, String>? {
        readableDatabase.query("pending", arrayOf("id", "data"), null, null, null, null, "id", "1").use { c ->
            if (!c.moveToNext()) return null
            val id = c.getLong(0)
            val json = decrypt(c.getBlob(1))
            if (json == null) { // undecryptable row (key lost): drop it instead of blocking the queue
                removePending(id)
                return oldestPending()
            }
            return id to json
        }
    }

    fun removePending(id: Long) {
        writableDatabase.delete("pending", "id = ?", arrayOf(id.toString()))
    }

    fun pendingCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM pending", null).use { c -> if (c.moveToNext()) c.getInt(0) else 0 }

    fun loadPending(): JSONArray {
        val out = JSONArray()
        readableDatabase.query("pending", arrayOf("data"), null, null, null, null, "id")
            .use { c -> while (c.moveToNext()) decrypt(c.getBlob(0))?.let { runCatching { out.put(JSONObject(it)) } } }
        return out
    }

    /** Oldest-first (row id, geojson) of up to [limit] queued positions — for one batched upload. */
    fun pendingBatch(limit: Int): List<Pair<Long, String>> {
        val out = mutableListOf<Pair<Long, String>>()
        readableDatabase.query("pending", arrayOf("id", "data"), null, null, null, null, "id", limit.toString()).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val json = decrypt(c.getBlob(1))
                if (json == null) removePending(id) else out += id to json
            }
        }
        return out
    }

    fun clearPending() {
        writableDatabase.delete("pending", null, null)
    }

    /** Row ids of the queue, oldest first (B1-4: the cap thins the oldest ones). */
    fun pendingIds(): List<Long> {
        val out = ArrayList<Long>()
        readableDatabase.rawQuery("SELECT id FROM pending ORDER BY id", null).use { c -> while (c.moveToNext()) out.add(c.getLong(0)) }
        return out
    }

    /** Removes the given rows in one transaction; returns how many went. */
    fun removePendingMany(ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        val db = writableDatabase
        var n = 0
        db.beginTransaction()
        try {
            for (id in ids) n += db.delete("pending", "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return n
    }

    // ------------------------------------------------------------------ migration

    /**
     * One-time import of the legacy JSON blobs (all in one transaction). Returns true when the
     * import committed, so the caller can then delete the legacy keys.
     */
    fun importLegacy(filtered: JSONArray?, raw: JSONArray?, events: JSONArray?, pending: JSONArray?): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        return try {
            fun addTrace(kind: Int, arr: JSONArray?) {
                if (arr == null) return
                for (i in 0 until arr.length()) {
                    val f = arr.optJSONObject(i) ?: continue
                    val ts = timestampOf(f)
                    val tsMs = parseTs(ts)
                    val reused = f.optJSONObject("properties")?.optBoolean("reused_last_known", false) == true
                    val tsh = if (ts.isNotEmpty() && !reused) tsHash(kind, ts) else null
                    if (tsh != null) deleteByHash(db, kind, tsh)
                    db.insertOrThrow("trace", null, ContentValues().apply {
                        put("kind", kind)
                        if (tsMs != null) put("day", dayOf(tsMs)) else putNull("day")
                        if (tsh != null) put("tsh", tsh) else putNull("tsh")
                        put("data", swEncrypt(f.toString()))
                        put("enc", 1)
                    })
                }
            }
            addTrace(KIND_FILTERED, filtered)
            addTrace(KIND_RAW, raw)
            events?.let { for (i in 0 until it.length()) it.optJSONObject(i)?.let { e -> db.insertOrThrow("events", null, ContentValues().apply { put("data", encrypt(e.toString())) }) } }
            pending?.let { for (i in 0 until it.length()) it.optJSONObject(i)?.let { p -> db.insertOrThrow("pending", null, ContentValues().apply { put("data", encrypt(p.toString())) }) } }
            db.setTransactionSuccessful()
            true
        } catch (e: Exception) {
            Log.e(TAG, "legacy import failed (legacy data kept, retried next start)", e)
            false
        } finally {
            db.endTransaction()
        }
    }

    /**
     * F4-1: deletes the rows of [kind] with the timestamp hash [tsh]. The hash is bound as a BLOB so that
     * the (kind, tsh) index is used; the former hex(tsh) = ? comparison forced a scan of the whole trace
     * at every append.
     */
    private fun deleteByHash(db: SQLiteDatabase, kind: Int, tsh: ByteArray) {
        db.execSQL("DELETE FROM trace WHERE kind = ? AND tsh = ?", arrayOf<Any>(kind, tsh))
    }

    /** Bulk insert in ONE transaction, no de-duplication, no purge (benchmark data of the debug build). */
    fun insertBulk(kind: Int, geojsons: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (g in geojsons) {
                val ts = timestampOf(JSONObject(g))
                val tsMs = parseTs(ts)
                db.insertOrThrow("trace", null, ContentValues().apply {
                    put("kind", kind)
                    if (tsMs != null) put("day", dayOf(tsMs)) else putNull("day")
                    putNull("tsh")
                    put("data", swEncrypt(g))
                    put("enc", 1)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
