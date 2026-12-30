package io.github.vipemee.hopmap.phases

/**
 * D2: when a stay is a parking, for the day view ([DayPhases]) and the labels of the points ([PhaseLabeler]) alike: it is the first stay after
 * the vehicle trip that a parking record says ended there ([tripStarts]). The activity of a trip is the owner's correction when there is one;
 * a trip without any point (a hole) does not count. Feed the trips and the stays in time order. Pure.
 */
class ParkedStay(private val tripStarts: Set<Long>) {
    private var parked = false

    fun trip(start: Long, activity: String, gapOnly: Boolean) {
        if (!gapOnly) parked = activity == "vehicle" && start in tripStarts
    }

    fun stay(): Boolean = parked.also { parked = false }
}
