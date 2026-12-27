package io.github.vipemee.hopmap.ui

/**
 * U7-1: which animal a point on the map gets. Pure, tested.
 * - In solo mode (no group) the only point is MY OWN phone: it has no account, and used to be keyed "pt:<n>" and given the first
 *   free style of the stored list, which kept leftovers of earlier group tests (a blue tadpole instead of the frog). It is now
 *   "own:self" and always style 0 (the frog), whatever the stored list says.
 * - A point without an account INSIDE a group stays "pt".
 */
object StyleKeys {
    const val SELF = "own:self"

    /** The key of the point [i]; [solo] = there is no group. */
    fun keyOf(account: String?, sender: String?, ownAccount: String?, ownMemberId: String?, solo: Boolean, i: Int): String = when {
        account == null -> if (solo) SELF else "pt:$i"
        account == ownAccount -> "own:" + (if (sender == null || sender.equals(ownMemberId, ignoreCase = true)) "self" else sender)
        else -> account
    }

    fun styleKeyOf(userKey: String): String = if (userKey.startsWith("pt:")) "pt" else userKey

    /** The style index for [styleKey]: the stored one, but my own phone in SOLO mode is always 0; else the first free one. */
    fun styleFor(styleKey: String, stored: Map<String, Int>, solo: Boolean, count: Int, ownChoice: Int = 0): Int {
        if (styleKey == SELF && (solo || stored[styleKey] == null)) return ownChoice
        stored[styleKey]?.let { return it }
        return (0 until count).firstOrNull { it !in stored.values } ?: (stored.size % count)
    }

    /** U7-5: the stored keys that belong to ONE group (its style table and its hidden phones); the own choice is not among them. */
    fun purgeKeys(groupId: String): List<String> = listOf("member_styles_" + groupId.lowercase(), "hidden_devices_" + groupId.lowercase())
}
