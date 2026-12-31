package io.github.vipemee.hopmap.group

import android.content.Context
import android.os.Looper
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.location.OwnPosition
import io.github.vipemee.hopmap.location.PositionPolicy
import io.github.vipemee.hopmap.sync.GroupUsername
import io.github.vipemee.hopmap.sync.PublishSerializer
import io.github.vipemee.hopmap.sync.StatusPublisher
import io.github.vipemee.hopmap.sync.UploadFailure
import io.github.vipemee.hopmap.sync.WatchRequest
import io.github.vipemee.hopmap.ui.StyleAssignment
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import io.github.vipemee.pond.GroupMessages
import io.github.vipemee.pond.GroupState
import io.github.vipemee.pond.GroupView
import io.github.vipemee.pond.Groups
import io.github.vipemee.pond.LoginFlow
import io.github.vipemee.pond.Pond
import io.github.vipemee.pond.SyncWork
import io.github.vipemee.pond.pond
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * HopMap in its groups (pond-kit keeps the groups themselves): sends this phone's position to the groups
 * the user agreed to share with, reads the positions of the group shown on the map. It has no schedule of
 * its own: the upload slots, the recording loop and the map call it. Everything that uses the network
 * blocks: background threads only.
 */
object GroupSync {
    private const val TAG = "GroupSync"
    const val WATCH_FOLDER = "watch"
    private const val POSITIONS = "positions"

    /** Null when the groups cannot be read from the phone: recording must go on without them. */
    private fun pond(context: Context): Pond? = try {
        context.pond
    } catch (e: Exception) {
        LogFile.log(TAG, "groups unreadable: ${LogFile.brief(e)}")
        null
    }

    fun joined(context: Context): List<GroupView> = pond(context)?.views.orEmpty().filter { it.joined }

    /** The group shown on the map: the one the user chose, else the first one. */
    fun active(context: Context): GroupView? {
        val groups = joined(context)
        val chosen = SecureStore.loadActiveGroups(context).firstOrNull { id -> groups.any { it.id == id } }
        return groups.firstOrNull { it.id == chosen } ?: groups.firstOrNull()
    }

    /** False just after a sign-in, until it is known whether the phone kept groups of that account. */
    fun known(context: Context): Boolean = pond(context)?.ready ?: true

    /** The groups this phone sends its position to. */
    fun sharing(context: Context): List<GroupView> = joined(context).filter { SecureStore.isGroupSharingEnabled(context, it.id) }

    /** One round of every group: members, keys, and the positions of the group on the map. Gives the failure, if any. */
    fun round(context: Context): Throwable? {
        check(Looper.myLooper() != Looper.getMainLooper()) { "blocks" }
        removeWithdrawn(context)
        val pond = pond(context) ?: return null
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        pond.sync {
            failure = it
            done.countDown()
        }
        // No longer than a cycle may keep the phone awake.
        if (!done.await(MvSettings.ms(context, MvSettings.CYCLE_WAKELOCK_S), TimeUnit.MILLISECONDS)) return IOException("groups: timeout")
        return failure
    }

    private fun offline(e: Throwable) = e is Exception && UploadFailure.meansOffline(UploadFailure.classify(e))

    /** A [round], then this phone's position. A group that fails does not stop the others; without network, nothing more is tried. */
    fun roundAndPublish(context: Context, current: String?, always: Boolean = false): Throwable? {
        val failure = round(context)
        if (failure != null && offline(failure)) return failure
        val unsent = current?.let { publish(context, it, always) }
        return failure ?: unsent
    }

    /** The part of a round that reads the positions. */
    class Reading(private val context: Context) : SyncWork {
        private val shown = active(context)?.id

        override fun exchange(session: Pond.Session, group: GroupState) {
            val messages = context.pond.messages(group.groupId) ?: return
            // One must not stop the other; the first failure is reported.
            val results = listOf(
                runCatching { if (group.groupId == shown) readPositions(session, group, messages) },
                runCatching { MeetingSync.exchange(context, session.cloud, messages, group) },
            )
            results.forEach { it.getOrThrow() }
        }

        private fun readPositions(session: Pond.Session, group: GroupState, messages: GroupMessages) {
            val pond = context.pond
            val known = GroupPositions.fromJson(pond.data(group.groupId)?.optJSONObject(POSITIONS))
            try {
                GroupPositions.read(session.cloud, messages, group.folder, group.memberId, known)
            } finally {
                changeData(context, group.groupId) { it.put(POSITIONS, GroupPositions.toJson(known)) }
            }
        }
    }

    /** What HopMap remembers about a group. */
    fun data(context: Context, groupId: String): JSONObject? = pond(context)?.data(groupId)

    private val dataLock = Any()

    /** The only way to change it: a round and the user may do it at the same time. */
    fun changeData(context: Context, groupId: String, what: (JSONObject) -> Unit) = synchronized(dataLock) {
        val pond = context.pond
        pond.setData(groupId, JSONObject(pond.data(groupId)?.toString() ?: "{}").also(what))
    }

    /** What the map shows of a group: the last positions read, and this phone's own. */
    fun positions(context: Context, group: GroupView): JSONArray {
        val points = JSONArray()
        GroupPositions.fromJson(pond(context)?.data(group.id)?.optJSONObject(POSITIONS)).values.forEach { r -> r.position?.let { points.put(JSONObject(it)) } }
        SecureStore.loadOwnLastPosition(context)?.let { own ->
            points.put(JSONObject(own).also { it.properties().put(GroupPositions.SENDER, group.memberId) })
        }
        return points
    }

    private fun JSONObject.properties() = optJSONObject("properties") ?: JSONObject().also { put("properties", it) }

    /** What the members are told besides the position, all of it optional: look, seniority, username, status. */
    private fun stamped(context: Context, group: GroupView, geojson: String): String {
        val o = JSONObject(geojson)
        val p = o.properties()
        p.remove("_login_hash") // a position kept by an earlier version
        p.put(StyleAssignment.PROP_STYLE, SecureStore.loadOwnStyle(context))
        p.put(StyleAssignment.PROP_JOINED, SecureStore.loadGroupJoinedAt(context, group.id))
        GroupUsername.stamp(p, SecureStore.loadOwnUsername(context))
        return StatusPublisher.stampStatus(context, o.toString())
    }

    /**
     * Sends a position to the groups the user agreed to share with ([only]: to that one). A position that is
     * not newer than the last one sent is skipped, unless [always]. While the recording is off nothing leaves,
     * unless the user [asked]. Gives the first failure, never throws.
     */
    fun publish(context: Context, geojson: String, always: Boolean = false, asked: Boolean = false, only: String? = null): Exception? {
        var failure: Exception? = null
        for (group in sharing(context)) {
            if (only != null && group.id != only) continue
            try {
                PublishSerializer.lock.withLock { send(context, group, geojson, always, asked) }
            } catch (e: Exception) {
                LogFile.log(TAG, "position not sent: ${LogFile.brief(e)}")
                failure = failure ?: e
                if (offline(e)) break
            }
        }
        return failure
    }

    private fun send(context: Context, group: GroupView, geojson: String, always: Boolean, asked: Boolean) {
        if (!asked && !SecureStore.loadSharingActive(context)) return
        if (!SecureStore.isGroupSharingEnabled(context, group.id)) return // switched off meanwhile
        val pond = context.pond
        val messages: GroupMessages = pond.messages(group.id) ?: return
        val cloud = pond.cloud ?: return
        // A new member needs a new message, even for the same position: one memory per key.
        val scope = "${group.id}@${messages.epoch}"
        val at = PositionPolicy.timestampMs(geojson)
        val last = SecureStore.loadLastPublishedTs(context, scope)
        if (!always && at in 1..last) return
        val data = GroupPositions.seal(messages, stamped(context, group, geojson), SecureStore.loadPadBucketPosition(context))
        SecureStore.setPositionToRemove(context, group.id, false)
        cloud.put(GroupPositions.file(group.folder, group.memberId), data)
        if (at > last) SecureStore.saveLastPublishedTs(context, at, scope)
        LogFile.log(TAG, "position sent")
    }

    /** The last known position, now: someone came in, or the user has just agreed to share. */
    fun publishLast(context: Context, groupId: String, asked: Boolean = false) {
        publish(context, OwnPosition.forUpload(context) ?: return, always = true, asked = asked, only = groupId)
    }

    /** The user's answer, or the switch of the group. */
    fun setSharing(context: Context, groupId: String, on: Boolean) {
        val app = context.applicationContext
        val was = SecureStore.isGroupSharingEnabled(app, groupId)
        SecureStore.setGroupSharingEnabled(app, groupId, on)
        thread {
            if (on) publishLast(app, groupId, asked = true) else if (was) withdraw(app, listOf(groupId))
        }
    }

    /** Takes this phone's position away from these groups; what the network prevents now is done at a later round. */
    fun withdraw(context: Context, groupIds: List<String> = joined(context).map { it.id }) {
        PublishSerializer.lock.withLock {
            groupIds.forEach { SecureStore.setPositionToRemove(context, it, true) }
            refused.removeAll(groupIds.toSet())
        }
        removeWithdrawn(context)
    }

    /** Refused by the server, not by the network: tried again when the app restarts. */
    private val refused = HashSet<String>()

    /** Deletes what is left to delete: this phone's own position files, in its groups or (by address) in those of an earlier version. */
    fun removeWithdrawn(context: Context) = PublishSerializer.lock.withLock {
        for (what in SecureStore.loadPositionsToRemove(context) - refused) {
            try {
                if ("://" in what) removeAt(what, SecureStore.loadAccount(context) ?: continue)
                else {
                    val group = context.pond.views.firstOrNull { it.id == what }
                    if (group == null && context.pond.keeps(what)) continue // once its account is signed in again
                    group?.let { context.pond.cloud?.delete(GroupPositions.file(it.folder, it.memberId)) }
                }
                SecureStore.setPositionToRemove(context, what, false)
                LogFile.log(TAG, "own position taken away from a group")
            } catch (e: Exception) {
                LogFile.log(TAG, "own position not taken away yet: ${LogFile.brief(e)}")
                if (offline(e)) return@withLock
                refused.add(what)
            }
        }
    }

    fun removeAt(url: String, account: LoginFlow.Account) {
        // Only ever on the server of the account: the request carries its password.
        if (url.startsWith("${account.server}/")) WebDavClient().delete(url, DavCredentials.Account(account.login, account.appPassword))
    }

    /** R3: what became of a request for fresh positions, for the diagnostic log. */
    enum class Asked(val id: String) {
        WRITTEN("written"),
        /** The last request still runs on the members' phones. */
        STILL_ACTIVE("skipped:still_active"),
        NOT_SHARING("not_sharing"),
        FAILED("failed"),
    }

    /** F6: the map is open: asks the members for fast updates, renewed by the caller about every 4 minutes. */
    @Synchronized
    fun requestWatch(context: Context, nowMs: Long = System.currentTimeMillis()): Asked {
        val group = active(context)?.takeIf { SecureStore.isGroupSharingEnabled(context, it.id) } ?: return Asked.NOT_SHARING
        val last = SecureStore.loadWatchRequestLastTs(context)
        // FW: after a change of group the new one is asked at once.
        if (group.id == SecureStore.loadWatchRequestGroup(context) && nowMs - last < SecureStore.loadWatchRequestRenewMs(context)) return Asked.STILL_ACTIVE
        return try {
            val issued = maxOf(nowMs, last + 1)
            val body = WatchRequest.build(Groups.newId(), issued, issued + SecureStore.loadWatchRequestLeaseMs(context), "member")
            val pond = context.pond
            val data = (pond.messages(group.id) ?: return Asked.FAILED).encryptApplicationMessage(body.toByteArray())
            (pond.cloud ?: return Asked.FAILED).put("${group.folder}/$WATCH_FOLDER/${group.memberId}.bin", data)
            SecureStore.saveWatchRequestLastTs(context, issued)
            SecureStore.saveWatchRequestGroup(context, group.id)
            LogFile.log(TAG, "watch request written")
            Asked.WRITTEN
        } catch (e: Exception) {
            LogFile.log(TAG, "watch request failed: ${LogFile.brief(e)}")
            Asked.FAILED
        }
    }
}
