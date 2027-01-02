package io.github.vipemee.hopmap.sync

import android.content.Context
import android.util.Base64
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import io.github.vipemee.pond.Groups
import io.github.vipemee.pond.LoginFlow
import io.github.vipemee.hopmap.mls.MlsBatch
import io.github.vipemee.pond.MlsEngine
import io.github.vipemee.pond.MlsKmpEngine
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.withLock

/**
 * Solo mode (ADR 15): the user with a Murena account records their own trace
 * in their own WebDAV space, without a group or public link:
 *
 * ```
 * HopMap/solo/
 * ├── config.bin                encrypted config (MLS application message of the solo group)
 * ├── pos.bin                   current position (encrypted MLS message, rewritten at each send)
 * └── hist/YYYY-MM-DD.bin       layout 1 (legacy): day file, JSON array of base64 MLS blobs, rewritten
 *     hist/YYYY-MM-DD/HHMM-n.bin  layout 2: small create-only batch files, never rewritten (docs/UPLOAD-LAYOUT.md)
 * ```
 *
 * Zero knowledge preserved: the encryption is that of a single-member MLS group
 * (created locally via [MlsKmpEngine.createGroup], state persisted separately in
 * [SecureStore.saveSoloMlsState]). The Murena server cannot
 * read anything.
 */
class SoloSync private constructor(
    private val dav: WebDavClient,
    private val engine: MlsEngine,
    private val batch: MlsBatch,
    private val creds: DavCredentials.Account,
    private val root: String,
) {

    /** FX-D: the pieces the days upload needs (the device folder URL, the client, the credentials). */
    val webdav: WebDavClient get() = dav
    val credentials: DavCredentials get() = creds
    val rootUrl: String get() = root

    companion object {

        private const val TAG = "SoloSync"
        /** HopMap's folder in the account; the shared groups are there too. */
        const val ROOT_FOLDER = "HopMap"
        const val SOLO_FOLDER = "solo"
        const val VIEWER_DELTA_FOLDER = "viewer-delta"

        /** Per solo folder: when config.bin was last verified in this process (see [prepare]). */
        private val configChecked = java.util.concurrent.ConcurrentHashMap<String, Long>()

        /** UI-A3b-10A: layout-2 batch files (never rewritten) in which no point could be decrypted: not fetched again in this process. */
        private val ownOnlyFiles: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        /**
         * Private folder of one device: HopMap/solo/<memberId>/ - one subfolder per device,
         * to avoid 423 (Locked) answers when several phones share the same Murena account
         * and would otherwise write the same pos.bin.
         */
        fun soloBase(webdavBase: String, memberId: String): String =
            webdavBase.trimEnd('/') + "/$ROOT_FOLDER/$SOLO_FOLDER/$memberId"

        fun isoNow(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

        private var soloEngine: MlsKmpEngine? = null

        /** CR-I1: the state of [soloEngine] is saved once per batch of messages, before any of them leaves. */
        private var soloBatch: MlsBatch? = null

        /** One engine per process: two would use the same message keys twice. Its state is stored after every change (A0-3). */
        @Synchronized
        private fun engine(context: Context): Pair<MlsKmpEngine, MlsBatch> = soloEngine?.let { e -> soloBatch?.let { e to it } } ?: run {
            val app = context.applicationContext
            val states = MlsBatch { SecureStore.saveSoloMlsState(app, it) }
            val fresh = MlsKmpEngine(persister = states::persist)
            SecureStore.loadSoloMlsState(app)?.let { state ->
                try {
                    fresh.importState(state)
                    LogFile.log(TAG, "solo MLS state restored (group ${fresh.groupId?.take(8)}…)")
                } catch (e: Exception) {
                    LogFile.log(TAG, "solo MLS state unreadable: ${LogFile.brief(e)}")
                }
            }
            soloBatch = states
            soloEngine = fresh
            fresh to states
        }

        /** Signed out: the next account gets a new solo group. */
        @Synchronized
        fun forgetEngine() {
            soloEngine = null
        }

        /** config.bin: a group of one. */
        internal fun config(groupId: String, memberId: String, retentionDays: Int, now: String): String = JSONObject()
            .put("version", 1).put("groupId", groupId).put("name", "solo").put("retentionDays", retentionDays)
            .put("createdBy", memberId).put("createdAt", now)
            .put("members", JSONArray().put(JSONObject().put("memberId", memberId).put("role", "ADMIN").put("addedAt", now)))
            .toString()

        /** The folders of [root] and its config.bin. A folder that exists is no error. */
        private fun makeTree(context: Context, dav: WebDavClient, engine: MlsEngine, creds: DavCredentials.Account, webdavBase: String, root: String, memberId: String) {
            val top = webdavBase.trimEnd('/') + "/$ROOT_FOLDER"
            for (folder in listOf(top, "$top/$SOLO_FOLDER", root, "$root/hist")) dav.mkcol(folder, creds)
            val config = config(engine.groupId!!, memberId, SecureStore.loadUserRetentionDays(context), isoNow())
            dav.put("$root/config.bin", engine.encryptApplicationMessage(config.toByteArray(Charsets.UTF_8)), creds)
        }

        private fun dayStamp(): String =
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date())

        /**
         * Prepares solo mode for a Murena account: restores the persisted solo MLS state, or
         * creates the solo group (epoch 0) + the WebDAV tree + encrypted config.bin.
         * Returns a ready-to-publish/read [SoloSync].
         */
        @Throws(Exception::class)
        fun prepare(
            context: Context,
            dav: WebDavClient,
            account: LoginFlow.Account,
            webdavBase: String,
            memberId: String,
        ): SoloSync {

            val creds = DavCredentials.Account(account.login, account.appPassword)
            val root = soloBase(webdavBase, memberId)

            val (engine, batch) = engine(context)

            // The local MLS state is the source of truth for "the solo group exists". config.bin
            // is NOT a valid probe: MLS cannot decrypt one's own messages after a restart (sender
            // keys are deleted after use), so "undecryptable" happened after every restart and
            // the group was recreated, orphaning the earlier history (A0-4).
            if (engine.groupId != null) {
                // F9-1: the probe is a GET of config.bin; once per few hours is enough (it used to
                // run at every upload, map refresh and heartbeat).
                val nowMs = System.currentTimeMillis()
                val lastCheck = configChecked[root] ?: 0L
                if (nowMs - lastCheck < SecureStore.loadConfigCheckIntervalMs(context)) {
                    return SoloSync(dav, engine, batch, creds, root)
                }
                val configMissing = try {
                    dav.get("$root/config.bin", creds)
                    false
                } catch (e: WebDavClient.NotFoundException) {
                    true
                } catch (e: Exception) {
                    false // transient error: never treat as missing
                }
                if (configMissing) {
                    // Folder deleted server-side ("delete all my trace"): re-create the tree and
                    // config for the SAME group — the local state and its keys stay valid.
                    makeTree(context, dav, engine, creds, webdavBase, root, memberId)
                    LogFile.log(TAG, "solo config.bin re-published for the existing group")
                }
                configChecked[root] = nowMs
                return SoloSync(dav, engine, batch, creds, root)
            }
            run {
                // No local solo state at all: create the solo MLS group (local first) + tree + encrypted config.
                LogFile.log(TAG, "no solo MLS state: creating the solo group")
                engine.createGroup(Groups.newId(), memberId)
                makeTree(context, dav, engine, creds, webdavBase, root, memberId)
                SecureStore.saveSoloMlsState(context, engine.exportState())
                LogFile.log(TAG, "solo group created on WebDAV (HopMap/$SOLO_FOLDER/)")
            }
            return SoloSync(dav, engine, batch, creds, root)
        }
    }

    /** [work] encrypts several messages and sends none: when this returns, the state that has used their keys is on the disk. */
    private fun <T> encrypting(work: () -> T): T = batch.batch(engine, work)

    private fun seal(plain: String): ByteArray = engine.encryptApplicationMessage(plain.toByteArray(Charsets.UTF_8))

    /**
     * Encrypts (MLS) and publishes the current position + the day's history.
     * [geojson] = new point (always appended to the history) ;
     * [currentGeojson] = position shown as current (pos.bin) — may be a previous, more
     * accurate point (see [io.github.vipemee.hopmap.location.PositionPolicy]).
     */
    @Throws(Exception::class)
    fun publishPosition(context: Context, geojson: String, currentGeojson: String = geojson) {
        requireNoPendingWipe(context) // CR-B3: a pending "Delete all my trace" goes first

        // Local cache of our own trace in plaintext: after an MLS state restore,
        // we can no longer decrypt our own blobs (transient sentKeys on the lib side).
        // Serialize with the daemon/group publishes: no racing PUTs on pos.bin or hist/.
        PublishSerializer.lock.lock()
        try {
        SecureStore.saveOwnLastPosition(context, currentGeojson)
        if (DataMode.minimum(context)) { // M3: the history waits on the phone
            PositionOutbox.enqueue(context, geojson)
            publishSlot(context, emptyList(), currentGeojson)
            return
        }
        // The RAW point was already written once by the caller when it was measured
        // (A0-2: one write per point; queued points were written when captured).
        // Never publish out of order: skip the PUT when the point is not newer than the last published one.
        val tsMs = io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(currentGeojson)
        val newer = tsMs <= 0 || tsMs > SecureStore.loadLastPublishedTs(context)
        val bucket = SecureStore.loadPadBucketPosition(context)
        val (histBlob, currentBlob) = encrypting {
            seal(io.github.vipemee.hopmap.util.Padding.padJson(geojson, bucket)) to
                if (newer) seal(io.github.vipemee.hopmap.util.Padding.padJson(currentGeojson, bucket)) else null
        }
        if (currentBlob == null) {
            LogFile.log(TAG, "pos.bin not re-published: point not newer than the last published one")
        } else {
            dav.put("$root/pos.bin", currentBlob, creds)
            if (tsMs > 0) SecureStore.saveLastPublishedTs(context, tsMs)
        }

        // hist/ directly contains a <day>.bin file (no day subfolder in solo mode); conflict-tolerant append.
        ensureLegacyChecked(context)
        writeHist(context, listOf(Base64.encodeToString(histBlob, Base64.NO_WRAP)), dayStamp(), setOf(io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(geojson)))

        LogFile.log(TAG, "solo position published (pos.bin + hist, layout ${SecureStore.loadHistLayout(context)})")
        } finally {
            PublishSerializer.lock.unlock()
        }
    }

    /**
     * History write, by the layout setting (docs/UPLOAD-LAYOUT.md). Layout 1: read-modify-write of the
     * day file (A0-9 safe: only a real 404 means empty, If-Match). Layout 2: ONE small create-only
     * batch file per call. The caller holds [PublishSerializer.lock].
     */
    private fun writeHist(context: Context, blobs: List<String>, day: String = dayStamp(), excludeTs: Set<Long> = emptySet()) {
        if (blobs.isEmpty()) return
        if (SecureStore.loadHistLayout(context) == 2) {
            val nowMs = System.currentTimeMillis()
            val hint = SecureStore.loadHistNameHint(context)
            val rel = putHistBatch(dav, "$root/hist", creds, blobs, nowMs, TAG, startN = HistNames.startFor(nowMs, hint[0], hint[1].toInt()))
            HistNames.suffixOf(rel)?.let { SecureStore.saveHistNameHint(context, nowMs / 60_000L, it + 1L) }
            LogFile.log(TAG, "hist batch written ($rel, ${blobs.size} point(s))")
        } else {
            appendHistPoints(dav, "$root/hist/$day.bin", creds, blobs, TAG, SecureStore.loadHistAppendMaxAttempts(context), repairFor(context, day, excludeTs))
        }
    }

    /** Points grouped by their own UTC day: one append per day file (layout 1), or batches of at most the batch cap (layout 2). */
    private fun writeHistByDay(context: Context, byDay: Map<String, List<String>>, excludeTs: Set<Long> = emptySet()) {
        if (SecureStore.loadHistLayout(context) == 2) {
            val cap = SecureStore.loadFixedUploadBatchMax(context).coerceAtLeast(1)
            byDay.values.flatten().chunked(cap).forEach { writeHist(context, it) }
        } else {
            for ((day, blobs) in byDay) writeHist(context, blobs, day, excludeTs)
        }
    }

    // ---- B1-2 / B1-3: damaged day file, rebuild from the local trace ---------------------------------

    private fun repairFor(context: Context, day: String, excludeTs: Set<Long>) = DayRepair(
        nowMs = System.currentTimeMillis(),
        rebuild = { localDayBlobs(context, day, excludeTs) },
        isPending = { day in SecureStore.loadHistRebuildPending(context) },
        setPending = { SecureStore.setHistRebuildPending(context, day, it) },
    )

    /**
     * The phone is the source of truth: the filtered local trace points of the UTC [day], as encrypted blobs, without
     * the points in [excludeTs] (the ones the current upload carries anyway). Never uploads a rejected or coarse point (F9-3).
     */
    private fun localDayBlobs(context: Context, day: String, excludeTs: Set<Long>): List<String> = encrypting {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val bucket = SecureStore.loadPadBucketPosition(context)
        val maxAcc = SecureStore.loadMaxAccuracyM(context).toDouble()
        val local = SecureStore.loadOwnTraceWindow(context, TraceWindow.ofDay(day)) // CR-I3: one UTC day, not the whole trace
        val out = ArrayList<String>()
        for (i in 0 until local.length()) {
            val f = local.optJSONObject(i) ?: continue
            if (f.isNull("geometry") || !UploadEnvelope.uploadable(f, maxAcc)) continue
            val s = f.toString()
            val ts = io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(s)
            if (ts <= 0L || sdf.format(Date(ts)) != day || ts in excludeTs) continue
            out.add(Base64.encodeToString(seal(io.github.vipemee.hopmap.util.Padding.padJson(s, bucket)), Base64.NO_WRAP))
        }
        out
    }

    /**
     * B1-3: after the move to layout 2 the legacy day files of today and yesterday (UTC) are checked ONCE: a damaged one is
     * moved aside and its day rebuilt from the local trace. One listing of hist/ (no download); a file is read only when it
     * exists. A failure leaves the check to be repeated at the next upload (the caller handles the error class).
     */
    private fun ensureLegacyChecked(context: Context) {
        if (SecureStore.loadHistLayout(context) != 2 || SecureStore.loadHistLegacyChecked(context)) return
        val now = System.currentTimeMillis()
        val days = listOf(utcDay(now - 86_400_000L), utcDay(now))
        val pendingDays = SecureStore.loadHistRebuildPending(context)
        val names = try {
            dav.list("$root/hist", creds).filter { !it.isCollection }.map { it.href.substringAfterLast('/') }.toSet()
        } catch (e: java.io.IOException) {
            if (e.message?.contains("404") == true) { // no hist/ folder yet: recreate it, nothing to check
                dav.mkcol("$root/hist", creds)
                emptySet()
            } else throw e
        }
        var repaired = 0
        for (day in (days + pendingDays).toSortedSet()) {
            val name = "$day.bin"
            if (name !in names && day !in pendingDays) continue
            val state = checkLegacyDay(
                dav, "$root/hist/$name", creds, TAG, now,
                isPending = { day in SecureStore.loadHistRebuildPending(context) },
                setPending = { SecureStore.setHistRebuildPending(context, day, it) },
                rebuild = { localDayBlobs(context, day, emptySet()) },
                writeRebuilt = { blobs ->
                    val cap = SecureStore.loadFixedUploadBatchMax(context).coerceAtLeast(1)
                    blobs.chunked(cap).forEach { putHistBatch(dav, "$root/hist", creds, it, System.currentTimeMillis(), TAG) }
                },
            )
            if (state == LegacyDayState.REPAIRED) repaired++
        }
        SecureStore.saveHistLegacyChecked(context, true)
        LogFile.log(TAG, "legacy day files checked once (layout 2): ${days.size} day(s), $repaired repaired")
    }

    private fun utcDay(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    /**
     * A1-12 fixed-schedule slot: the queued points go to their day files in ONE append per day,
     * and pos.bin is ALWAYS rewritten (even unchanged), so every slot looks the same to the
     * server whether the user moved or not.
     */
    @Throws(Exception::class)
    fun publishSlot(context: Context, pending: List<String>, current: String?, historyBackedOff: Boolean = false): Boolean {
        requireNoPendingWipe(context) // CR-B3: a pending "Delete all my trace" goes first
        val noHistory = historyBackedOff || DataMode.minimum(context) // M3
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val bucket = SecureStore.loadPadBucketPosition(context)
        PublishSerializer.lock.lock()
        try {
            val byDay = sortedMapOf<String, MutableList<String>>()
            val currentTs = current?.let { io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(it) } ?: 0L
            val currentNewer = current != null && UploadSchedule.positionIsNewer(currentTs, SecureStore.loadLastPublishedTs(context))
            val currentBlob = encrypting {
                if (!noHistory) for (g in pending) {
                    val tsMs = io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(g)
                    val day = if (tsMs > 0) sdf.format(Date(tsMs)) else dayStamp()
                    byDay.getOrPut(day) { mutableListOf() }.add(Base64.encodeToString(seal(io.github.vipemee.hopmap.util.Padding.padJson(g, bucket)), Base64.NO_WRAP))
                }
                if (current != null && currentNewer) seal(io.github.vipemee.hopmap.util.Padding.padJson(current, bucket)) else null
            }
            // B1-4: the current position does not depend on the history file: it goes FIRST, so a history problem
            // never keeps pos.bin (and the status that rides with it) from being updated.
            // F9-1 + F9-5: pos.bin = the latest definitive position, written only when it is newer than
            // the last published one (an unchanged position is not re-uploaded).
            if (current != null) {
                if (currentBlob != null) {
                    dav.put("$root/pos.bin", currentBlob, creds)
                    SecureStore.saveLastPublishedTs(context, currentTs)
                } else {
                    LogFile.log(TAG, "pos.bin not re-published: point not newer than the last published one")
                }
            }
            if (!noHistory) {
                ensureLegacyChecked(context)
                val pendingTs = pending.map { io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(it) }.toSet()
                writeHistByDay(context, byDay, pendingTs)
                LogFile.log(TAG, "solo slot published (${pending.size} queued point(s))")
                return true
            }
            if (historyBackedOff) LogFile.log(TAG, "solo slot: history upload is waiting for its backoff, pos.bin only (${pending.size} point(s) stay queued)")
            return false
        } finally {
            PublishSerializer.lock.unlock()
        }
    }

    /**
     * Heartbeat publish (stopped motion): re-PUTs pos.bin with a fresh replaced_timestamp
     * but the kept coordinates — no GPS fix, no new trace point. Same out-of-order guard
     * as [publishPosition].
     */
    @Throws(Exception::class)
    fun publishHeartbeat(context: Context, stampedCurrentGeojson: String) {
        PublishSerializer.lock.lock()
        try {
            val tsMs = io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(stampedCurrentGeojson)
            if (tsMs > 0 && tsMs <= SecureStore.loadLastPublishedTs(context)) {
                LogFile.log(TAG, "heartbeat: not newer than the last published position, skipped")
                return
            }
            val blob = engine.encryptApplicationMessage(io.github.vipemee.hopmap.util.Padding.padJson(stampedCurrentGeojson, SecureStore.loadPadBucketPosition(context)).toByteArray(Charsets.UTF_8))
            dav.put("$root/pos.bin", blob, creds)
            if (tsMs > 0) SecureStore.saveLastPublishedTs(context, tsMs)
        } finally {
            PublishSerializer.lock.unlock()
        }
    }

    /**
     * Backs up the locally recorded trace (local-first mode, no account) to the private
     * folder HopMap/solo/ once a Murena account exists. The LOCAL cache is kept untouched:
     * Murena is a backup copy, never the primary store. Returns the number of points copied.
     */
    @Throws(Exception::class)
    fun backupLocalTrace(context: Context): Int {
        if (DataMode.minimum(context)) { SecureStore.saveHistoryBackupDue(context, true); return 0 } // M3: when the mode is FULL again
        requireNoPendingWipe(context) // CR-B3: a pending "Delete all my trace" goes first
        val local = SecureStore.loadOwnTrace(context)
        // Grouped by the point's OWN UTC day, one batched append per day file (it used to be a
        // full publishPosition per point: GET+PUT of the whole day file each time — quadratic —
        // and every old point landed in TODAY's file).
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val byDay = sortedMapOf<String, MutableList<String>>()
        var n = 0
        PublishSerializer.lock.lock()
        try {
            encrypting { for (i in 0 until local.length()) {
                val f = local.optJSONObject(i) ?: continue
                if (f.isNull("geometry")) continue // trace event, not a position
                // F9-3: never upload a rejected, provisional or coarse point (traces older than F2 may hold some).
                if (!UploadEnvelope.uploadable(f, SecureStore.loadMaxAccuracyM(context).toDouble())) continue
                val tsMs = io.github.vipemee.hopmap.location.PositionPolicy.timestampMs(f.toString())
                val day = if (tsMs > 0) sdf.format(Date(tsMs)) else dayStamp()
                byDay.getOrPut(day) { mutableListOf() }.add(Base64.encodeToString(seal(f.toString()), Base64.NO_WRAP))
                n++
            } }
            writeHistByDay(context, byDay)
        } finally {
            PublishSerializer.lock.unlock()
        }
        LogFile.log(TAG, "local trace backed up to HopMap/solo/: $n point(s) (local cache kept)")
        return n
    }

    /** Current position (decrypted pos.bin); fallback to the local cache if unreadable. */
    fun readCurrentPosition(context: Context): JSONObject? {
        return try {
            val blob = dav.get("$root/pos.bin", creds)
            JSONObject(String(engine.decryptApplicationMessage(blob), Charsets.UTF_8)).apply { remove(io.github.vipemee.hopmap.util.Padding.FIELD) }
        } catch (e: Exception) {
            SecureStore.loadOwnLastPosition(context)?.let { JSONObject(it) }
        }
    }

    /**
     * Full trace: hist/ points (days ≤ maxDays, 0 = unlimited) decrypted server-side
     * + pos.bin + **local plaintext cache** (our own blobs become unreadable after a
     * state restore — transient sentKeys — so the local trace is the reliable source
     * for points published by this device). Merged by timestamp, sorted, as a GeoJSON JSONArray.
     */
    @Throws(Exception::class)
    fun readTrace(context: Context, maxDays: Int = 0): JSONArray {

        val cutoff = if (maxDays > 0) {
            System.currentTimeMillis() - maxDays * 24L * 60 * 60 * 1000
        } else {
            0L
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val byTs = sortedMapOf<String, JSONObject>()

        fun add(feature: JSONObject) {
            val ts = feature.optJSONObject("properties")?.optString("timestamp", "") ?: ""
            if (ts.isNotEmpty()) byTs[ts] = feature
        }

        // 1. Local plaintext cache (always readable).
        val local = SecureStore.loadOwnTrace(context)
        for (i in 0 until local.length()) {
            val f = local.optJSONObject(i) ?: continue
            val ts = f.optJSONObject("properties")?.optString("timestamp", "") ?: ""
            val t = try {
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
                    .apply { timeZone = TimeZone.getTimeZone("UTC") }
                    .parse(ts)?.time
            } catch (_: Exception) {
                null
            }
            if (t != null && cutoff > 0 && t < cutoff) continue
            add(f)
        }

        // 2. Server history (hist/). UI-A3b-10A: this folder is this phone's OWN (solo/<memberId>/), and an MLS sender can never
        // decrypt its own application messages (its sender keys are deleted once used: "Generation N already consumed"). Reading
        // it back cost one GET per batch file (up to about 288 a day) and one log line per point at EVERY opening of My trace, for
        // nothing: the local trace already holds these points. So it is read only when the Advanced setting asks for it, and then
        // with ONE summary line per refresh.
        if (io.github.vipemee.hopmap.auth.MvSettings.flag(context, io.github.vipemee.hopmap.auth.MvSettings.HIST_READ_ON_OPEN)) {
            // Both layouts (docs/UPLOAD-LAYOUT.md): legacy day files and layout-2 batch files; points are keyed by timestamp,
            // so a day present in both layouts merges without duplicates. F3: no hist/ folder is an empty server trace, not an error.
            val serverFiles = listHistFilesOrEmpty(dav, "$root/hist", creds, cutoff)
            var ok = 0; var own = 0; var badFiles = 0; var skipped = 0
            var firstError: String? = null
            for (href in serverFiles) {
                if (href in ownOnlyFiles) { skipped++; continue } // a batch file is never rewritten: no need to try it again
                val day = href.substringAfterLast('/').removeSuffix(".bin")
                try {
                    val dayFile = JSONObject(String(dav.get(href, creds), Charsets.UTF_8))
                    val points = dayFile.optJSONArray("points") ?: continue
                    var okHere = 0
                    for (i in 0 until points.length()) {
                        try {
                            val blob = Base64.decode(points.getString(i), Base64.NO_WRAP)
                            add(JSONObject(String(engine.decryptApplicationMessage(blob), Charsets.UTF_8)).apply { remove(io.github.vipemee.hopmap.util.Padding.FIELD) })
                            ok++; okHere++
                        } catch (ex: Exception) {
                            own++ // our own point: already in the local trace
                            if (firstError == null) firstError = LogFile.brief(ex)
                        }
                    }
                    if (okHere == 0 && points.length() > 0 && href.trimEnd('/').substringBeforeLast('/').substringAfterLast('/').length == 10) ownOnlyFiles.add(href)
                } catch (ex: Exception) {
                    badFiles++
                    LogFile.log(TAG, "hist/$day unreadable (class=${UploadFailure.classify(ex).code}): ${LogFile.brief(ex)}")
                }
            }
            LogFile.log(TAG, "hist read: files=${serverFiles.size} (skipped $skipped known own-only), points decrypted=$ok, own points not decryptable=$own (local trace used)" +
                (if (badFiles > 0) ", unreadable files=$badFiles" else "") + (firstError?.let { ", first: $it" } ?: ""))
        }
        readCurrentPosition(context)?.let { add(it) }

        return JSONArray(byTs.values.toList())
    }

    /**
     * Publishes the sealed personal trace (`keystore.sealed`): the plaintext trace (GeoJSON,
     * local cache — reliable source because our own MLS blobs become unreadable again after
     * a state restore) encrypted with the user's passphrase
     * (see [io.github.vipemee.hopmap.mls.SealedKey]). The local webapp (PC) decrypts it in the
     * browser with the same passphrase — Nextcloud E2E model: the server only sees
     * ciphertext. JSON envelope: { v, kind: "hopmap-trace", exportedAt, features: [...] }.
     */
    @Throws(Exception::class)
    fun publishSealedTrace(context: Context, passphrase: String) =
        publishSealedTraceAs(context, "keystore.sealed") { io.github.vipemee.hopmap.mls.SealedKey.seal(it, passphrase) } // typed: never seal version 2

    /**
     * The viewer copy (keystore.sealed.viewer) of the paired desktop app: the same envelope, sealed for that pairing.
     */
    fun publishViewerBase(context: Context, seal: ViewerSeal, baseId: String? = null): String =
        io.github.vipemee.hopmap.pairing.Pairing.VIEWER_SEALED_NAME.let { name -> publishSealedTraceAs(context, name, baseId) { seal.seal(name, it) } }

    private fun publishSealedTraceAs(context: Context, fileName: String, baseId: String? = null, seal: (ByteArray) -> ByteArray): String {
        // CR-B1: an unreadable store gives an empty trace that must never replace a copy.
        check(SecureStore.traceStoreAvailable(context)) { "trace storage unavailable: viewer copy not replaced" }
        // F9-3: ONLY the filtered trace leaves the phone (accepted points + the displayed current
        // position). The raw trace stays on the phone; the envelope has no "raw" key at all.
        val filtered = UploadEnvelope.filtered(
            SecureStore.loadOwnTrace(context),
            SecureStore.loadOwnLastPosition(context)?.let { runCatching { JSONObject(it) }.getOrNull() },
            SecureStore.loadMaxAccuracyM(context).toDouble(),
        )
        val phaseMeta = PhaseUpload.stampBase(context, filtered) // PH-2: activity labels, per file carry-forward, file fields
        val envelope = UploadEnvelope.base(filtered, isoNow(), baseId, io.github.vipemee.hopmap.util.DeviceName.current(context), phaseMeta)
        check(!UploadEnvelope.containsRaw(envelope)) { "a raw trace must never be uploaded" }
        val sealed = seal(io.github.vipemee.hopmap.util.Padding.padJson(envelope.toString(), SecureStore.loadPadBucketTrace(context)).toByteArray(Charsets.UTF_8))
        dav.put("$root/$fileName", sealed, creds)
        LogFile.log(TAG, "$fileName published (${sealed.size} bytes, filtered=${filtered.length()}, no raw)")
        return newestTs(filtered)
    }

    private fun newestTs(arr: JSONArray): String {
        var m = ""
        for (i in 0 until arr.length()) {
            val ts = arr.optJSONObject(i)?.optJSONObject("properties")?.optString("timestamp", "") ?: ""
            if (ts > m) m = ts
        }
        return m
    }

    /**
     * F9-4: one delta file of the viewer copy (docs/UPLOAD-LAYOUT.md section 5): the filtered points
     * strictly after [afterTs] (ISO timestamp), sealed with the same passphrase, created once as
     * `viewer-delta/<baseId>-<seq 6 digits>.sealed` (If-None-Match, never rewritten). Returns the
     * newest timestamp now covered, or null when there is nothing new (no request is made).
     */
    @Throws(Exception::class)
    fun publishViewerDelta(context: Context, seal: ViewerSeal, baseId: String, seq: Long, afterTs: String): Pair<String, Long>? {
        val window = SecureStore.loadOwnTraceWindow(context, TraceWindow.afterIso(afterTs, System.currentTimeMillis())) // CR-I3: only the days that can hold newer points
        val lastPosition = SecureStore.loadOwnLastPosition(context)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val maxAccuracyM = SecureStore.loadMaxAccuracyM(context).toDouble()
        val filtered = UploadEnvelope.filtered(window, lastPosition, maxAccuracyM, afterTs)
        if (filtered.length() == 0) return null
        // PH-2: the labels of the new points, computed over the whole window so a phase that goes on keeps its id.
        val phaseMeta = PhaseUpload.stampDelta(context, UploadEnvelope.filtered(window, lastPosition, maxAccuracyM), filtered)
        val exportedAt = isoNow()
        var size = 0
        // CR-B8: a taken name (412, the previous PUT worked but its number was not saved) moves to the next number.
        val used = putViewerDelta(dav, "$root/$VIEWER_DELTA_FOLDER", creds, baseId, seq, SecureStore.loadViewerDeltaMaxSkips(context)) { s ->
            val envelope = UploadEnvelope.delta(filtered, exportedAt, baseId, s, io.github.vipemee.hopmap.util.DeviceName.current(context), phaseMeta)
            check(!UploadEnvelope.containsRaw(envelope)) { "a raw trace must never be uploaded" }
            seal.seal("$VIEWER_DELTA_FOLDER/${viewerDeltaName(baseId, s)}", io.github.vipemee.hopmap.util.Padding.padJson(envelope.toString(), SecureStore.loadPadBucketTrace(context)).toByteArray(Charsets.UTF_8)).also { size = it.size }
        }
        LogFile.log(TAG, "viewer delta $used published (${size} bytes, ${filtered.length()} point(s))" + if (used != seq) " (numbers $seq..${used - 1} were taken)" else "")
        return Pair(newestTs(filtered), used)
    }

    /** Deletes the delta files of bases other than [keepBaseId] (best effort, after a new base was written). */
    fun purgeOldViewerDeltas(keepBaseId: String?) {
        runCatching {
            for (e in dav.list("$root/$VIEWER_DELTA_FOLDER", creds)) {
                if (e.isCollection) continue
                val name = e.href.substringAfterLast('/')
                if (name.endsWith(".sealed") && (keepBaseId == null || !name.startsWith("$keepBaseId-"))) runCatching { dav.delete(e.href, creds) }
            }
        }
    }

    /**
     * CR-B3, 3A: deletes the server-side solo trace ("Delete all my trace", docs/UPLOAD-LAYOUT.md section 5.1) one step
     * at a time: pos.bin, keystore.sealed, hist/, viewer-delta/, days/, parking.sealed, status, watch request, and the
     * viewer copy replaced by an EMPTY base when paired (the pairing is kept). The steps that fail are stored as
     * "server deletion pending" and retried by [finishPendingWipe]; returns them (empty = everything deleted). The local
     * trace is cleared by the caller (SecureStore.clearOwnTrace), before this call.
     */
    fun deleteAllServerSide(context: Context, steps: List<String> = ServerWipe.ALL_STEPS): List<String> {
        val failed = ServerWipe.run(dav, root, creds, steps) { writeViewerBaseAfterWipe(context, copiesOnly = "pos.bin" !in steps) }
        SecureStore.saveServerWipePending(context, ServerWipe.encode(failed))
        if (failed.isEmpty()) LogFile.log(TAG, "server-side solo trace deleted (${steps.size} step(s))")
        else LogFile.log(TAG, "server-side deletion incomplete, retried at the next slot: ${failed.joinToString(",")}")
        return failed
    }

    /**
     * CR-B3: a deletion left pending by "Delete all my trace" goes through before anything else is uploaded.
     * Returns true when nothing is pending any more.
     */
    fun finishPendingWipe(context: Context): Boolean = PublishSerializer.lock.withLock { io.github.vipemee.hopmap.pairing.Pairing.copyLock.withLock { finishWipe(context) } }

    private fun finishWipe(context: Context): Boolean {
        val steps = ServerWipe.decode(SecureStore.loadServerWipePending(context))
        if (steps.isEmpty()) return true
        LogFile.log(TAG, "retrying the pending server deletion: ${steps.joinToString(",")}")
        return deleteAllServerSide(context, steps).isEmpty()
    }

    private fun requireNoPendingWipe(context: Context) {
        // M3: a deletion of the copies only: the slot retries it, and the position goes meanwhile (no copy is written in this mode).
        if (DataMode.minimum(context) && "pos.bin" !in ServerWipe.decode(SecureStore.loadServerWipePending(context))) return
        if (!finishPendingWipe(context)) throw java.io.IOException("server deletion still pending: nothing uploaded")
    }

    /** 3A: after "Delete all my trace", the viewer copy is an EMPTY base (still paired), or deleted (not paired). */
    private fun writeViewerBaseAfterWipe(context: Context, copiesOnly: Boolean) = io.github.vipemee.hopmap.pairing.Pairing.copyLock.withLock {
        val viewerName = io.github.vipemee.hopmap.pairing.Pairing.VIEWER_SEALED_NAME
        val passphrase = SecureStore.loadViewerPassphrase(context)
        if (passphrase == null) {
            dav.delete("$root/$viewerName", creds)
            return@withLock
        }
        val now = System.currentTimeMillis()
        val baseId = if (SecureStore.loadViewerDeltaEnabled(context)) now.toString() else null
        val seal = SecureStore.viewerSeal(context, passphrase)
        publishEmptyViewerBase(context, seal, baseId)
        SecureStore.saveViewerBaseSealed(context, seal)
        io.github.vipemee.hopmap.pairing.Pairing.resetViewerCopyState(context, baseIdMs = baseId?.toLong() ?: 0L, baseWrittenAtMs = if (copiesOnly && !DataMode.minimum(context)) 0L else now) // M3: back to FULL, the whole copy follows at once
        LogFile.log(TAG, "$viewerName replaced by an empty base (still paired)")
    }

    /** A viewer copy without any point. */
    fun publishEmptyViewerBase(context: Context, seal: ViewerSeal, baseId: String? = null) {
        val viewerName = io.github.vipemee.hopmap.pairing.Pairing.VIEWER_SEALED_NAME
        val envelope = UploadEnvelope.base(JSONArray(), isoNow(), baseId, io.github.vipemee.hopmap.util.DeviceName.current(context))
        dav.put("$root/$viewerName", seal.seal(viewerName, io.github.vipemee.hopmap.util.Padding.padJson(envelope.toString(), SecureStore.loadPadBucketTrace(context)).toByteArray(Charsets.UTF_8)), creds)
    }

    /** 3A: the sealed unpair marker (docs/UPLOAD-LAYOUT.md section 5.1), sealed with the passphrase being forgotten. */
    @Throws(Exception::class)
    fun publishUnpairMarker(context: Context, passphrase: String) {
        val json = ViewerUnpairMarker.envelope(isoNow()).toString()
        val sealed = SecureStore.viewerSeal(context, passphrase).seal(ViewerUnpairMarker.FILE, json.toByteArray(Charsets.UTF_8))
        dav.put("$root/${ViewerUnpairMarker.FILE}", sealed, creds)
        LogFile.log(TAG, "${ViewerUnpairMarker.FILE} written (${sealed.size} bytes)")
    }

    /** Deletes one folder of the solo folder with one DELETE (404 = already gone). */
    @Throws(Exception::class)
    fun deleteFolder(name: String) {
        require(!name.contains('/') && name.isNotBlank()) { "folder name only" }
        dav.delete("$root/$name", creds)
    }

    /** Deletes one file of the solo folder (404 = already gone). */
    @Throws(Exception::class)
    fun deleteFile(name: String) {
        require(!name.contains('/')) { "file name only" }
        dav.delete("$root/$name", creds)
    }

    /** Cooperative purge of the solo history (ADR 9): deletes old hist/ files. */
    @Throws(Exception::class)
    fun purgeRetention(retentionDays: Int) {

        if (retentionDays <= 0) return
        val cutoff = System.currentTimeMillis() - retentionDays * 24L * 60 * 60 * 1000
        // Both layouts: a legacy day file, or a layout-2 day folder (one DELETE removes its batches).
        for (e in dav.list("$root/hist", creds)) {
            val name = e.href.trimEnd('/').substringAfterLast('/')
            val dayStart = histPurgeDayOf(name) ?: continue // also a damaged file put aside (B1-2)
            if (dayStart < cutoff) {
                dav.delete(e.href, creds)
                LogFile.log(TAG, "hist/$name purged (retention ${retentionDays} d)")
            }
        }
    }
}
