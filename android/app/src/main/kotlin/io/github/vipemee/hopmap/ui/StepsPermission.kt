package io.github.vipemee.hopmap.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.location.StepCounter

/**
 * D2-3: the "Physical activity" permission (ACTIVITY_RECOGNITION), needed from Android 10 for the hardware step
 * counter. Asked only from the places the owner chooses (the Steps row of the Days screen and the Settings
 * row), always after a plain-words explanation, never at first launch. A refusal changes nothing else.
 */
object StepsPermission {

    /** True when asking makes sense: the phone has a step counter and the permission is not granted yet. */
    fun missing(activity: AppCompatActivity): Boolean = StepCounter.present(activity) && StepCounter.enabled(activity) && !StepCounter.permitted(activity)

    /**
     * Explanation first; only "Continue" opens the system dialog. When the system no longer shows its dialog
     * (refused twice), the same "Continue" opens the app's system settings page instead.
     */
    fun explainThenAsk(activity: AppCompatActivity, launcher: ActivityResultLauncher<String>, onDeclined: () -> Unit = {}) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.steps_perm_title)
            .setMessage(R.string.steps_perm_message)
            .setPositiveButton(R.string.steps_perm_continue) { _, _ ->
                val asked = SecureStore.loadStepsPromptDone(activity)
                if (asked && !activity.shouldShowRequestPermissionRationale(Manifest.permission.ACTIVITY_RECOGNITION)) {
                    // Refused with "don't ask again": the system dialog would not appear, so send the owner to the page.
                    Toast.makeText(activity, R.string.steps_perm_open_settings, Toast.LENGTH_LONG).show()
                    activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
                } else {
                    launcher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                }
            }
            .setNegativeButton(R.string.steps_perm_not_now) { _, _ ->
                SecureStore.saveStepsPromptDone(activity, true) // the Days row will not come back; Settings keeps the row
                onDeclined()
            }
            .show()
    }

    /** Called by the launcher callback of an activity. */
    fun onResult(activity: AppCompatActivity, granted: Boolean) {
        SecureStore.saveStepsPromptDone(activity, true)
        Toast.makeText(activity, if (granted) R.string.steps_perm_granted else R.string.steps_perm_refused, Toast.LENGTH_LONG).show()
    }
}
