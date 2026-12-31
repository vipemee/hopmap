package io.github.vipemee.hopmap.group

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.MeetingPoints.Meeting
import io.github.vipemee.hopmap.sync.WatchChecker
import io.github.vipemee.hopmap.sync.WatchRequest
import io.github.vipemee.pond.Confinement
import io.github.vipemee.pond.Pond
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** GT5: meeting points between HopMap (alice) and other phones, on a server in memory: real MLS, real files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HopMapOnMemory::class)
class MeetingPhonesTest {
    private val app: HopMapOnMemory get() = ApplicationProvider.getApplicationContext()
    private val server get() = app.server
    private val alice get() = app.pond
    private val bob by lazy { Pond(OtherPhone(server)) }
    private val hour = 3_600_000L

    private val group get() = GroupSync.joined(app).single()
    private val Pond.id get() = views.single().memberId
    private fun mine(id: String) = MeetingPoints.file("alice:HopMap/$id", alice.views.first { it.id == id }.memberId)
    private fun shown() = MeetingSync.shown(app, group)
    private fun round() = background { GroupSync.round(app) }
    private fun propose(lon: Double = 2.35) = background { MeetingSync.propose(app, group, 48.85, lon) }
    private fun notifications(): List<Notification> =
        shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).allNotifications.filter { it.channelId == "meeting_point" }

    private fun meeting(from: Pond, id: String, lon: Double = 3.0, at: Long = System.currentTimeMillis(), until: Long = at + hour, cancelled: Boolean = false) =
        Meeting(id, at, until, 48.0, lon, null, cancelled, from.id)

    private fun sends(from: Pond, m: Meeting, member: String = from.id) = from.views.single().let {
        from.cloud!!.put(MeetingPoints.file(it.folder, member), MeetingPoints.seal(from.messages(it.id)!!, m, 512))
    }

    private fun reads(phone: Pond): Meeting? = phone.views.single().let { g ->
        val known = LinkedHashMap<String, GroupPositions.Read>()
        MeetingPoints.read(phone.cloud!!, phone.messages(g.id)!!, g.folder, g.memberId, known, System.currentTimeMillis())
        MeetingPoints.newest(MeetingPoints.of(known, g.members.map { it.id }))
    }

    private fun third(id: String): Pond = Pond(OtherPhone(server)).also { carol ->
        carol.signedIn(account("carol"))
        alice.now { invite(id, "carol") }
        carol.now { join(invitations().single()) }
        assertNull(alice.syncNow())
        assertNull(carol.syncNow())
        assertNull(bob.syncNow())
    }

    @Test fun aPointGoesToTheGroupWithoutAnyPosition() {
        val id = app.together(bob)
        SecureStore.saveOwnLastPosition(app, position("2026-12-31T10:00:00.000Z", 9.0))
        SecureStore.saveOwnUsername(app, "Alix")
        // A group made by an earlier version has no such folder yet.
        server.made.removeIf { it.endsWith("/meet") }
        assertTrue(propose(2.35))
        assertFalse(SecureStore.isGroupSharingEnabled(app, id))
        assertTrue(server.files.keys.none { "/pos/" in it || "/watch/" in it })
        val sent = String(server.files[mine(id)]!!, Charsets.ISO_8859_1)
        assertFalse("2.35" in sent || "Alix" in sent || "meet" in sent)
        val seen = reads(bob)!!
        assertEquals(2.35, seen.lon, 0.0)
        assertEquals("Alix", seen.name)
        assertEquals(alice.id, seen.by)
        assertEquals("three hours, a setting", 3 * hour, seen.until - seen.at)
        assertTrue(shown()!!.own && shown()!!.sent)
        assertTrue("none for the sender", notifications().isEmpty())
        // Nothing is written again while nothing changes.
        val file = server.files[mine(id)]
        assertNull(round())
        assertTrue(file === server.files[mine(id)])
        // Taken back: for everyone.
        assertTrue(background { MeetingSync.cancel(app, group) })
        assertNull(shown())
        assertTrue(reads(bob)!!.cancelled)
    }

    @Test fun aPointIsToldOnce() {
        app.together(bob)
        val m = meeting(bob, "m1")
        sends(bob, m)
        assertNull(round())
        assertEquals("bob", shown()!!.name)
        assertEquals(1, notifications().size)
        val open = shadowOf(notifications().single().contentIntent)
        assertEquals(io.github.vipemee.hopmap.ui.ReturnActivity::class.java.name, open.savedIntents.last().component!!.className)
        assertTrue("no place in the intent", open.savedIntents.last().extras!!.keySet().none { it == "lat" || it == "lon" })
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll()
        // The same one sent again (new key), then a second round.
        sends(bob, m)
        assertNull(round())
        assertNull(round())
        assertTrue(notifications().isEmpty())
        assertNotNull(shown())
        // It is no member on the map, and no request.
        assertEquals(0, GroupSync.positions(app, group).length())
        // A new one is told, and its notification goes with it.
        sends(bob, meeting(bob, "m2", at = m.at + 1))
        assertNull(round())
        assertEquals(1, notifications().size)
        sends(bob, meeting(bob, "m2", at = m.at + 2, cancelled = true))
        assertNull(round())
        assertTrue(notifications().isEmpty())
        assertNull(shown())
    }

    @Test fun theNewestReplacesAndTheOlderDoesNotComeBack() {
        val id = app.together(bob)
        val carol = third(id)
        assertTrue(propose())
        val first = shown()!!.meeting
        sends(bob, meeting(bob, "b", at = first.at + 1))
        assertNull(round())
        assertEquals("b", shown()!!.meeting.id)
        assertTrue("the own point is given up", mine(id) !in server.files)
        sends(carol, meeting(carol, "older", at = first.at, until = first.at + 9 * hour))
        sends(bob, meeting(bob, "b", at = first.at + 2, until = first.at + 9 * hour, cancelled = true))
        assertNull(round())
        assertNull(shown())
        // And a new one of this phone wins over both, even with a slow clock.
        assertTrue(propose(5.0))
        assertEquals(5.0, shown()!!.meeting.lon, 0.0)
    }

    @Test fun aPointWrittenInTheNameOfAnotherIsRefused() {
        val id = app.together(bob)
        val carol = third(id)
        sends(carol, meeting(carol, "forged"), member = bob.id)
        assertNull(round())
        assertNull(shown())
        assertTrue(notifications().isEmpty())
        server.cloud("bob", Confinement("HopMap") { listOf(id) }).put("${bob.views.single().folder}/meet/${bob.id}.bin", "garbage".toByteArray())
        assertNull(round())
        assertNull(shown())
    }

    @Test fun hiddenOnThisPhoneOnly() {
        app.together(bob)
        sends(bob, meeting(bob, "m1"))
        assertNull(round())
        background { MeetingSync.hide(app, group, "m1") }
        assertNull(shown())
        assertTrue(notifications().isEmpty())
        assertTrue(server.files.keys.any { it.endsWith("/meet/${bob.id}.bin") })
        sends(bob, meeting(bob, "m2", at = System.currentTimeMillis() + 1))
        assertNull(round())
        assertEquals("m2", shown()!!.meeting.id)
    }

    @Test fun withoutNetworkItGoesLaterAndANewcomerReadsIt() {
        val id = app.together(bob)
        server.offline = true
        assertFalse(propose())
        assertFalse(shown()!!.sent)
        server.offline = false
        assertNull(round())
        assertTrue(shown()!!.sent)
        val carol = third(id)
        assertNull(round())
        assertEquals(2.35, reads(carol)!!.lon, 0.0)
    }

    @Test fun itEndsByItself() {
        val id = app.together(bob)
        MvSettings.put(app, MvSettings.MEET_HOURS, 0.0001f) // 0.36 s
        propose()
        waitFor("the end") { shown() == null }
        assertNull(round())
        assertTrue(mine(id) !in server.files)
        sends(bob, meeting(bob, "past", at = System.currentTimeMillis() - 2 * hour))
        assertNull(round())
        assertNull(shown())
        assertTrue(notifications().isEmpty())
    }

    @Test fun signingOutTakesItAwayAndLeavingForgetsIt() {
        val id = app.together(bob)
        assertTrue(propose())
        val file = mine(id)
        var done = false
        alice.signOut { done = true }
        waitFor("signed out") { done }
        assertTrue(file !in server.files)
        alice.signedIn(account("alice"))
        waitFor("groups looked for") { GroupSync.known(app) }
        // Still valid: the others get it back.
        assertNull(round())
        assertTrue(file in server.files)
        sends(bob, meeting(bob, "m", at = System.currentTimeMillis() + 1))
        assertNull(round())
        assertEquals(1, notifications().size)
        alice.now { leave(id) }
        waitFor("forgotten") { notifications().isEmpty() }
        assertTrue(MeetingSync.shown(app).isEmpty())
    }

    @Test fun deletingTheTraceLeavesTheMeetingPoint() {
        app.together(bob)
        assertTrue(propose())
        SecureStore.clearOwnTrace(app)
        assertNull(round())
        assertNotNull(shown())
        assertNotNull(reads(bob))
    }

    /** beta52 and older read `pos/` and `watch/` only, with the code called here. */
    @Test fun anEarlierVersionSeesNoMemberAndNoRequest() {
        app.together(bob)
        assertTrue(propose())
        val g = bob.views.single()
        val known = LinkedHashMap<String, GroupPositions.Read>()
        GroupPositions.read(bob.cloud!!, bob.messages(g.id)!!, g.folder, g.memberId, known)
        assertTrue(known.isEmpty())
        val r = WatchChecker.checkGroup(bob.cloud!!, g.folder, bob.messages(g.id)!!, g.memberId, 1L, WatchRequest.Params(), WatchRequest.State(), HashMap())
        assertEquals("none", r.outcome)
        assertNull(bob.syncNow())
        assertTrue(shown()!!.sent)
    }

    @Test fun aClockAheadDoesNotKeepAPointForEver() {
        val now = 1_000_000_000L
        val o = MeetingPoints.toJson(Meeting("x", now + 5 * hour, now + 8 * hour, 1.0, 2.0, null, false, "b")).put("_seen", now)
        val m = MeetingPoints.parse(o, "b")!!
        assertEquals(now, m.at)
        assertEquals(now + 3 * hour, m.until)
        assertNull("a newer format", MeetingPoints.parse(o.put("v", 2), "b"))
    }
}
