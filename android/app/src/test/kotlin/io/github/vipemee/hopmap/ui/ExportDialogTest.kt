package io.github.vipemee.hopmap.ui

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.group.HopMapOnMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** R6: the export window when its content is higher than the screen (a large font). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = HopMapOnMemory::class, qualifiers = "w360dp-h640dp-mdpi")
class ExportDialogTest {
    @Test fun `with a large font the choices scroll and the buttons stay on the screen`() {
        RuntimeEnvironment.setFontScale(2f)
        val screen = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        screen.findViewById<View>(R.id.btnExportBackup).performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val root = dialog.window!!.decorView as ViewGroup
        // Text is measured too small here (no real font), so the lack of room comes from a low window.
        root.measure(View.MeasureSpec.makeMeasureSpec(340, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        for (which in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE)) {
            val b = dialog.getButton(which)
            val r = Rect(0, 0, b.width, b.height)
            root.offsetDescendantRectToMyCoords(b, r)
            assertTrue("button at $r in ${root.height}", b.height >= 36 && r.bottom <= root.height)
        }
        val boxes = ArrayList<CheckBox>()
        fun walk(v: View) { if (v is CheckBox) boxes.add(v); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(root)
        assertEquals(7, boxes.size)
        val scroll = generateSequence(boxes[0].parent) { it.parent }.first { it is ScrollView } as ScrollView
        assertTrue("room for the choices: ${scroll.height}", scroll.height > 100)
        assertTrue("the rest can be reached", scroll.canScrollVertically(1))
    }
}
