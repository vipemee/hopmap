package io.github.vipemee.hopmap.ui

import android.app.Activity
import android.view.View
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.GroupSync
import io.github.vipemee.pond.GroupView
import io.github.vipemee.pond.pond
import io.github.vipemee.pond.ui.button
import io.github.vipemee.pond.ui.label
import java.lang.ref.WeakReference

/** HopMap's part of a group's card (the screen itself is pond-kit's): sharing, and which group the map shows. */
object GroupCard {
    fun rows(activity: Activity, group: GroupView): List<View> {
        askToShare(activity)
        val share = SwitchCompat(activity).apply {
            setText(R.string.group_share_switch)
            textSize = 16f
            isChecked = SecureStore.isGroupSharingEnabled(activity, group.id)
            setOnCheckedChangeListener { _, on -> GroupSync.setSharing(activity, group.id, on) }
        }
        val map = when {
            activity.pond.views.count { it.joined } < 2 -> null
            GroupSync.active(activity)?.id == group.id -> activity.label(activity.getString(R.string.group_on_map), muted = true)
            else -> activity.button(activity.getString(R.string.group_show_on_map), outlined = true) {
                SecureStore.saveActiveGroup(activity, group.id)
                activity.pond.changed()
            }
        }
        return listOfNotNull(share, map)
    }

    private var asking: WeakReference<Activity>? = null

    /** Joining or creating a group shares nothing: the question is asked once for each group. */
    fun askToShare(activity: Activity) {
        if (asking?.get()?.let { !it.isDestroyed } == true) return
        val group = activity.pond.views.firstOrNull { it.joined && it.name.isNotEmpty() && !SecureStore.wasSharingAsked(activity, it.id) } ?: return
        asking = WeakReference(activity)
        fun answer(share: Boolean) {
            asking = null
            GroupSync.setSharing(activity, group.id, share)
            activity.pond.changed() // draws the switch
            askToShare(activity)
        }
        activity.window.decorView.post {
            if (activity.isFinishing || activity.isDestroyed) return@post
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.group_share_ask_title)
                .setMessage(activity.getString(R.string.group_share_ask_msg, group.name))
                .setPositiveButton(R.string.group_share_yes) { _, _ -> answer(true) }
                .setNegativeButton(R.string.group_share_not_now) { _, _ -> answer(false) }
                .setCancelable(false)
                .show()
        }
    }
}
