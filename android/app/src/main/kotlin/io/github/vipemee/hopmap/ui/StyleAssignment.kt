package io.github.vipemee.hopmap.ui

import org.json.JSONObject

/**
 * U7-3: which of the eight looks each phone of a group is drawn with (pure, tested).
 * Each phone may announce a wish (`hopmap_style`, 0..7) and the moment it joined the group (`hopmap_joined`, epoch ms) in its position
 * payload; old apps send neither. The member who joined first keeps a wanted style, a later one that clashes is drawn with the
 * first free style by everybody (it keeps the wish on its own phone). Contract: docs/STATUS-REPORT.md section 10.
 */
object StyleAssignment {
    const val PROP_STYLE = "hopmap_style"
    const val PROP_JOINED = "hopmap_joined"

    /** One phone to draw: [desired] = its wish (null: none), [joinedAt] = when it joined (null: unknown, counts as last). */
    class Entry(val key: String, val desired: Int?, val joinedAt: Long?)

    /** The wish of a payload, or null for an old payload or a value out of range. */
    fun desiredOf(props: JSONObject?, count: Int): Int? {
        if (props == null || !props.has(PROP_STYLE)) return null
        val v = props.optInt(PROP_STYLE, -1)
        return if (v in 0 until count) v else null
    }

    fun joinedOf(props: JSONObject?): Long? = props?.optLong(PROP_JOINED, 0L)?.takeIf { it > 0L }

    /** key -> style index for every entry. [stored] = the automatic table of the group (kept for phones without a wish). */
    fun resolve(entries: List<Entry>, stored: Map<String, Int>, count: Int): Map<String, Int> {
        val order = entries.sortedWith(compareBy<Entry>({ it.joinedAt ?: Long.MAX_VALUE }, { it.key }))
        val result = LinkedHashMap<String, Int>()
        val taken = HashSet<Int>()
        for (e in order) { // wishes first, by seniority
            val d = e.desired ?: continue
            if (d in 0 until count && d !in taken) { result[e.key] = d; taken += d }
        }
        for (e in order) { // the others keep their stored style when it is still free (stability)
            if (e.key in result) continue
            val keep = stored[e.key]?.takeIf { it in 0 until count && it !in taken } ?: continue
            result[e.key] = keep; taken += keep
        }
        for (e in order) { // the rest, and the losers of a clash: the first free style
            if (e.key in result) continue
            val idx = (0 until count).firstOrNull { it !in taken } ?: (result.size % count)
            result[e.key] = idx
            taken += idx
        }
        return result
    }

    /** Styles used by somebody else than this phone, from the group's table (the picker greys them). */
    fun takenByOthers(table: Map<String, Int>): Set<Int> = table.filterKeys { it != StyleKeys.SELF }.values.toSet()

    /** Is [wanted] granted to this phone in this table? (false: the picker says others see another style.) */
    fun isGranted(wanted: Int, table: Map<String, Int>): Boolean = table[StyleKeys.SELF]?.let { it == wanted } ?: true
}
