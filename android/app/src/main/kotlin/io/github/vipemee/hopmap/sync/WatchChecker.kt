package io.github.vipemee.hopmap.sync

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import io.github.vipemee.pond.Cloud
import io.github.vipemee.pond.GroupMessages
import io.github.vipemee.pond.pond

/**
 * F6: the cheap check for a watch request (docs/WATCH-REQUEST.md section 4). Pure functions on a
 * [WebDavClient] (unit-tested with an in-memory WebDAV) plus the Android glue [run].
 */
object WatchChecker {

    private const val TAG = "WatchCheck"
    const val SOLO_FILE = "watch.req"

    class Result(
        val state: WatchRequest.State, val outcome: String, val granted: Boolean,
        /** CR-X3: what the request says about the seal, whether or not the watch itself was granted; 0 = no request read. */
        val viewerSeal: Int = 0,
    )

    /** Solo: one conditional GET of `<soloRoot>/watch.req`. outcome: none, unchanged, granted, or the ignore reason. */
    fun checkSolo(
        dav: WebDavClient, creds: DavCredentials, soloRoot: String, deviceId: String, passphrase: String,
        nowMs: Long, p: WatchRequest.Params, s: WatchRequest.State,
    ): Result {
        return when (val c = dav.getIfNoneMatch("$soloRoot/$SOLO_FILE", creds, s.etag.ifEmpty { null })) {
            is WebDavClient.Conditional.NotModified -> Result(s, "unchanged", false)
            is WebDavClient.Conditional.Missing -> Result(WatchRequest.ended(WatchRequest.withEtag(s, ""), nowMs), "none", false)
            is WebDavClient.Conditional.Body -> {
                val etag = c.etag ?: ""
                if (etag.isNotEmpty() && etag == s.etag) return Result(s, "unchanged", false)
                val plain = WatchSeal.open(c.data, WatchSeal.KIND_REQUEST, passphrase, deviceId)
                val req = plain?.let { WatchRequest.parse(String(it, Charsets.UTF_8)) }
                apply(req, "viewer", etag, nowMs, p, s).let { Result(it.state, it.outcome, it.granted, req?.seal ?: 0) }
            }
        }
    }

    /** Group: one listing of its watch folder, then a GET only for a new or changed file. Own file is skipped. */
    fun checkGroup(
        cloud: Cloud, folder: String, messages: GroupMessages, ownMemberId: String,
        nowMs: Long, p: WatchRequest.Params, s: WatchRequest.State, tags: MutableMap<String, String>,
    ): Result {
        var st = s
        var outcome = "none"
        var granted = false
        for (e in cloud.list("$folder/${GroupSync.WATCH_FOLDER}")) {
            if (e.isFolder || !e.name.endsWith(".bin")) continue
            val member = e.name.removeSuffix(".bin")
            if (member.equals(ownMemberId, ignoreCase = true)) continue
            val path = "$folder/${GroupSync.WATCH_FOLDER}/${e.name}"
            if (e.tag.isNotEmpty() && tags[path] == e.tag) continue
            val data = try { cloud.get(path) } catch (gone: Cloud.NotFound) { continue }
            tags[path] = e.tag
            val req = try {
                val dec = messages.decryptWithSender(data)
                // Anyone in the group can write any file: only the MLS sender proves who wrote it.
                if (!member.equals(dec.senderId, ignoreCase = true)) null
                else WatchRequest.parse(String(dec.content, Charsets.UTF_8))
            } catch (ex: Exception) { null }
            val r = apply(req, member, "", nowMs, p, st)
            st = r.state
            outcome = r.outcome
            if (r.granted) granted = true
        }
        return Result(st, outcome, granted)
    }

    private fun apply(req: WatchRequest.Request?, requester: String, etag: String, nowMs: Long, p: WatchRequest.Params, s: WatchRequest.State): Result =
        when (val o = WatchRequest.evaluate(req, requester, nowMs, p, s)) {
            is WatchRequest.Outcome.Granted -> Result(if (etag.isNotEmpty()) WatchRequest.withEtag(o.state, etag) else o.state, "granted", o.extended)
            is WatchRequest.Outcome.Ignored -> Result(if (etag.isNotEmpty()) WatchRequest.withEtag(o.state, etag) else o.state, o.reason, false)
        }

    fun params(context: Context) = WatchRequest.Params(
        enabled = SecureStore.loadWatchEnabled(context),
        clockSkewMs = SecureStore.loadWatchClockSkewMs(context),
        leaseMaxMs = SecureStore.loadWatchLeaseMaxMs(context),
        budgetPerHourMs = SecureStore.loadWatchBudgetPerHourMs(context),
    )

    /**
     * The version of each request file already read. R3: kept on disk too: an MLS message can be decrypted only once, so every new
     * process used to read the same request again and log "bad" (harmless: the lease is left as it is, but the file was fetched again).
     */
    private val groupTags = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var tagsLoaded = false

    fun encodeTags(tags: Map<String, String>): String = org.json.JSONObject(tags).toString()

    fun decodeTags(v: String?): Map<String, String> = try {
        val o = org.json.JSONObject(v!!)
        o.keys().asSequence().associateWith { o.getString(it) }
    } catch (e: Exception) { emptyMap() }

    /** Only the requests of the groups this phone still shares with ([folders]). */
    fun keepOnly(tags: Map<String, String>, folders: List<String>): Map<String, String> =
        tags.filterKeys { k -> folders.any { k.startsWith("$it/") } }

    /** CR-X3: the paired viewer said which seal it reads. */
    internal fun noteSeal(context: Context, passphrase: String, r: Result) {
        if (r.viewerSeal >= ViewerSeal.V2 && SecureStore.noteViewerReadsSeal(context, passphrase, r.viewerSeal))
            LogFile.log(TAG, "the desktop app reads seal version 2: used from now on, its files are written again")
    }

    /** Runs the check for this phone (solo and/or group). Never throws. */
    fun run(context: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        try {
            val watched = WatchMode.active(context, now)
            if (!force && watched && now - SecureStore.loadWatchLastCheckTs(context) < SecureStore.loadWatchCheckMs(context)) return
            SecureStore.saveWatchLastCheckTs(context, now)
            val account = SecureStore.loadAccount(context)
            val dav = WebDavClient()
            var st = WatchMode.state(context)
            val before = st.leaseUntil
            var granted = false
            val p = params(context)
            val pass = SecureStore.loadViewerPassphrase(context)
            var requests = 0
            if (account != null && pass != null) {
                val creds = DavCredentials.Account(account.login, account.appPassword)
                val base = dav.findAccountBase(account.server, creds)
                val id = SecureStore.getOrCreateMemberId(context)
                val r = checkSolo(dav, creds, SoloSync.soloBase(base, id), id, pass, now, p, st)
                noteSeal(context, pass, r) // before the request is marked as read: a crash here must not lose what the viewer said
                st = r.state; granted = granted || r.granted; requests++
                LogFile.log(TAG, "solo check: ${r.outcome}")
            }
            synchronized(groupTags) {
                if (!tagsLoaded) { for ((k, v) in decodeTags(SecureStore.loadWatchTags(context))) groupTags.putIfAbsent(k, v); tagsLoaded = true }
            }
            val tagsBefore = groupTags.toMap()
            val groups = GroupSync.sharing(context)
            for (group in groups) {
                val pond = context.pond
                val r = checkGroup(pond.cloud ?: break, group.folder, pond.messages(group.id) ?: continue, group.memberId, now, p, st, groupTags)
                st = r.state; granted = granted || r.granted; requests++
                LogFile.log(TAG, "group check: ${r.outcome}")
            }
            WatchMode.save(context, st)
            if (groupTags != tagsBefore) SecureStore.saveWatchTags(context, encodeTags(keepOnly(groupTags, groups.map { it.folder }))) // after the lease: a request is never marked read and lost
            if (requests > 0) io.github.vipemee.hopmap.util.UsageStats.global.check(0L, 0L)
            if (granted) {
                SecureStore.saveWatchJustGranted(context, true)
                SecureStore.saveNextFixDueTs(context, now) // a fresh fix at once
                SecureStore.logEvent(context, "watch_lease", "until=${st.leaseUntil}")
                SyncScheduler.enqueue(context)
            } else if (before > now && st.leaseUntil <= now) {
                SecureStore.logEvent(context, "watch_lease_ended", st.lastOutcome)
                SyncScheduler.enqueue(context)
            }
        } catch (e: Exception) {
            LogFile.log(TAG, "watch check skipped: ${LogFile.brief(e)}")
        }
    }
}
