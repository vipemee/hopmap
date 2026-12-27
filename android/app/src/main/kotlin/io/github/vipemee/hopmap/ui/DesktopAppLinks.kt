package io.github.vipemee.hopmap.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import io.github.vipemee.hopmap.R

/**
 * DL: where to get the desktop app. It is installed on a computer while this is read on a phone, so each address is shown as
 * selectable text that can be typed, and can be copied, sent through the share sheet or opened. HopMap itself fetches nothing:
 * only an app the user picks (browser, messaging) goes on the network. Everything is stacked, for large fonts and landscape.
 */
object DesktopAppLinks {

    /** The full address of one shown without its scheme. */
    fun url(address: String): String = "https://$address"

    fun view(activity: Activity): LinearLayout {
        val dp = activity.resources.displayMetrics.density
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun row() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = (8 * dp).toInt() }
        fun text(value: String, size: Float, bold: Boolean = false, address: Boolean = false) = box.addView(TextView(activity).apply {
            text = value; textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            if (address) { typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true) }
        }, row())
        fun button(res: Int, description: String?, tap: () -> Unit) =
            box.addView(MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(res); description?.let { contentDescription = it }; setOnClickListener { tap() }
            }, row())
        fun link(label: Int, address: Int) {
            val shown = activity.getString(address)
            val name = activity.getString(label)
            text(name, 16f, bold = true)
            text(shown, 16f, address = true)
            button(R.string.desktop_open, activity.getString(R.string.desktop_open) + ": " + name) { open(activity, url(shown)) }
            button(R.string.desktop_copy, activity.getString(R.string.desktop_copy) + ": " + name) { copy(activity, name, url(shown)) }
        }
        text(activity.getString(R.string.desktop_get_title), 18f, bold = true)
        text(activity.getString(R.string.desktop_get_text), 14f)
        link(R.string.desktop_releases_label, R.string.desktop_releases_address)
        link(R.string.desktop_project_label, R.string.desktop_project_address)
        button(R.string.desktop_send, null) { send(activity) }
        return box
    }

    /** The same block where there is only room for a button (guided tour, About). */
    fun show(activity: Activity) {
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val content = view(activity).apply { setPadding(pad, pad / 2, pad, 0) }
        AlertDialog.Builder(activity)
            .setView(ScrollView(activity).apply { addView(content) })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun open(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.desktop_no_app, Toast.LENGTH_LONG).show()
        }
    }

    private fun copy(context: Context, label: String, url: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, url))
        // Android 13 and later shows its own confirmation.
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.desktop_copied, Toast.LENGTH_SHORT).show()
    }

    private fun send(context: Context) {
        val message = context.getString(
            R.string.desktop_send_text,
            url(context.getString(R.string.desktop_releases_address)),
            url(context.getString(R.string.desktop_project_address)),
        )
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, message)
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.desktop_send)))
    }
}
