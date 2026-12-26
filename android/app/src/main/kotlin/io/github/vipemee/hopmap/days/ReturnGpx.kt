package io.github.vipemee.hopmap.days

import io.github.vipemee.hopmap.util.Tr
import io.github.vipemee.hopmap.R

/**
 * D8-3: GPX of the way back = the stored filtered trace reversed. Built from the same segments as D4 (a flagged gap or a
 * long silence starts a new segment, points are never joined across it); the segments come in reverse order and each is
 * reversed. Lightly simplified (the tolerance is a setting, the shape is kept). No `<time>` (the times would run backwards),
 * `<ele>` only when present. Track name "Back to ...".
 */
object ReturnGpx {

    fun reversedSegments(fixes: List<Fix>, hardGapS: Long, tolM: Double): List<List<Fix>> =
        GpxWriter.segments(fixes.sortedBy { it.t }, hardGapS).asReversed().map { seg -> simplifyFixes(seg.asReversed(), tolM) }

    private fun simplifyFixes(seg: List<Fix>, tolM: Double): List<Fix> {
        if (seg.size < 3 || tolM <= 0.0) return seg
        val kept = ReturnPath.simplify(seg.map { ReturnPath.P(it.lat, it.lon) }, tolM)
        // The simplified list is a subsequence of the points: walk both in order to get the Fix objects back.
        val out = ArrayList<Fix>(kept.size)
        var j = 0
        for (f in seg) if (j < kept.size && kept[j].lat == f.lat && kept[j].lon == f.lon) { out.add(f); j++ }
        return out
    }

    fun gpx(fixes: List<Fix>, label: String, hardGapS: Long, tolM: Double): String =
        GpxWriter.write(listOf(GpxWriter.Track(Tr.s(R.string.gpx_back_to, label), reversedSegments(fixes, hardGapS, tolM))), withTime = false)
}
