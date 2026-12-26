package io.github.vipemee.hopmap.ui

import android.app.Activity
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.util.LogFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** D9: the plain error line of a failed task ("That did not work: <reason>"); the reason is never empty. */
internal fun progressErrorLine(template: String, reason: String?, unknown: String = "unknown error"): String = String.format(template, reason?.takeIf { it.isNotBlank() } ?: unknown)

/**
 * D9: THE waiting indicator of every task that can take a while. A task shorter than the `progress_show_after_ms` setting
 * (default 400 ms) shows nothing; a longer one shows ONE line of plain text (from strings.xml) with a standard indeterminate
 * spinner in a small dialog, which disappears when the task ends. No percentage (the real progress is not known), no
 * decorative animation. A failure shows one plain error line. The work runs off the main thread.
 */
internal class TaskProgress(private val activity: Activity, private val scope: CoroutineScope) {

    /**
     * Runs [work] on the IO dispatcher while the indicator shows when needed, then [onDone] on the main thread; on failure
     * [onError] (default: the plain error line as a toast). With [cancellable] the dialog has a Cancel button that stops the work.
     */
    fun <T> run(
        @StringRes text: Int,
        cancellable: Boolean = false,
        work: suspend () -> T,
        onDone: (T) -> Unit = {},
        onError: (Exception) -> Unit = { fail(text, it) },
    ): Job = scope.launch(Dispatchers.Main) {
        val result = try {
            during(text, cancellable) { withContext(Dispatchers.IO) { work() } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogFile.log("Progress", "task failed: ${e.javaClass.simpleName}") // the kind only, never content
            onError(e)
            return@launch
        }
        onDone(result)
    }

    /** Shows the indicator while [block] runs in the current coroutine (any dispatcher); returns its value. */
    suspend fun <T> during(@StringRes text: Int, cancellable: Boolean = false, block: suspend () -> T): T = coroutineScope {
        val showAfter = withContext(Dispatchers.IO) { SecureStore.loadProgressShowAfterMs(activity) }
        var dialog: AlertDialog? = null
        val self = coroutineContext[Job]!!
        val timer = launch(Dispatchers.Main) {
            delay(showAfter)
            if (!activity.isFinishing && !activity.isDestroyed) dialog = build(text, cancellable) { self.cancel() }.also { it.show() }
        }
        try {
            block()
        } finally {
            timer.cancel()
            withContext(NonCancellable + Dispatchers.Main) { runCatching { dialog?.dismiss() } }
        }
    }

    fun fail(@StringRes text: Int, e: Exception) {
        Toast.makeText(activity, progressErrorLine(activity.getString(R.string.progress_failed), e.message, activity.getString(R.string.error_unknown)), Toast.LENGTH_LONG).show()
    }

    private fun build(@StringRes text: Int, cancellable: Boolean, onCancel: () -> Unit): AlertDialog {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(24), activity.dp(20), activity.dp(24), activity.dp(12))
        }
        row.addView(ProgressBar(activity).apply { isIndeterminate = true }, LinearLayout.LayoutParams(activity.dp(32), activity.dp(32)))
        row.addView(TextView(activity).apply { setText(text); textSize = 16f; setPadding(activity.dp(16), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val b = AlertDialog.Builder(activity).setView(row).setCancelable(false)
        if (cancellable) b.setNegativeButton(R.string.progress_cancel) { _, _ -> onCancel() }
        return b.create()
    }
}
