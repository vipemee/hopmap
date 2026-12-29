package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.ui.MemberPresence.Kind

/**
 * SB + FB2: the last line of a member's bubble: what became of the request for news. The text above it always gives the time of the
 * place shown, or says "still" with the last check, so this line never repeats a time or contradicts it. Pure, unit-tested.
 */
enum class BubbleLine {
    NONE, WAITING, JUST_SENT, NO_NEWER_PLACE, NEWS_AT, ANSWERED, REFUSED, BUSY, NOT_ASKED, NO_ANSWER, NO_ANSWER_YET;

    companion object {
        /** [kind]: what the text above says of their phone (see [MemberPresence]), null = only the age of the position and the warnings. */
        fun of(w: RefreshWait, kind: Kind?, nowMs: Long): BubbleLine {
            // A still phone keeps one place for hours: its age is no news. For any other, news without a newer place must be said.
            val still = kind == Kind.STILL || kind == Kind.PROBABLY_STILL
            val olderPlace = !still && w.olderPlaceMs != null
            return when (w.state) {
                RefreshWait.State.WAITING -> WAITING
                RefreshWait.State.FRESH -> when {
                    olderPlace -> NO_NEWER_PLACE
                    kind != null || !w.recentNews(nowMs) -> NONE // "just" stops being true while the bubble stays open
                    else -> JUST_SENT
                }
                RefreshWait.State.ARRIVED -> when {
                    olderPlace -> NO_NEWER_PLACE
                    kind != null -> ANSWERED
                    else -> NEWS_AT
                }
                RefreshWait.State.REFUSED -> REFUSED
                RefreshWait.State.BUSY -> BUSY
                RefreshWait.State.NOT_ASKED -> NOT_ASKED
                RefreshWait.State.NO_ANSWER -> if (w.emptyNews) NO_NEWER_PLACE else if (kind != null) NO_ANSWER_YET else NO_ANSWER
            }
        }
    }
}
