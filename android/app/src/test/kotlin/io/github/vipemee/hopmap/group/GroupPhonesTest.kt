package io.github.vipemee.hopmap.group

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.sync.GroupUsername
import io.github.vipemee.hopmap.sync.WatchChecker
import io.github.vipemee.hopmap.sync.WatchRequest
import io.github.vipemee.hopmap.ui.StyleAssignment
import io.github.vipemee.pond.Pond
import io.github.vipemee.pond.ui.GroupsActivity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** HopMap (alice) and another phone (bob) in a group of pond-kit, on a server in memory: real MLS, real files. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HopMapOnMemory::class)
class GroupPhonesTest {
    private val app: HopMapOnMemory get() = ApplicationProvider.getApplicationContext()
    private val server get() = app.server
    private val alice get() = app.pond
    private val bob by lazy { Pond(OtherPhone(server)) }

    private val Pond.id get() = views.single().memberId
    private fun mine(id: String) = GroupPositions.file("alice:HopMap/$id", alice.views.first { it.id == id }.memberId)
    private fun theirs(id: String) = GroupPositions.file("alice:HopMap/$id", bob.id)

    private fun together(): String {
        alice.signedIn(account("alice"))
        bob.signedIn(account("bob"))
        val id = alice.now { create("Family") }
        alice.now { invite(id, "bob") }
        bob.now { join(invitations().single()) }
        assertNull(alice.syncNow())
        assertNull(bob.syncNow())
        assertEquals("the received folder is in the app's own", "HopMap/$id", bob.views.single().folder)
        SecureStore.saveSharingActive(app, true)
        return id
    }

    private fun reads(phone: Pond, id: String): Map<String, GroupPositions.Read> = LinkedHashMap<String, GroupPositions.Read>().also {
        GroupPositions.read(phone.cloud!!, phone.messages(id)!!, phone.views.single().folder, phone.id, it)
    }

    private fun bobSends(id: String, text: String, member: String = bob.id) =
        bob.cloud!!.put(GroupPositions.file(bob.views.single().folder, member), GroupPositions.seal(bob.messages(id)!!, text, 512))

    private fun round() = background { GroupSync.round(app) }
    private fun shown() = GroupSync.positions(app, GroupSync.active(app)!!).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun longitude(position: JSONObject) = position.getJSONObject("geometry").getJSONArray("coordinates").getDouble(0)

    private fun <T : View> all(root: View, type: Class<T>): List<T> = ArrayList<T>().also { found ->
        fun walk(v: View) {
            if (type.isInstance(v)) found.add(type.cast(v)!!)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    private fun answer(button: Int) {
        waitFor("the question") { ShadowDialog.getLatestDialog()?.isShowing == true }
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun nothingIsSentBeforeTheUserAgrees() {
        val id = together()
        SecureStore.saveOwnLastPosition(app, position("2026-12-27T10:00:00.000Z"))
        assertNull(GroupSync.publish(app, position("2026-12-27T10:00:00.000Z")))
        assertNull(round())
        assertTrue(server.files.keys.none { "/pos/" in it })
        // Agreeing sends the last known position at once.
        GroupSync.setSharing(app, id, true)
        waitFor("position") { mine(id) in server.files }
        assertEquals(1, reads(bob, id).size)
        // The switch takes it away.
        GroupSync.setSharing(app, id, false)
        waitFor("withdrawn") { mine(id) !in server.files }
        assertNull(GroupSync.publish(app, position("2026-12-27T10:05:00.000Z")))
        assertTrue(mine(id) !in server.files)
    }

    @Test fun twoPhonesSeeEachOther() {
        val id = together()
        SecureStore.setGroupSharingEnabled(app, id, true)
        SecureStore.saveOwnUsername(app, "Alix")
        SecureStore.saveOwnStyle(app, 3)
        assertNull(GroupSync.publish(app, position("2026-12-27T10:00:00.000Z", 2.0)))
        val sent = String(server.files[mine(id)]!!, Charsets.ISO_8859_1)
        assertFalse("coordinates" in sent || "Alix" in sent)
        val seen = JSONObject(reads(bob, id).values.single().position!!)
        assertEquals(2.0, longitude(seen), 0.0)
        assertEquals("Alix", GroupUsername.read(seen.getJSONObject("properties")))
        assertEquals(3, seen.getJSONObject("properties").getInt(StyleAssignment.PROP_STYLE))

        bobSends(id, position("2026-12-27T10:01:00.000Z", 3.0))
        assertNull(round())
        assertEquals(3.0, longitude(shown().single()), 0.0)
        assertEquals(bob.id, shown().single().getJSONObject("properties").getString(GroupPositions.SENDER))
        // The key of the message is gone; what was read of it is kept.
        assertNull(round())
        assertEquals(3.0, longitude(shown().single()), 0.0)
        // This phone's own position is the local one.
        SecureStore.saveOwnLastPosition(app, position("2026-12-27T10:02:00.000Z", 4.0))
        assertEquals(setOf(3.0, 4.0), shown().map { longitude(it) }.toSet())
    }

    @Test fun aPositionWrittenByAnotherMemberIsRefusedAndTheLastGoodOneStays() {
        val id = together()
        val carol = Pond(OtherPhone(server)).also { it.signedIn(account("carol")) }
        alice.now { invite(id, "carol") }
        carol.now { join(invitations().single()) }
        assertNull(alice.syncNow())
        assertNull(carol.syncNow())
        assertNull(bob.syncNow())
        bobSends(id, position("2026-12-27T10:00:00.000Z", 3.0))
        bobSends(id, position("2026-12-27T11:00:00.000Z", 9.0), carol.id)
        assertNull(round())
        assertEquals(3.0, longitude(shown().single()), 0.0) // bob's own, nothing in the name of carol
        carol.cloud!!.put(GroupPositions.file(carol.views.single().folder, bob.id), GroupPositions.seal(carol.messages(id)!!, position("2026-12-27T12:00:00.000Z", 9.0), 512))
        assertNull(round())
        assertEquals(3.0, longitude(shown().single()), 0.0)
        server.cloud("bob", io.github.vipemee.pond.Confinement("HopMap") { listOf(id) }).put("$id/pos/${bob.id}.bin", "garbage".toByteArray())
        assertNull(round())
        assertEquals(3.0, longitude(shown().single()), 0.0)
        // Sharing switched off on bob's phone: gone from the map.
        server.files.remove(theirs(id))
        server.files.remove(GroupPositions.file("alice:HopMap/$id", carol.id))
        assertNull(round())
        assertTrue(shown().isEmpty())
    }

    @Test fun anOlderPositionIsNotSentAgainNorAnyWhileRecordingIsOff() {
        val id = together()
        SecureStore.setGroupSharingEnabled(app, id, true)
        GroupSync.publish(app, position("2026-12-27T10:05:00.000Z"))
        val sent = server.files[mine(id)]
        assertNotNull(sent)
        GroupSync.publish(app, position("2026-12-27T10:00:00.000Z"))
        assertSame(sent, server.files[mine(id)])
        SecureStore.saveSharingActive(app, false)
        GroupSync.publish(app, position("2026-12-27T11:00:00.000Z"), always = true)
        assertSame(sent, server.files[mine(id)])
    }

    @Test fun aGroupThatFailsDoesNotStopTheOthers() {
        val family = together()
        val work = alice.now { create("Work") }
        for (id in listOf(family, work)) SecureStore.setGroupSharingEnabled(app, id, true)
        for ((broken, other) in listOf(family to work, work to family)) {
            server.broken = "HopMap/$broken"
            val before = server.files[mine(other)]
            assertNotNull(background { GroupSync.roundAndPublish(app, position("2026-12-27T10:00:00.000Z"), always = true) })
            assertNotNull(server.files[mine(other)])
            assertTrue(before !== server.files[mine(other)])
        }
    }

    @Test fun aNewcomerGetsTheLastPositionAtOnce() {
        val id = together()
        SecureStore.setGroupSharingEnabled(app, id, true)
        SecureStore.saveOwnLastPosition(app, position("2026-12-27T10:00:00.000Z", 5.0))
        GroupSync.publish(app, position("2026-12-27T10:00:00.000Z", 5.0))
        val sent = server.files[mine(id)]
        val carol = Pond(OtherPhone(server)).also { it.signedIn(account("carol")) }
        alice.now { invite(id, "carol") }
        carol.now { join(invitations().single()) }
        assertNull(alice.syncNow())
        waitFor("sent again") { server.files[mine(id)] !== sent }
        assertNull(carol.syncNow())
        assertEquals(5.0, longitude(JSONObject(reads(carol, id)[alice.id]!!.position!!)), 0.0)
    }

    @Test fun withoutNetworkThePositionIsTakenAwayLater() {
        val id = together()
        SecureStore.setGroupSharingEnabled(app, id, true)
        GroupSync.publish(app, position("2026-12-27T10:00:00.000Z"))
        server.offline = true
        assertNotNull(GroupSync.publish(app, position("2026-12-27T10:01:00.000Z")))
        SecureStore.setGroupSharingEnabled(app, id, false)
        background { GroupSync.withdraw(app) }
        assertTrue(mine(id) in server.files)
        assertEquals(setOf(id), SecureStore.loadPositionsToRemove(app))
        assertNotNull(round())
        server.offline = false
        assertNull(round())
        assertTrue(mine(id) !in server.files)
        assertTrue(SecureStore.loadPositionsToRemove(app).isEmpty())
    }

    @Test fun theMapShowsTheChosenGroup() {
        val family = together()
        val work = alice.now { create("Work") }
        assertEquals(family, GroupSync.active(app)!!.id)
        SecureStore.saveActiveGroup(app, work)
        bobSends(family, position("2026-12-27T10:01:00.000Z", 3.0))
        assertNull(round())
        assertTrue(shown().isEmpty())
        SecureStore.saveActiveGroup(app, family)
        assertNull(round())
        assertEquals(3.0, longitude(shown().single()), 0.0)
        // The chosen one is deleted: the other one is shown.
        SecureStore.saveActiveGroup(app, work)
        alice.now { leave(work) }
        assertEquals(family, GroupSync.active(app)!!.id)
    }

    @Test fun aMemberAsksForFastUpdatesAndNobodyElseCan() {
        val id = together()
        val now = System.currentTimeMillis()
        val request = WatchRequest.build("r1", now, now + 600_000L, "member").toByteArray()
        val watch = "${bob.views.single().folder}/watch"
        val tags = HashMap<String, String>()
        fun check(s: WatchRequest.State = WatchRequest.State()) = alice.views.single().let {
            WatchChecker.checkGroup(alice.cloud!!, it.folder, alice.messages(id)!!, it.memberId, now, WatchRequest.Params(), s, tags)
        }
        assertEquals("none", check().outcome)
        bob.cloud!!.put("$watch/${"ab".repeat(16)}.bin", bob.messages(id)!!.encryptApplicationMessage(request))
        assertFalse(check().granted)
        bob.cloud!!.put("$watch/${bob.id}.bin", bob.messages(id)!!.encryptApplicationMessage(request))
        val r = check()
        assertTrue(r.granted)
        assertEquals(now + 600_000L, r.state.leaseUntil)
        assertEquals("none", check(r.state).outcome) // the same file is not read twice
        // R3: nor after the end of the process, when the tags are read back (an MLS message cannot be decrypted twice).
        val stored = WatchChecker.decodeTags(WatchChecker.encodeTags(tags))
        assertEquals(tags, stored)
        tags.clear(); tags.putAll(stored)
        assertEquals("none", check(r.state).outcome)
        assertEquals(tags, WatchChecker.keepOnly(tags + ("HopMap/left/watch/x.bin" to "1"), listOf(alice.views.single().folder)))
        assertTrue(WatchChecker.decodeTags("damaged").isEmpty())
        // The other way: the open map writes the request, only in a group this phone shares with.
        val own = "alice:HopMap/$id/watch/${alice.id}.bin"
        GroupSync.requestWatch(app)
        assertTrue(own !in server.files)
        SecureStore.setGroupSharingEnabled(app, id, true)
        GroupSync.requestWatch(app)
        assertEquals(alice.id, bob.messages(id)!!.decryptWithSender(server.files[own]!!).senderId)
    }

    @Test fun theScreenAsksOnceAndShowsTheSwitch() {
        val id = together()
        SecureStore.saveOwnLastPosition(app, position("2026-12-27T10:00:00.000Z"))
        val screen = Robolectric.buildActivity(GroupsActivity::class.java).setup().get()
        fun switch() = all(screen.window.decorView, SwitchCompat::class.java).single()
        assertFalse(switch().isChecked)
        answer(AlertDialog.BUTTON_POSITIVE)
        waitFor("shared") { mine(id) in server.files }
        waitFor("switch") { switch().isChecked }
        assertTrue(all(screen.window.decorView, TextView::class.java).any { it.text.toString() == "bob" })
        switch().isChecked = false
        waitFor("withdrawn") { mine(id) !in server.files }
        assertTrue(SecureStore.wasSharingAsked(app, id))
    }

    @Config(qualifiers = "fr")
    @Test fun notNowSharesNothing() {
        val id = together()
        SecureStore.saveOwnLastPosition(app, position("2026-12-27T10:00:00.000Z"))
        val screen = Robolectric.buildActivity(GroupsActivity::class.java).setup().get()
        answer(AlertDialog.BUTTON_NEGATIVE)
        assertFalse(SecureStore.isGroupSharingEnabled(app, id))
        assertTrue(SecureStore.wasSharingAsked(app, id))
        assertTrue(all(screen.window.decorView, TextView::class.java).any { it.text.toString() == "Partager ma position avec ce groupe" })
        assertTrue(mine(id) !in server.files)
    }

    @Test fun signingOutTakesThePositionAwayAndKeepsTheSettings() {
        val id = together()
        SecureStore.setGroupSharingEnabled(app, id, true)
        GroupSync.publish(app, position("2026-12-27T10:00:00.000Z"))
        SecureStore.saveUserRetentionDays(app, 77)
        SecureStore.saveSoloMlsState(app, ByteArray(3))
        val device = SecureStore.getOrCreateMemberId(app)
        val file = mine(id)
        assertTrue(file in server.files)
        var done = false
        alice.signOut { done = true }
        waitFor("signed out") { done }
        assertTrue(file !in server.files)
        assertNull(SecureStore.loadAccount(app))
        assertNull(SecureStore.loadSoloMlsState(app))
        assertFalse(SecureStore.isSignOutPending(app))
        assertFalse(SecureStore.loadSharingActive(app))
        assertNull(GroupSync.active(app))
        assertTrue(GroupSync.sharing(app).isEmpty())
        assertTrue(SecureStore.loadPositionsToRemove(app).isEmpty())
        assertEquals(77, SecureStore.loadUserRetentionDays(app))
        assertEquals(device, SecureStore.getOrCreateMemberId(app))
    }

    private fun signOut() {
        var done = false
        alice.signOut { done = true }
        waitFor("signed out") { done }
    }

    private fun signIn(name: String) {
        alice.signedIn(account(name))
        waitFor("groups looked for") { GroupSync.known(app) }
    }

    @Test fun signingInAgainBringsTheGroupBackWithItsChoices() {
        val family = together()
        val work = alice.now { create("Work") }
        for (id in listOf(family, work)) SecureStore.setGroupSharingEnabled(app, id, id == family)
        SecureStore.saveActiveGroup(app, work)
        SecureStore.saveActiveGroup(app, family)
        SecureStore.saveMemberStyles(app, family, mapOf("bob" to 4))
        SecureStore.saveHiddenDevices(app, family, setOf("x"))
        val joinedAt = SecureStore.loadGroupJoinedAt(app, family)
        GroupSync.publish(app, position("2026-12-27T10:00:00.000Z"))
        bobSends(family, position("2026-12-27T10:01:00.000Z", 3.0))
        assertNull(round())
        val file = mine(family)
        assertTrue(file in server.files)
        signOut()
        assertTrue(file !in server.files)

        // Another account in between: its own group, its own answers.
        signIn("eve")
        assertNull(GroupSync.active(app))
        val eve = alice.now { create("Eve's") }
        SecureStore.saveActiveGroup(app, eve)
        SecureStore.setGroupSharingEnabled(app, eve, true)
        assertEquals(listOf(eve), GroupSync.sharing(app).map { it.id })
        assertNull(round())
        signOut()

        signIn("alice")
        assertEquals(family, GroupSync.active(app)!!.id)
        assertEquals(listOf(family), GroupSync.sharing(app).map { it.id })
        assertTrue(SecureStore.wasSharingAsked(app, work))
        assertEquals(mapOf("bob" to 4), SecureStore.loadMemberStyles(app, family))
        assertEquals(setOf("x"), SecureStore.loadHiddenDevices(app, family))
        assertEquals(joinedAt, SecureStore.loadGroupJoinedAt(app, family))
        assertEquals(3.0, longitude(shown().single()), 0.0)
        // Recording is off: nothing leaves until the user starts it. Then the same position goes out again.
        assertFalse(SecureStore.loadSharingActive(app))
        GroupSync.publish(app, position("2026-12-27T10:00:00.000Z"))
        assertNull(round())
        assertTrue(mine(family) !in server.files)
        SecureStore.saveSharingActive(app, true)
        assertNull(GroupSync.publish(app, position("2026-12-27T10:00:00.000Z")))
        assertEquals(1, reads(bob, family).size)
    }

    @Test fun aPositionLeftBehindIsDeletedOnceTheAccountIsBack() {
        val id = together()
        SecureStore.setGroupSharingEnabled(app, id, true)
        GroupSync.publish(app, position("2026-12-27T10:00:00.000Z"))
        val file = mine(id)
        server.offline = true
        signOut()
        server.offline = false
        assertTrue(file in server.files)
        // Not with another account, which must not forget it either.
        signIn("eve")
        assertNull(round())
        signOut()
        assertEquals(setOf(id), SecureStore.loadPositionsToRemove(app))
        // The app was stopped before the end of the sign-out.
        SecureStore.saveAccount(app, null)
        SecureStore.clearAccountData(app)
        assertEquals(setOf(id), SecureStore.loadPositionsToRemove(app))
        signIn("alice")
        assertNull(round())
        assertTrue(file !in server.files)
        assertTrue(SecureStore.loadPositionsToRemove(app).isEmpty())
    }

    @Test fun leavingForgetsTheChoices() {
        together()
        val work = alice.now { create("Work") }
        SecureStore.saveActiveGroup(app, work)
        SecureStore.setGroupSharingEnabled(app, work, true)
        alice.now { leave(work) }
        waitFor("forgotten") { !SecureStore.isGroupSharingEnabled(app, work) }
        assertFalse(SecureStore.wasSharingAsked(app, work))
        assertTrue(work !in SecureStore.loadActiveGroups(app))
        assertFalse(alice.keeps(work))
    }
}
