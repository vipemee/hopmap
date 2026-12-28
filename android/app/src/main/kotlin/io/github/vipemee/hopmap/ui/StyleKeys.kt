package io.github.vipemee.hopmap.ui

/**
 * U7-1: which animal a point on the map gets. Pure, tested.
 * - In solo mode (no group) the only point is MY OWN phone: it has no account, and used to be keyed "pt:<n>" and given the first
 *   free style of the stored list, which kept leftovers of earlier group tests (a blue tadpole instead of the frog). It is now
 *   "own:self" and always style 0 (the frog), whatever the stored list says.
 * - FB1: a point that does not say who sent it is this phone's own, in a group too. It used to be keyed "pt:<n>" there, and was shown
 *   as an unknown member with a default look.
 */
object StyleKeys {
    const val SELF = "own:self"

    /** The key an earlier version gave to a point without a sender; still in some stored tables. */
    const val UNKNOWN = "pt"

    fun keyOf(account: String?, sender: String?, ownAccount: String?, ownMemberId: String?): String = when {
        account == null -> SELF
        account == ownAccount -> "own:" + (if (sender == null || sender.equals(ownMemberId, ignoreCase = true)) "self" else sender)
        else -> account
    }

    /** Whether a point read for a group belongs on its map: this phone's own, or one of a present member ([memberIds], lower case). */
    fun belongs(sender: String?, memberIds: Set<String>): Boolean = sender == null || sender.lowercase() in memberIds

    /** The style index for [styleKey]: the stored one, but my own phone in SOLO mode is always 0; else the first free one. */
    fun styleFor(styleKey: String, stored: Map<String, Int>, solo: Boolean, count: Int, ownChoice: Int = 0): Int {
        if (styleKey == SELF && (solo || stored[styleKey] == null)) return ownChoice
        stored[styleKey]?.let { return it }
        return (0 until count).firstOrNull { it !in stored.values } ?: (stored.size % count)
    }

    /** U7-5: the stored keys that belong to ONE group (its style table and its hidden phones); the own choice is not among them. */
    fun purgeKeys(groupId: String): List<String> = listOf("member_styles_" + groupId.lowercase(), "hidden_devices_" + groupId.lowercase())
}
