package io.github.vipemee.hopmap.sync

/**
 * ST2 (pure, unit-tested): what the last position CHECK was. A check is one cycle that tried to get a fix; the status says when it
 * happened and what it got, so "checked 20:26, GPS" can no longer be written for a coarse fix or for a heartbeat. Contract:
 * docs/STATUS-REPORT.md section 9.
 */
object CheckSource {
    const val GPS = "gps"
    const val COARSE = "coarse"
    const val NONE = "none"

    /** [gotFix] false = the cycle ended without any fix. GPS needs the gps provider and an accuracy at most [goodAccM]. */
    fun classify(gotFix: Boolean, provider: String?, accuracyM: Float?, goodAccM: Float): String = when {
        !gotFix -> NONE
        provider == "gps" && accuracyM != null && accuracyM > 0f && accuracyM <= goodAccM -> GPS
        else -> COARSE
    }

    fun valid(src: String?): Boolean = src == GPS || src == COARSE || src == NONE
}
