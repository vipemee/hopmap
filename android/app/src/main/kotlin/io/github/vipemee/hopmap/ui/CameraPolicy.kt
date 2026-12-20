package io.github.vipemee.hopmap.ui

/**
 * U9: when the map camera may move on its own. Trace mode fits the trace ONCE (when it opens, when the
 * displayed period changes, or when the owner asks); a new point never moves the camera there. Auto-follow
 * (recentre on the own position) belongs to the live view only, and stops when the owner moved the map.
 * Pure, unit-tested.
 */
object CameraPolicy {
    enum class Action { NONE, FIT_TRACE, FOLLOW }

    fun decide(traceMode: Boolean, fitPending: Boolean, userMoved: Boolean): Action = when {
        traceMode -> if (fitPending) Action.FIT_TRACE else Action.NONE
        userMoved -> Action.NONE
        else -> Action.FOLLOW
    }
}
