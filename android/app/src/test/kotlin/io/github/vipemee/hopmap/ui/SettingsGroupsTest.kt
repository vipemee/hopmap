package io.github.vipemee.hopmap.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.MvSettings
import io.github.vipemee.hopmap.group.HopMapOnMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OC7: the reference values are in closed blocks; none of them is lost. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HopMapOnMemory::class)
class SettingsGroupsTest {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    @Test fun `closed blocks that hold every value, and what was set is shown`() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        MvSettings.put(app, MvSettings.VEHICLE_LOST_MIN, 47f)
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val views = all(a.findViewById(R.id.llLocationSettings))
        val titles = MvSettings.Group.entries.map { a.getString(it.title) }
        val buttons = titles.map { t -> views.filterIsInstance<Button>().single { it.text.startsWith("$t:") } }
        val blocks = buttons.map { b -> (b.parent as ViewGroup).let { it.getChildAt(it.indexOfChild(b) + 1) as ViewGroup } }
        assertTrue("all closed", blocks.all { it.visibility == View.GONE })
        val labels = blocks.flatMap { all(it) }.filterIsInstance<TextView>().map { it.text.toString() }
        for (s in MvSettings.ALL) assertTrue(s.key, a.getString(s.label) in labels)
        assertTrue("${blocks.map { b -> all(b).count { it is EditText } }}", blocks.sumOf { b -> all(b).count { it is EditText } } > 200)
        assertEquals("the field keeps what was set", 1, blocks.flatMap { all(it) }.filterIsInstance<EditText>().count { it.text.toString() == "47" })
        buttons[0].performClick()
        assertEquals(View.VISIBLE, blocks[0].visibility)
        assertTrue(buttons[0].text.contains("hide"))
        assertTrue("the others stay closed", blocks.drop(1).all { it.visibility == View.GONE })
    }
}
