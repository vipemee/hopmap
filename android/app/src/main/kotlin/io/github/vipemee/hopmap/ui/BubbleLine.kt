package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.ui.MemberPresence.Kind

/**
 * SB + FB2: the last line of a member's bubble: what became of the request for news. The text above it always gives the time of the
 * place shown, or says "still" with the last check, so this line never repeats a time or contradicts it. Pure, unit-tested.
 */
enum class BubbleLine(val text: Int?) {
    NONE(null), WAITING(R.string.bubble_waiting), JUST_SENT(R.string.bubble_fresh), NO_NEWER_PLACE(R.string.bubble_no_newer_place),
    /** Its text takes the time. */
    NEWS_AT(R.string.bubble_arrived),
    ANSWERED(R.string.bubble_answered), REFUSED(R.string.bubble_refused), BUSY(R.string.bubble_busy), NOT_ASKED(R.string.bubble_not_asked),
    NO_ANSWER(R.string.bubble_no_answer), NO_ANSWER_YET(R.string.bubble_no_answer_present);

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
