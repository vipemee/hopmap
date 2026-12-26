package io.github.vipemee.hopmap.ui

/**
 * OF-D1: what the guided tour shows, without any Android class (unit-tested). The user first chooses how HopMap will be used
 * ([Use]); the words of the later pages and the list of authorisations follow that choice.
 */
object TourPlan {

    enum class Use { SOLO, GROUP }

    enum class Page { USE, ACCOUNT, PRIVACY, BATTERY, LOST_PHONE, YOU, PERMISSIONS, READY }

    /** The authorisations of Android, in the order they are reviewed. */
    enum class Need { LOCATION, BACKGROUND, NOTIFICATIONS, UNRESTRICTED_BATTERY, STEPS, CAMERA }

    enum class Level { REQUIRED, RECOMMENDED, OPTIONAL }

    val pages: List<Page> = Page.values().toList()

    fun next(p: Page): Page? = pages.getOrNull(pages.indexOf(p) + 1)
    fun previous(p: Page): Page? = pages.getOrNull(pages.indexOf(p) - 1)

    /** A Murena account is a choice alone, and a must with others: the group folder lives in the members' accounts. */
    fun accountRequired(use: Use): Boolean = use == Use.GROUP

    /**
     * [Need] -> how much it matters. [sdk] = the Android version (some authorisations do not exist before a version);
     * [hasStepCounter] = the phone can count steps. The camera only reads the QR code of the desktop app.
     */
    fun needs(use: Use, sdk: Int, hasStepCounter: Boolean): List<Pair<Need, Level>> {
        val out = ArrayList<Pair<Need, Level>>()
        out += Need.LOCATION to Level.REQUIRED
        if (sdk >= 29) out += Need.BACKGROUND to (if (use == Use.GROUP) Level.REQUIRED else Level.RECOMMENDED)
        if (sdk >= 33) out += Need.NOTIFICATIONS to Level.RECOMMENDED
        out += Need.UNRESTRICTED_BATTERY to Level.RECOMMENDED
        if (sdk >= 29 && hasStepCounter) out += Need.STEPS to Level.OPTIONAL
        out += Need.CAMERA to Level.OPTIONAL
        return out
    }
}
