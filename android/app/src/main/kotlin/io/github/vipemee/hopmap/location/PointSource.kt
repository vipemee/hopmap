package io.github.vipemee.hopmap.location

import org.json.JSONObject

/**
 * PS1 (pure, unit-tested): where a stored point's position came from. Optional point property `src`:
 * - `own_fresh`: a fix this app asked for and waited for (a GPS window of the cycle);
 * - `own_continuous`: a fix of this app's own continuous GNSS request (vehicle state, a 5 s grid);
 * - `borrowed`: a fix another app obtained and the app reused to save the GPS (also the last-known fallback).
 * Old data has no `src`: it reads as `unknown`. A reader that does not know a value shows it as it is. Contract: docs/POINT-FIELDS.md.
 */
object PointSource {
    const val OWN_FRESH = "own_fresh"
    const val OWN_CONTINUOUS = "own_continuous"
    const val BORROWED = "borrowed"
    const val UNKNOWN = "unknown"

    /** Key of the string extra carried by the android.location.Location from the place that obtained it to buildGeoJson. */
    const val EXTRA = "hopmap_src"

    fun valid(src: String?): Boolean = src == OWN_FRESH || src == OWN_CONTINUOUS || src == BORROWED

    /** Writes `src` into the point properties when it is one of the three values; nothing otherwise (old behaviour). */
    fun write(props: JSONObject, src: String?) {
        if (valid(src)) props.put("src", src)
    }

    /** The source of a stored point (its properties object), `unknown` for old data. */
    fun read(props: JSONObject?): String {
        val s = props?.optString("src", "") ?: ""
        return if (s.isEmpty()) UNKNOWN else s
    }
}
