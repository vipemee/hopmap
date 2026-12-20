package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient

/**
 * CR-B3: the server side of "Delete all my trace", one step at a time (docs/UPLOAD-LAYOUT.md section 5.1). A failed step
 * no longer stops the others; the steps that failed are kept ("server deletion pending") and retried by the next upload
 * slot, which uploads nothing else before they went through. Folders go with ONE DELETE each (404 = already gone).
 */
object ServerWipe {

    /** The viewer copy: an EMPTY base when paired (the pairing is kept, 3A), else the leftover file is deleted. */
    const val STEP_VIEWER_BASE = "viewer-base"

    /** Every step, in order. Each is a path of the device folder, except [STEP_VIEWER_BASE]. */
    val ALL_STEPS: List<String> = listOf(
        "pos.bin", "keystore.sealed", "hist", SoloSync.VIEWER_DELTA_FOLDER, DaysUpload.DAYS_FOLDER, DaysUpload.PARKING_FILE,
        "status.sealed", "watch.req", STEP_VIEWER_BASE,
    )

    fun encode(steps: Collection<String>): String = steps.joinToString(",")

    fun decode(s: String?): List<String> = (s ?: "").split(',').map { it.trim() }.filter { it in ALL_STEPS }

    /**
     * Runs [steps] against [root]; returns the steps that failed (empty = all done). [viewerBase] performs
     * [STEP_VIEWER_BASE] (writes the empty base, or deletes the leftover when not paired).
     */
    fun run(dav: WebDavClient, root: String, creds: DavCredentials, steps: List<String>, viewerBase: () -> Unit): List<String> {
        val failed = ArrayList<String>()
        for (step in steps) {
            try {
                if (step == STEP_VIEWER_BASE) viewerBase() else dav.delete("$root/$step", creds)
            } catch (e: Exception) {
                if (UploadFailure.isCancellation(e)) throw e
                LogFile.log("ServerWipe", "delete-all step $step failed (kept for the next slot): ${LogFile.brief(e)}")
                failed += step
            }
        }
        return failed
    }
}
