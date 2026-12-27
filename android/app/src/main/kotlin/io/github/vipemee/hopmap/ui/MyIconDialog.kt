package io.github.vipemee.hopmap.ui

import android.app.Activity
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.pond.ui.AnimalStyles

/**
 * U7-2: "My icon". The eight looks drawn exactly as on the map (same bitmaps), name, a word (not only a colour) for the current one,
 * the ones already used by somebody else in the group greyed and not selectable. The choice is stored on the phone and applies at once.
 */
object MyIconDialog {
    fun show(activity: Activity, onChanged: () -> Unit) {
        val density = activity.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val gid = GroupSync.active(activity)?.id ?: ""
        val table = if (gid.isEmpty()) emptyMap() else SecureStore.loadMemberStyles(activity, gid)
        val taken = StyleAssignment.takenByOthers(table)
        val current = SecureStore.loadOwnStyle(activity)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, pad / 2) }
        val dialog = AlertDialog.Builder(activity).setTitle(R.string.set_my_icon).setView(android.widget.ScrollView(activity).apply { addView(box) })
            .setNegativeButton(android.R.string.cancel, null).create()
        for (i in AnimalStyles.STYLES.indices) {
            val isTaken = i in taken && i != current
            val line = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (56 * density).toInt()
                alpha = if (isTaken) 0.45f else 1f
            }
            line.addView(ImageView(activity).apply { setImageBitmap(AnimalStyles.bitmap(i, density * 1.2f, dimmed = isTaken)) })
            val name = activity.getString(AnimalStyles.style(i).nameRes)
            val note = when {
                i == current -> activity.getString(R.string.my_icon_current)
                isTaken -> activity.getString(R.string.my_icon_taken)
                else -> ""
            }
            val label = TextView(activity).apply {
                text = if (note.isEmpty()) name else "$name - $note"
                textSize = 16f
                setPadding(pad / 2, 0, 0, 0)
            }
            line.addView(label)
            line.contentDescription = if (note.isEmpty()) name else "$name, $note"
            if (isTaken) line.isEnabled = false else {
                line.isClickable = true; line.isFocusable = true
                line.setOnClickListener {
                    SecureStore.saveOwnStyle(activity, i)
                    dialog.dismiss()
                    onChanged()
                }
            }
            box.addView(line)
        }
        if (gid.isNotEmpty() && !StyleAssignment.isGranted(current, table)) {
            val seen = table[StyleKeys.SELF] ?: current
            box.addView(TextView(activity).apply { text = activity.getString(R.string.my_icon_not_granted, activity.getString(AnimalStyles.style(seen).nameRes)); textSize = 13f; setPadding(0, pad / 2, 0, 0) })
        }
        box.addView(TextView(activity).apply { setText(R.string.my_icon_note); textSize = 13f; setPadding(0, pad / 2, 0, 0) })
        dialog.show()
    }
}
