package io.github.vipemee.hopmap.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import io.github.vipemee.hopmap.sync.SyncScheduler
import io.github.vipemee.hopmap.util.LogFile

/**
 * R1: after a boot, and after an update of the app (which ends its process): re-arms the alarm of the background sync and starts the
 * recording service again if recording is on. Android refuses most starts from the background since version 12, but not from
 * these two broadcasts; a location service also needs "location all the time" (see [ServiceRestart]). If the start is refused or not
 * allowed, the alarm records alone, as when the service is killed.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val cause = causeOf(intent.action) ?: return
        LogFile.init(context)
        val app = context.applicationContext
        // onReceive runs on the MAIN thread: stay disk-free (StrictMode violations / ANR).
        // goAsync keeps the process alive until the work (SecureStore reads) is done.
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                SyncScheduler.enqueue(app)
                LogFile.log(TAG, "${cause.id}: sync alarm rescheduled")
                ServiceRestart.tryStart(app, cause)
            } catch (e: Exception) {
                LogFile.log(TAG, "${cause.id}: ${LogFile.brief(e)}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "BootReceiver"

        /** Null for a broadcast this receiver does not serve. */
        fun causeOf(action: String?): ServiceStartCause? = when (action) {
            Intent.ACTION_BOOT_COMPLETED -> ServiceStartCause.BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> ServiceStartCause.APP_UPDATED
            else -> null
        }
    }
}
