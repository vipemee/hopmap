package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.locks.ReentrantLock

/**
 * Serializes all position publishes within the process: the foreground service loop,
 * the daemon alarm (SyncReceiver) and a manual refresh run on different IO threads and
 * would otherwise race on pos/ (out-of-order last-writer-wins PUTs) and on hist/
 * (lost updates on the read-modify-write append). The lock is reentrant so nested calls
 * on the same thread (e.g. PositionOutbox.flush → publishPosition) don't deadlock.
 */
object PublishSerializer {
    val lock = ReentrantLock()
}

/**
 * Conflict-tolerant history append: GET the day's blob array, append, PUT it back.
 * On a write conflict (another writer got there first: 412 or 409) the array is re-read and the
 * append retried, up to [maxAttempts] (user setting). Any other failure is NOT retried at once (B1-4):
 * a deterministic failure goes through the backoff of the caller, a network failure waits for the next slot.
 * The caller must hold [PublishSerializer.lock] so same-process writers cannot interleave.
 */
internal fun appendHistPoint(
    dav: WebDavClient,
    histUrl: String,
    creds: DavCredentials,
    blobB64: String,
    tag: String,
    maxAttempts: Int,
) = appendHistPoints(dav, histUrl, creds, listOf(blobB64), tag, maxAttempts)

/** B1-2: what a repair of a damaged day file needs from the caller (the phone is the source of truth). */
internal class DayRepair(
    val nowMs: Long,
    /** Blobs of the day rebuilt from the local filtered trace (base64 MLS blobs), without the points of this append. */
    val rebuild: () -> List<String>,
    /** A day file was moved aside but its rebuilt copy was not written yet (survives a crash or a network loss in between). */
    val isPending: () -> Boolean,
    val setPending: (Boolean) -> Unit,
)

/** A day file as read from the server. */
internal class DayFile(val points: JSONArray, val etag: String?, val size: Int)

private const val DAY_FILE_START = "{\"v\":1,\"points\":["

/** True when [text] starts like a history file of ours and stops short: the signature of an interrupted write. */
internal fun looksTruncated(text: String): Boolean = text.startsWith(DAY_FILE_START) && !text.trimEnd().endsWith("}")

/**
 * Reads a day file. 404 is [WebDavClient.NotFoundException]; a body that is not valid JSON is a
 * [UploadFailure.RemoteCorruptException] (never an empty file, never "no network").
 */
internal fun readDayFile(dav: WebDavClient, url: String, creds: DavCredentials): DayFile {
    val (bytes, etag) = dav.getWithEtag(url, creds)
    val text = String(bytes, Charsets.UTF_8)
    return try {
        DayFile(JSONObject(text).optJSONArray("points") ?: JSONArray(), etag, bytes.size)
    } catch (e: org.json.JSONException) {
        throw UploadFailure.RemoteCorruptException(bytes.size, looksTruncated(text), e)
    }
}

/** `2026-12-12.bin` -> `2026-12-12.corrupt-134502.bin` (UTC time of the move; a counter if that name is taken). Nothing is overwritten. */
internal fun moveCorruptAside(dav: WebDavClient, url: String, creds: DavCredentials, nowMs: Long): String {
    val stamp = utc("HHmmss", nowMs)
    var n = 0
    while (true) {
        val target = url.removeSuffix(".bin") + ".corrupt-" + stamp + (if (n == 0) "" else "-$n") + ".bin"
        try {
            dav.move(url, target, creds)
            return target.substringAfterLast('/')
        } catch (e: WebDavClient.PreconditionFailedException) {
            if (++n >= 20) throw e
        }
    }
}

private fun nameOf(url: String) = url.substringAfterLast('/')

private class Loaded(val points: JSONArray, val etag: String?, val exists: Boolean, val rebuilt: Boolean)

/** Reads the day file for an append; a confirmed damaged one is moved aside and rebuilt when [repair] is given. */
private fun loadDayForAppend(dav: WebDavClient, url: String, creds: DavCredentials, tag: String, repair: DayRepair?): Loaded {
    var rereads = 0
    while (true) {
        try {
            val d = readDayFile(dav, url, creds)
            return Loaded(d.points, d.etag, true, false)
        } catch (e: WebDavClient.NotFoundException) {
            // Real 404 = the first position of the day, or a file we moved aside whose rebuilt copy is still to write.
            if (repair != null && repair.isPending()) {
                val pts = JSONArray(); for (b in repair.rebuild()) pts.put(b)
                LogFile.log(tag, "hist ${nameOf(url)} missing after a repair: rebuilding from the local trace (${pts.length()} point(s))")
                return Loaded(pts, null, false, true)
            }
            return Loaded(JSONArray(), null, false, false)
        } catch (first: UploadFailure.RemoteCorruptException) {
            LogFile.log(tag, "hist ${nameOf(url)} unreadable: class=remote_corrupt size=${first.size} truncated=${first.truncated}")
            if (repair == null || !first.truncated) throw first // an error page or a foreign file: never touched
            val second = try { readDayFile(dav, url, creds); null } catch (c: UploadFailure.RemoteCorruptException) { c }
            if (second == null) { // it reads fine now (a short transfer): use it
                if (++rereads > 2) throw first
                continue
            }
            if (second.size != first.size) throw first // not stable: do not touch it
            repair.setPending(true) // BEFORE the move: a crash in between must not lose the rebuild
            val aside = moveCorruptAside(dav, url, creds, repair.nowMs)
            val pts = JSONArray(); for (b in repair.rebuild()) pts.put(b)
            LogFile.log(tag, "hist ${nameOf(url)} damaged (class=remote_corrupt, size=${first.size}): moved aside to $aside, rebuilding from the local trace (${pts.length()} point(s))")
            return Loaded(pts, null, false, true)
        }
    }
}

/**
 * Appends several blobs in ONE read-modify-write (batch backup: one GET+PUT per day file instead
 * of one per point). Only a real 404 means "no file yet" - any other read error aborts instead of
 * overwriting the day file with just the new points (A0-9). The write is conditional on the ETag
 * read (If-Match), or If-None-Match: * when creating, so a concurrent writer (other device,
 * viewer) causes a 412 -> re-read and retry instead of a lost update.
 *
 * B1-2: a day file that is unreadable twice with the same size and is the cut-off start of one of ours is a damaged
 * file (an interrupted write): with [repair] it is MOVED aside (never deleted, never overwritten) and the day is rebuilt
 * from the local trace. Without [repair], or for a body that does not look like ours, the append stops with a
 * [UploadFailure.RemoteCorruptException] at once (no retries): the server data is never touched.
 */
internal fun appendHistPoints(
    dav: WebDavClient,
    histUrl: String,
    creds: DavCredentials,
    blobsB64: List<String>,
    tag: String,
    maxAttempts: Int,
    repair: DayRepair? = null,
) {
    if (blobsB64.isEmpty()) return
    var attempt = 0
    while (true) {
        attempt++
        try {
            val loaded = loadDayForAppend(dav, histUrl, creds, tag, repair)
            val before = loaded.points.length()
            for (b in blobsB64) loaded.points.put(b)
            val body = JSONObject().put("v", 1).put("points", loaded.points).toString().toByteArray(Charsets.UTF_8)
            if (loaded.exists && loaded.etag == null) {
                // Server sent no ETag: conditional write impossible, plain PUT (same-process
                // writers are still serialised by PublishSerializer.lock).
                dav.put(histUrl, body, creds)
            } else {
                dav.putConditional(histUrl, body, creds, ifMatch = loaded.etag)
            }
            if (loaded.rebuilt && repair != null) repair.setPending(false)
            LogFile.log(tag, "hist append ${nameOf(histUrl)}: $before + ${blobsB64.size} point(s), file now ${body.size} bytes${if (loaded.rebuilt) " (rebuilt)" else ""}")
            return
        } catch (e: Exception) {
            val conflict = e is WebDavClient.PreconditionFailedException || e is WebDavClient.ConflictException
            if (!conflict || attempt >= maxAttempts.coerceAtLeast(1)) throw e
            LogFile.log(tag, "hist append conflict (attempt $attempt/$maxAttempts), re-reading and retrying: ${LogFile.brief(e)}")
        }
    }
}
// ---------------------------------------------------------------------------------------------
// F9-2: history layout 2 (docs/UPLOAD-LAYOUT.md): one small create-only file per upload batch,
// hist/<UTC day>/<HHMM>-<n>.bin. Never read back, never rewritten.
// ---------------------------------------------------------------------------------------------

private fun utc(pattern: String, ms: Long): String =
    java.text.SimpleDateFormat(pattern, java.util.Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        .format(java.util.Date(ms))

/** `hist/<day>/<HHMM>-<n>.bin` relative to [histUrl]'s parent: the path of batch [n] uploaded at [nowMs]. */
internal fun histBatchPath(nowMs: Long, n: Int): String = "${utc("yyyy-MM-dd", nowMs)}/${utc("HHmm", nowMs)}-$n.bin"

/**
 * Writes ONE batch file under [histUrl] (= `<root>/hist`). Create-only (`If-None-Match: *`): a 412
 * (name taken) tries the next counter; a 409 (day folder missing) creates the folder once and retries.
 * The caller removes the points from its queue only after this returns. Returns the relative path.
 */
internal fun putHistBatch(
    dav: WebDavClient,
    histUrl: String,
    creds: DavCredentials,
    blobsB64: List<String>,
    nowMs: Long,
    tag: String,
    maxNames: Int = 50,
    /** MV5: the first name to try (the suffix after the last batch of this minute): a taken name is not asked for again. */
    startN: Int = 0,
): String {
    require(blobsB64.isNotEmpty())
    val body = JSONObject().put("v", 1).put("points", JSONArray(blobsB64)).toString().toByteArray(Charsets.UTF_8)
    var madeFolder = false
    var n = startN.coerceAtLeast(0)
    var taken = 0
    while (true) {
        val rel = histBatchPath(nowMs, n)
        try {
            dav.putConditional("$histUrl/$rel", body, creds, ifMatch = null)
            io.github.vipemee.hopmap.util.UsageStats.global.histBatch(taken)
            return rel
        } catch (e: WebDavClient.PreconditionFailedException) {
            // MV5: a taken name is normal (a 412 is no error): the next free name is tried, and remembered by the caller.
            n++
            taken++
            if (n >= maxNames) throw e
        } catch (e: WebDavClient.ConflictException) {
            if (madeFolder) throw e
            madeFolder = true
            val dayUrl = "$histUrl/${rel.substringBefore('/')}"
            try {
                dav.mkcol(dayUrl, creds)
            } catch (c: WebDavClient.ConflictException) {
                // F3: hist/ itself is gone (the owner deleted the whole trace on the server): create it, then the day folder.
                try {
                    dav.mkcol(histUrl, creds)
                } catch (_: WebDavClient.ConflictException) {
                    dav.mkcol(histUrl.trimEnd('/').substringBeforeLast('/'), creds) // BF3: the solo root is gone too
                    dav.mkcol(histUrl, creds)
                }
                dav.mkcol(dayUrl, creds)
                LogFile.log(tag, "hist/ folder was missing, recreated")
                HistFolderState.note("recreated")
            }
            LogFile.log(tag, "hist day folder created, retrying the batch")
        }
    }
}

/** Day (UTC midnight, ms) named by a hist entry name: `YYYY-MM-DD.bin` (layout 1) or `YYYY-MM-DD` (layout 2 folder). */
internal fun histDayOf(name: String): Long? {
    val base = name.removeSuffix(".bin")
    if (!Regex("\\d{4}-\\d{2}-\\d{2}").matches(base)) return null
    return try {
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(base)?.time
    } catch (_: Exception) { null }
}

/** CR-B15: day named by a listing href (`.../hist/2026-12-01/` ends with a slash, `.../2026-12-01.bin` does not). */
internal fun histEntryDayOf(href: String): Long? = histPurgeDayOf(href.trimEnd('/').substringAfterLast('/'))

/** Day named by a purge candidate: a day file, a day folder, or a damaged file put aside (`YYYY-MM-DD.corrupt-HHMMSS.bin`). */
internal fun histPurgeDayOf(name: String): Long? {
    histDayOf(name)?.let { return it }
    val m = Regex("^(\\d{4}-\\d{2}-\\d{2})\\.corrupt-.*\\.bin$").matchEntire(name) ?: return null
    return histDayOf(m.groupValues[1])
}

internal enum class LegacyDayState { ABSENT, HEALTHY, REPAIRED, UNREADABLE }

/**
 * B1-3 + B1-2: when the phone moves to layout 2 it never reads or writes the legacy day file again, so a damaged one
 * would stay where it is. Once, for each day that could hold one, this checks it: damaged (cut off twice with the same
 * size) -> moved aside, then [writeRebuilt] puts the local trace of that day on the server (layout 2 batches).
 * A healthy file, a missing file and a file that is not ours (an error page) are left alone.
 */
internal fun checkLegacyDay(
    dav: WebDavClient, url: String, creds: DavCredentials, tag: String, nowMs: Long,
    isPending: () -> Boolean, setPending: (Boolean) -> Unit,
    rebuild: () -> List<String>, writeRebuilt: (List<String>) -> Unit,
): LegacyDayState {
    fun finishRebuild(): LegacyDayState {
        val blobs = rebuild()
        if (blobs.isNotEmpty()) writeRebuilt(blobs)
        setPending(false)
        LogFile.log(tag, "hist ${nameOf(url)} rebuilt from the local trace: ${blobs.size} point(s) in layout 2")
        return LegacyDayState.REPAIRED
    }
    try {
        readDayFile(dav, url, creds)
        setPending(false)
        return LegacyDayState.HEALTHY
    } catch (e: WebDavClient.NotFoundException) {
        return if (isPending()) finishRebuild() else LegacyDayState.ABSENT
    } catch (first: UploadFailure.RemoteCorruptException) {
        LogFile.log(tag, "hist ${nameOf(url)} unreadable: class=remote_corrupt size=${first.size} truncated=${first.truncated}")
        if (!first.truncated) return LegacyDayState.UNREADABLE
        val second = try { readDayFile(dav, url, creds); null } catch (c: UploadFailure.RemoteCorruptException) { c }
        if (second == null) return LegacyDayState.HEALTHY
        if (second.size != first.size) return LegacyDayState.UNREADABLE
        setPending(true)
        val aside = moveCorruptAside(dav, url, creds, nowMs)
        LogFile.log(tag, "hist ${nameOf(url)} damaged (class=remote_corrupt, size=${first.size}): moved aside to $aside")
        return finishRebuild()
    }
}
/**
 * Every history file to read, both layouts: legacy day files and the `*.bin` of each day folder,
 * restricted to days at or after [cutoffMs] (0 = all). A listing error is an error (never "empty").
 */
internal fun listHistFiles(dav: WebDavClient, histUrl: String, creds: DavCredentials, cutoffMs: Long): List<String> {
    val out = mutableListOf<String>()
    val top = dav.list(histUrl, creds) // a missing folder is an error here: callers that may read it as empty say so (readTrace)
    for (e in top) {
        val name = e.href.trimEnd('/').substringAfterLast('/')
        val day = histDayOf(name) ?: continue
        if (cutoffMs > 0 && day + 24L * 60 * 60 * 1000 <= cutoffMs) continue // whole day before the cutoff
        if (e.isCollection) {
            for (f in dav.list(e.href, creds)) if (!f.isCollection && f.href.endsWith(".bin")) out += f.href
        } else if (e.href.endsWith(".bin")) {
            out += e.href
        }
    }
    return out
}

/** MV5: which history batch name to try first, so that the names of one minute are not asked for again and again. */
internal object HistNames {
    /** The suffix to start with: the remembered next one when the last batch was written in this same UTC minute, else 0. */
    fun startFor(nowMs: Long, hintMinute: Long, hintNext: Int): Int = if (hintMinute == nowMs / 60_000L && hintNext > 0) hintNext else 0

    /** The `<n>` of a relative batch path `<day>/<HHMM>-<n>.bin`, or null. */
    fun suffixOf(rel: String): Long? = Regex("-(\\d+)\\.bin$").find(rel)?.groupValues?.get(1)?.toLongOrNull()
}

/** F3: the listing for READING the server trace: a missing hist/ folder (deleted on the server, nothing uploaded since) is an empty trace, not an error. */
internal fun listHistFilesOrEmpty(dav: WebDavClient, histUrl: String, creds: DavCredentials, cutoffMs: Long): List<String> =
    try { listHistFiles(dav, histUrl, creds, cutoffMs).also { HistFolderState.note("present") } } catch (nf: WebDavClient.NotFoundException) { HistFolderState.note("missing"); emptyList() }

/** F8: what the last upload or trace read saw of the server `hist/` folder (in memory: "unknown" after a process restart), for the export header. */
object HistFolderState {
    @Volatile var state: String = "unknown"
    @Volatile var atMs: Long = 0L
    fun note(s: String) { state = s; atMs = System.currentTimeMillis() }
}

/**
 * CR-B8: creates `<baseId>-<seq 6 digits>.sealed` under [folderUrl] with If-None-Match. A 412 means the name is already taken
 * (an earlier PUT worked but its number was not saved before the process died): the next number is tried, up to [maxSkips]
 * times (the contract tolerates gaps in `seq`). A 409 creates the folder once. [sealFor] builds the body for a number (the
 * number is inside the envelope). Returns the number that was written.
 */
internal fun putViewerDelta(
    dav: WebDavClient, folderUrl: String, creds: DavCredentials, baseId: String, startSeq: Long, maxSkips: Int,
    sealFor: (Long) -> ByteArray,
): Long {
    var seq = startSeq
    var madeFolder = false
    while (true) {
        val url = "$folderUrl/$baseId-${"%06d".format(seq)}.sealed"
        try {
            dav.putConditional(url, sealFor(seq), creds, ifMatch = null)
            return seq
        } catch (e: WebDavClient.PreconditionFailedException) {
            if (seq - startSeq >= maxSkips) throw e
            seq++
        } catch (e: WebDavClient.ConflictException) {
            if (madeFolder) throw e
            madeFolder = true
            dav.mkcol(folderUrl, creds)
        }
    }
}
