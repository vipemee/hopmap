package io.github.vipemee.hopmap.group

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TaskStackBuilder
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.MeetingPoints.Meeting
import io.github.vipemee.hopmap.ui.DirectionTarget
import io.github.vipemee.hopmap.ui.MapActivity
import io.github.vipemee.hopmap.ui.MemberWords
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.pond.Cloud
import io.github.vipemee.pond.GroupMessages
import io.github.vipemee.pond.GroupState
import io.github.vipemee.pond.GroupView
import io.github.vipemee.pond.Groups
import io.github.vipemee.pond.Pond
import io.github.vipemee.pond.pond
import org.json.JSONObject

/**
 * GT5: the meeting points in HopMap ([MeetingPoints] has the rules and the format). They ride on the rounds of [GroupSync]: no
 * schedule of their own. It has nothing to do with the sharing of this phone's position, which it neither needs nor starts.
 *
 * What is remembered goes with the group ([Pond.data], encrypted): the files read, this phone's own point and the key it was sent
 * with, the points already told, the one hidden here.
 */
object MeetingSync {
    private const val TAG = "MeetingSync"
    private const val CHANNEL = "meeting_point"
    private const val NOTIF_ID = 4301

    private const val DATA = "meet"
    private const val KNOWN = "known"
    private const val OWN = "own"
    /** The epoch [OWN] was sent in, absent when it was not: who comes in later can only read a newer message. */
    private const val SENT = "sent"
    private const val TOLD = "told"
    private const val HIDDEN = "hidden"

    /** The meeting point of a group, for the screens. */
    class Shown(val group: GroupView, val meeting: Meeting, val name: String, /** Proposed on this phone. */ val own: Boolean, val sent: Boolean)

    private fun data(context: Context, groupId: String): JSONObject = GroupSync.data(context, groupId)?.optJSONObject(DATA) ?: JSONObject()

    private fun change(context: Context, groupId: String, what: (JSONObject) -> Unit) = GroupSync.changeData(context, groupId) { d ->
        what(d.optJSONObject(DATA) ?: JSONObject().also { d.put(DATA, it) })
    }

    private fun own(data: JSONObject, memberId: String): Meeting? = data.optJSONObject(OWN)?.let { MeetingPoints.parse(it, memberId) }
    private fun others(data: JSONObject, members: Collection<String>) = MeetingPoints.of(GroupPositions.fromJson(data.optJSONObject(KNOWN)), members)

    private fun newest(data: JSONObject, memberId: String, members: Collection<String>): Meeting? =
        MeetingPoints.newest(others(data, members) + listOfNotNull(own(data, memberId)))

    /** The meeting point of [group] now; null when there is none, or when the user hid it on this phone. */
    fun shown(context: Context, group: GroupView): Shown? {
        val data = data(context, group.id)
        val m = newest(data, group.memberId, group.members.map { it.id })?.takeIf { it.live(System.currentTimeMillis()) } ?: return null
        if (data.optString(HIDDEN) == m.id) return null
        val own = m.by == group.memberId
        return Shown(group, m, nameOf(m, group.members.firstOrNull { it.id.equals(m.by, ignoreCase = true) }?.account), own, !own || data.has(SENT))
    }

    /** Of every group this phone is in, not only the one on the map. */
    fun shown(context: Context): List<Shown> = GroupSync.joined(context).mapNotNull { shown(context, it) }

    private fun nameOf(m: Meeting, account: String?): String = m.name ?: account?.ifEmpty { null } ?: m.by.take(4)

    /** Proposes a point to a group, in place of the one it has. [changed]: this phone knows it. Blocks: background only. False when it is not sent yet: the next rounds try again. */
    fun propose(context: Context, group: GroupView, lat: Double, lon: Double, changed: () -> Unit = {}): Boolean {
        val now = System.currentTimeMillis()
        val lasts = (MvSettings.get(context, MvSettings.MEET_HOURS) * 3_600_000f).toLong()
        val name = SecureStore.loadOwnUsername(context).ifEmpty { null }
        // Never older than the one it replaces, even a cancelled one.
        val at = maxOf(now, (newest(data(context, group.id), group.memberId, group.members.map { it.id })?.at ?: 0L) + 1)
        return write(context, group, Meeting(Groups.newId(), at, at + lasts, lat, lon, name, false, group.memberId), changed).has(SENT)
    }

    /** Takes this phone's own point back, for everyone. As [propose]. */
    fun cancel(context: Context, group: GroupView, changed: () -> Unit = {}): Boolean {
        val data = data(context, group.id)
        val own = own(data, group.memberId) ?: return true
        // It must stay the newest file as long as an earlier point of someone else could show up again.
        val until = (others(data, group.members.map { it.id }).map { it.until } + own.until).max()
        return write(context, group, Meeting(own.id, maxOf(System.currentTimeMillis(), own.at + 1), until, 0.0, 0.0, null, true, group.memberId), changed).let { it.has(SENT) || !it.has(OWN) }
    }

    private fun write(context: Context, group: GroupView, m: Meeting, changed: () -> Unit): JSONObject {
        change(context, group.id) { it.put(OWN, MeetingPoints.toJson(m)).remove(SENT) }
        LogFile.log(TAG, if (m.cancelled) "own meeting point cancelled" else "own meeting point proposed")
        changed()
        GroupSync.round(context)
        return data(context, group.id)
    }

    /** No longer shown on this phone; the others keep it. Blocks as [propose]: what is remembered is saved with the round. */
    fun hide(context: Context, group: GroupView, id: String, changed: () -> Unit = {}) {
        change(context, group.id) { it.put(HIDDEN, id) }
        forget(context, group.id)
        changed()
        GroupSync.round(context)
    }

    /** The part of a round, for one group: reads the points of the others, sends this phone's own if needed, tells the user. */
    fun exchange(context: Context, cloud: Cloud, messages: GroupMessages, group: GroupState) {
        val id = group.groupId
        val members = group.members.map { it.id }
        val known = GroupPositions.fromJson(data(context, id).optJSONObject(KNOWN))
        val files = MeetingPoints.read(cloud, messages, group.folder, group.memberId, known, System.currentTimeMillis())
        change(context, id) { it.put(KNOWN, GroupPositions.toJson(known)) }
        try {
            sendOwn(context, cloud, messages, group, others(data(context, id), members), group.memberId in files)
        } finally {
            tell(context, group, members)
        }
    }

    private fun sendOwn(context: Context, cloud: Cloud, messages: GroupMessages, group: GroupState, others: List<Meeting>, there: Boolean) {
        val data = data(context, group.groupId)
        val file = MeetingPoints.file(group.folder, group.memberId)
        val own = own(data, group.memberId)
        val now = System.currentTimeMillis()
        val replaced = own != null && MeetingPoints.newest(others + own) !== own
        // Once over, it still hides the earlier ones.
        val over = own != null && now >= own.until && others.none { it.live(now) }
        if (own == null || replaced || over) {
            if (there) cloud.delete(file)
            if (own != null) changeOwn(context, group.groupId, own) { it.remove(OWN); it.remove(SENT) }
            return
        }
        if (there && data.optLong(SENT, -1L) == messages.epoch) return
        val sealed = MeetingPoints.seal(messages, own, SecureStore.loadPadBucketPosition(context))
        try {
            cloud.put(file, sealed)
        } catch (e: Cloud.NotFound) { // a group made before this version has no such folder
            cloud.mkdir("${group.folder}/${MeetingPoints.FOLDER}")
            cloud.put(file, sealed)
        }
        val epoch = messages.epoch
        changeOwn(context, group.groupId, own) { it.put(SENT, epoch) }
        LogFile.log(TAG, "own meeting point sent")
    }

    /** Unless the user has proposed or cancelled another one meanwhile. */
    private fun changeOwn(context: Context, groupId: String, own: Meeting, what: (JSONObject) -> Unit) = change(context, groupId) { d ->
        if (own(d, own.by)?.let { it.id == own.id && it.at == own.at } == true) what(d)
    }

    /** One notification for each new point of someone else; it goes when the point does. */
    private fun tell(context: Context, group: GroupState, members: Collection<String>) {
        val data = data(context, group.groupId)
        val now = System.currentTimeMillis()
        val told = data.optJSONObject(TOLD) ?: JSONObject()
        val m = newest(data, group.memberId, members)?.takeIf { it.live(now) && data.optString(HIDDEN) != it.id }
        if (m == null || m.by == group.memberId) return forget(context, group.groupId)
        if (told.has(m.id)) return
        change(context, group.groupId) { d ->
            // Kept until their end: the same point can come again, sent with a newer key.
            val kept = JSONObject()
            told.keys().forEach { if (told.getLong(it) > now) kept.put(it, told.getLong(it)) }
            d.put(TOLD, kept.put(m.id, m.until))
        }
        val account = group.members.firstOrNull { it.id.equals(m.by, ignoreCase = true) }?.account
        val mine = group.members.firstOrNull { it.id.equals(group.memberId, ignoreCase = true) }?.account
        // The user's own other phone.
        if (!account.isNullOrEmpty() && account == mine) return forget(context, group.groupId)
        notify(context, group.groupId, group.name, m, nameOf(m, account), now)
        LogFile.log(TAG, "new meeting point: told")
    }

    private fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** Without the permission Android drops it; the map still shows the point. */
    private fun notify(context: Context, groupId: String, groupName: String, m: Meeting, name: String, nowMs: Long) {
        val nm = manager(context)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.meet_channel), NotificationManager.IMPORTANCE_DEFAULT))
        // The map is behind the direction screen.
        val open = TaskStackBuilder.create(context)
            .addNextIntent(Intent(context, MapActivity::class.java))
            .addNextIntent(DirectionTarget.Meeting(groupId, m.id).intent(context))
            .getPendingIntent(groupId.hashCode(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = context.getString(R.string.meet_notif_text, groupName, MemberWords(context).formatClock(m.until))
        nm.notify(
            groupId, NOTIF_ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setContentTitle(context.getString(R.string.meet_notif_title, name))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(R.drawable.ic_meet)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(m.until - nowMs)
                .build(),
        )
    }

    /** Takes the notification of a group away: its point is over, or the group is no longer on this phone. */
    fun forget(context: Context, groupId: String) = manager(context).cancel(groupId, NOTIF_ID)
}
