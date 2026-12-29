package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.location.PositionPolicy
import io.github.vipemee.hopmap.store.TraceStore
import io.github.vipemee.hopmap.sync.CheckSource
import org.json.JSONObject

/**
 * FW: what the bubble of a group member is waiting for after a tap. Pure, unit-tested; nothing here asks the network for anything.
 *
 * "News" from their phone = its position file says something later than what was known at the tap: a later position, or a later
 * status (`hopmap_status.at`, stamped at every send, even for an unchanged position). Both come from the clock of THEIR phone and
 * are compared with each other, so a wrong clock on either side does not matter. The only comparison between the two clocks is the
 * age test "already fresh".
 *
 * R3: sending is not measuring. "Fresh" asks for a recent PLACE or a recent real check of it ([Snapshot.seenAt]); news that brings
 * neither a newer place nor a newer check does not end the wait (field case: a slot sent a 4 minute old place 40 s before the tap).
 */
class RefreshWait(
    private val tapMs: Long,
    atTap: Snapshot,
    /** The groups were read since the map came back: [atTap] is what the server held a moment ago, not an old cache. */
    synced: Boolean,
    /** A request for fresh positions goes to their phone (this phone shares with the group). */
    canAsk: Boolean,
    private val freshMs: Long,
    private val timeoutMs: Long,
) {
    /** What the map knows of the member. [stamp]: the latest time their phone wrote; [watch]: its answer to a request, or null. */
    data class Snapshot(
        val stamp: Long, val lat: Double, val lon: Double, val watch: String?,
        /** When their phone was measured at this place. */
        val placeAt: Long = stamp,
        /** R3: their last check that got a position; 0 = it got none, null = their phone does not say (older version). */
        val checkAt: Long? = null,
    ) {
        /** The last time their phone really knew where it was. */
        val seenAt: Long get() = maxOf(placeAt, checkAt ?: 0L)

        fun samePlace(o: Snapshot) = lat == o.lat && lon == o.lon
    }

    enum class State { FRESH, WAITING, ARRIVED, REFUSED, BUSY, NOT_ASKED, NO_ANSWER }

    var state: State
        private set

    /** The last news counted; null until the groups have been read once. */
    private var known: Long? = if (synced) atTap.stamp else null
    private var place = atTap

    /** R3: their phone has written since the tap, but nothing newer than what was known. */
    var emptyNews = false
        private set

    /** When the news that ended the wait was seen (this phone's clock). */
    var answeredMs = 0L
        private set

    init {
        state = when {
            isFresh(atTap, tapMs) -> State.FRESH
            !canAsk -> State.NOT_ASKED
            atTap.watch == REFUSED -> State.REFUSED
            else -> State.WAITING
        }
    }

    private fun isFresh(s: Snapshot, nowMs: Long) = s.seenAt > 0L && nowMs - s.seenAt <= freshMs

    /** The map was drawn again with [now]. True when the icon must hop: the awaited news (moved or not), or a later move. */
    fun update(now: Snapshot, synced: Boolean, nowMs: Long): Boolean {
        val before = known
        if (before == null) {
            if (!synced) return false
            known = now.stamp
            if (!isFresh(now, nowMs)) {
                if (state == State.WAITING && now.watch == REFUSED) state = State.REFUSED
                place = now
                return false
            }
        } else if (now.stamp <= before) return false
        known = now.stamp
        val nothingNew = now.checkAt != null && now.seenAt <= place.seenAt && now.samePlace(place)
        if (nothingNew && now.watch != REFUSED && now.watch != RATE_LIMITED && (state == State.WAITING || state == State.NO_ANSWER)) {
            place = now
            emptyNews = true
            return false
        }
        val moved = !now.samePlace(place)
        place = now
        val first = state != State.ARRIVED && state != State.FRESH
        state = when (now.watch) {
            REFUSED -> State.REFUSED
            RATE_LIMITED -> State.BUSY
            else -> if (state == State.FRESH) State.FRESH else State.ARRIVED
        }
        if (first && state == State.ARRIVED) answeredMs = nowMs
        return moved || (first && state == State.ARRIVED)
    }

    /**
     * FB2: when their phone was at the place shown, if that is clearly older than its news: a phone that has no newer position says so
     * by sending the old one again. Null when the place is as recent as the news. Both times come from their phone.
     */
    val olderPlaceMs: Long? get() = place.placeAt.takeIf { it > 0L && place.stamp - it > freshMs }

    /** The last news is still recent at [nowMs]. */
    fun recentNews(nowMs: Long): Boolean = isFresh(place, nowMs)

    /** True when the wait has just been given up. News that comes later still counts: listening costs nothing. */
    fun expire(nowMs: Long): Boolean {
        if (state != State.WAITING || nowMs - tapMs < timeoutMs) return false
        state = State.NO_ANSWER
        return true
    }

    /** For the diagnostic log: the state and the ages, no place and no name. */
    fun describe(nowMs: Long): String {
        fun age(t: Long?) = if (t == null) "unknown" else if (t <= 0L) "none" else "${(nowMs - t) / 1000}s"
        return "state=$state place_age=${age(place.placeAt)} check_age=${age(place.checkAt)} news_age=${age(place.stamp)}"
    }

    companion object {
        private const val REFUSED = "refused"
        private const val RATE_LIMITED = "rate_limited"

        /** [feature]: the GeoJSON position of a member as read from the group. */
        fun snapshot(feature: JSONObject): Snapshot {
            val c = feature.getJSONObject("geometry").getJSONArray("coordinates")
            val status = feature.optJSONObject("properties")?.optJSONObject("hopmap_status")
            val shownAt = PositionPolicy.timestampMs(feature.toString())
            val stamp = maxOf(shownAt, status?.optLong("at", 0L) ?: 0L)
            // A heartbeat gives an old place the time of its sending: the measurement is in last_fix_ts.
            val placeAt = feature.optJSONObject("properties")?.optString(PositionPolicy.PROP_LAST_FIX_TS)?.let { TraceStore.parseTs(it) } ?: shownAt
            val watch = status?.optJSONObject("watch")?.optString("state")?.ifEmpty { null }
            val checkAt = status?.optLong("lastCheckTs", 0L)?.takeIf { it > 0L }?.let { if (status.optString("lastCheckSrc") == CheckSource.NONE) 0L else it }
            return Snapshot(stamp, c.getDouble(1), c.getDouble(0), watch, placeAt, checkAt)
        }
    }
}
