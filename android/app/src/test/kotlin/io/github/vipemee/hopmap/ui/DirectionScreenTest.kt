package io.github.vipemee.hopmap.ui

import android.content.Intent
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupPositions
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.group.MeetingPoints
import io.github.vipemee.hopmap.group.OtherPhone
import io.github.vipemee.hopmap.group.position
import io.github.vipemee.hopmap.group.together
import io.github.vipemee.pond.Pond
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Instant

/** GT: the arrow screen with a target, without its map (native code) nor any sensor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HopMapOnMemory::class)
class DirectionScreenTest {
    private val app: HopMapOnMemory get() = ApplicationProvider.getApplicationContext()
    private var screen: ActivityController<ReturnActivity>? = null

    private fun open(target: DirectionTarget): ReturnActivity {
        shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        SecureStore.saveOwnLastPosition(app, position(Instant.now().toString(), 2.0))
        val intent: Intent = target.intent(app)
        return Robolectric.buildActivity(ReturnActivity::class.java, intent).also { screen = it }.create().start().resume().get()
    }

    /** As the other tests wait, with the clock of the simulated phone going on: the screen reads the group at its own pace. */
    private fun waitFor(what: String, condition: () -> Boolean) = io.github.vipemee.hopmap.group.waitFor(what) {
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        condition()
    }

    @After fun close() {
        screen?.pause()?.stop()?.destroy()
    }

    private fun views(a: ReturnActivity): List<View> = ArrayList<View>().also { all ->
        fun walk(v: View) {
            all.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(a.findViewById(android.R.id.content))
    }

    private fun texts(a: ReturnActivity) = views(a).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
    private fun spoken(a: ReturnActivity) = views(a).mapNotNull { it.contentDescription?.toString() }.joinToString()

    @Test fun aPointOfTheMapWithoutAnyAccount() {
        val a = open(DirectionTarget.Point(48.85, 2.01))
        waitFor("distance") { "732 m" in texts(a) }
        assertEquals("Direction to the point", a.title.toString())
        // No compass in the simulated phone: it says so, and TalkBack gets a round distance.
        assertTrue(spoken(a), "750 m" in spoken(a) && "Walk a few steps" in spoken(a))
        val menu: Menu = android.widget.PopupMenu(a, View(a)).menu
        a.onCreateOptionsMenu(menu)
        assertEquals("no GPX of a way back", 1, menu.size())
    }

    @Config(qualifiers = "fr-land")
    @Test fun inLandscapeAndAfterARecreation() {
        val a = open(DirectionTarget.Point(48.85, 2.01))
        waitFor("distance") { "732 m" in texts(a) }
        val kept = android.os.Bundle()
        screen!!.saveInstanceState(kept).pause().stop().destroy()
        val again = Robolectric.buildActivity(ReturnActivity::class.java, a.intent).also { screen = it }.create(kept).start().resume().get()
        waitFor("distance again") { "732 m" in texts(again) }
        assertEquals("Direction du point choisi", again.title.toString())
    }

    @Test fun atThePoint() {
        val a = open(DirectionTarget.Point(48.85, 2.0))
        waitFor("arrival") { "You are at the point." in texts(a) }
        assertTrue("You are at the point." in spoken(a))
    }

    @Test fun aParkingThatIsNotKnown() {
        val a = open(DirectionTarget.Parking)
        waitFor("message") { "No parking is known any more." in texts(a) }
    }

    @Test fun aMemberWhoMovesThenStopsSharing() {
        val bob = Pond(OtherPhone(app.server))
        val id = app.together(bob)
        SecureStore.saveMapPollMs(app, 50L)
        val folder = bob.views.single().folder
        val file = GroupPositions.file(folder, bob.views.single().memberId)
        fun sends(lon: Double) = bob.cloud!!.put(file, GroupPositions.seal(bob.messages(id)!!, position(Instant.now().toString(), lon), 512))
        sends(2.01)
        val a = open(DirectionTarget.Member(id, "bob", "Bob"))
        assertEquals("Direction to Bob", a.title.toString())
        waitFor("distance") { "732 m" in texts(a) }
        assertTrue("the age: ${texts(a)}", texts(a).any { it.startsWith("Position from ") })
        assertFalse("not sharing: nothing is asked", app.server.files.keys.any { "/watch/" in it })
        sends(2.02)
        waitFor("the new place") { "1.5 km" in texts(a) }
        bob.cloud!!.delete(file)
        waitFor("gone") { texts(a).any { it.startsWith("Bob no longer shares a position") } }
        assertFalse(texts(a).any { it.endsWith(" km") })
        sends(2.01)
        waitFor("back") { "732 m" in texts(a) }
    }

    @Test fun aMeetingPointThatIsCancelledMeanwhile() {
        val bob = Pond(OtherPhone(app.server))
        val id = app.together(bob)
        SecureStore.saveMapPollMs(app, 50L)
        val by = bob.views.single().memberId
        val now = System.currentTimeMillis()
        fun sends(cancelled: Boolean, at: Long) = bob.cloud!!.put(
            MeetingPoints.file(bob.views.single().folder, by),
            MeetingPoints.seal(bob.messages(id)!!, MeetingPoints.Meeting("m", at, now + 3_600_000L, 48.85, 2.01, "Bob", cancelled, by), 512),
        )
        sends(false, now)
        val a = open(DirectionTarget.Meeting(id, "m"))
        waitFor("distance") { "732 m" in texts(a) }
        assertTrue("${texts(a)}", texts(a).any { it.startsWith("Proposed by Bob at ") && it.endsWith("Family") })
        sends(true, now + 1)
        waitFor("over") { texts(a).any { it.startsWith("This meeting point is over") } }
        assertFalse("732 m" in texts(a))
    }
}
