package io.github.vipemee.hopmap.ui

import android.content.Context
import android.content.Intent

/**
 * GT: what [ReturnActivity] points straight at. It travels in the intent, so that the screen finds it again after a rotation or a
 * restart. None of it goes to the log.
 */
sealed class DirectionTarget {

    /** The place where the car is parked, read when the screen opens. */
    object Parking : DirectionTarget()

    /** A place of the map. */
    class Point(val lat: Double, val lon: Double) : DirectionTarget()

    /** Someone of the group [groupId], or another phone of the user: [key] as in [StyleKeys]. Their place is read again and again. */
    class Member(val groupId: String, val key: String, val name: String) : DirectionTarget()

    /** The meeting point [id] of a group: read again and again, it can be cancelled or replaced. */
    class Meeting(val groupId: String, val id: String) : DirectionTarget()

    fun intent(context: Context): Intent = Intent(context, ReturnActivity::class.java).also { i ->
        when (this) {
            Parking -> i.putExtra(KIND, "parking")
            is Point -> i.putExtra(KIND, "point").putExtra(LAT, lat).putExtra(LON, lon)
            is Member -> i.putExtra(KIND, "member").putExtra(GROUP, groupId).putExtra(KEY, key).putExtra(NAME, name)
            is Meeting -> i.putExtra(KIND, "meeting").putExtra(GROUP, groupId).putExtra(KEY, id)
        }
    }

    companion object {
        private const val KIND = "direction"
        private const val LAT = "lat"
        private const val LON = "lon"
        private const val GROUP = "group"
        private const val KEY = "key"
        private const val NAME = "name"

        /** Null: the screen was opened for a way back along recorded steps. */
        fun of(i: Intent): DirectionTarget? = when (i.getStringExtra(KIND)) {
            "parking" -> Parking
            "point" -> Point(i.getDoubleExtra(LAT, 0.0), i.getDoubleExtra(LON, 0.0))
            "member" -> Member(i.getStringExtra(GROUP).orEmpty(), i.getStringExtra(KEY).orEmpty(), i.getStringExtra(NAME).orEmpty())
            "meeting" -> Meeting(i.getStringExtra(GROUP).orEmpty(), i.getStringExtra(KEY).orEmpty())
            else -> null
        }
    }
}
