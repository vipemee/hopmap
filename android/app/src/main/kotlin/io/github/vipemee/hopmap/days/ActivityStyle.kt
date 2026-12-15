package io.github.vipemee.hopmap.days

/**
 * U3: the ONE source of the colour of an activity. Every display (trip card, timeline rows, Stats bars, the activity
 * picker, later the calendar and the viewer) takes it from here; the table is written in docs/DAYS.md section 12 item 33 so
 * the viewer uses the same values.
 *
 * Six families on the Okabe-Ito colour-blind-safe palette. Each has a light-theme and a dark-theme colour, chosen so that
 * the colour has at least 3:1 contrast against the backgrounds and surfaces the app uses in that theme, and so that the six
 * stay apart under the three kinds of colour-vision deficiency (ActivityStyleTest checks both). Colour is never the only
 * cue: the label says the activity and every family has a FIXED SLOT (its position in a legend, a picker or a calendar cell).
 * Pure: no Android class, so the tests run on the JVM.
 */
object ActivityStyle {

    /** A family of activities with one colour; [slot] is the fixed position (0..5), [light] and [dark] are opaque ARGB. */
    enum class Family(val slot: Int, val id: String, val title: String, val light: Int, val dark: Int) {
        WALK(0, "walk", "Walk", 0xFF008662.toInt(), 0xFF08A177.toInt()),           // bluish green
        RUN(1, "run", "Run", 0xFF833A00.toInt(), 0xFFDD7C2F.toInt()),              // vermillion
        BIKE(2, "bike", "Bike", 0xFF004C76.toInt(), 0xFF7FB8D8.toInt()),           // blue
        CAR(3, "car", "Car", 0xFFA97500.toInt(), 0xFFECB73F.toInt()),              // orange
        PUBLIC(4, "public", "Public transport", 0xFF915677.toInt(), 0xFFCF80AB.toInt()), // reddish purple
        OTHER(5, "other", "Other", 0xFF4E4E4E.toInt(), 0xFFBFBFBF.toInt());        // grey

        fun color(night: Boolean): Int = if (night) dark else light
    }

    /** The families in their fixed slot order. */
    val families: List<Family> = Family.values().sortedBy { it.slot }

    /**
     * The family of an effective activity (docs/DAYS.md section 2 modes and corrections). The app's generic guess `vehicle`
     * counts as Car; train, bus and tram are one family; anything unknown is Other.
     */
    fun familyOf(mode: String?): Family = when (mode) {
        "walk" -> Family.WALK
        "run" -> Family.RUN
        "bike" -> Family.BIKE
        "car", "vehicle" -> Family.CAR
        "train", "bus", "tram" -> Family.PUBLIC
        else -> Family.OTHER // other_vehicle, other, unknown, null
    }

    /** The ARGB colour of an activity in the light or the dark theme. */
    fun color(mode: String?, night: Boolean): Int = familyOf(mode).color(night)

    /** The slot (0..5) of an activity's family. */
    fun slot(mode: String?): Int = familyOf(mode).slot

    /** The ten activities of the picker (docs/DAYS.md item 19; UI-A1 added the plain "vehicle", the detector's own word), in picker order (family slots ascending). */
    val pickerModes: List<String> = listOf("walk", "run", "bike", "vehicle", "car", "train", "bus", "tram", "other_vehicle", "other")
}
