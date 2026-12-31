package io.github.vipemee.hopmap.ui

import io.github.vipemee.hopmap.group.GroupPositions
import io.github.vipemee.hopmap.location.PositionPolicy
import io.github.vipemee.pond.GroupView
import org.json.JSONArray

/**
 * Which position stands for whom: one per person (several devices of one account send under different member ids), except the
 * user's own account, whose other phones each have their own. The same rule for the map and for the direction to a member.
 */
object MemberPoints {

    /** [accounts]: by member id, lower case. */
    class People(val ownId: String?, val accounts: Map<String, String>, val memberIds: Set<String>, val ownAccount: String?) {
        fun accountOf(sender: String?): String? = when {
            ownId == null || sender == null -> null
            sender.equals(ownId, ignoreCase = true) -> ownAccount
            else -> accounts[sender.lowercase()] ?: sender
        }

        companion object {
            /** As the group lists them: the sign-in name ([login], when the group does not tell) can be an e-mail address. */
            fun of(group: GroupView?, login: () -> String?): People {
                val accounts = group?.members.orEmpty().filter { it.account.isNotEmpty() }.associate { it.id.lowercase() to it.account }
                val ids = group?.members.orEmpty().map { it.id.lowercase() }.toSet()
                return People(group?.memberId, accounts, ids, group?.let { accounts[it.memberId.lowercase()] } ?: login())
            }
        }
    }

    /** The index in [points] of the newest position of each, by [StyleKeys] key. Someone who left, or another group, is left out. */
    fun newest(points: JSONArray, who: People): LinkedHashMap<String, Int> {
        val found = LinkedHashMap<String, Int>()
        val times = HashMap<String, Long>()
        for (i in 0 until points.length()) {
            val f = points.optJSONObject(i) ?: continue
            val sender = f.optJSONObject("properties")?.optString(GroupPositions.SENDER, "")?.ifEmpty { null }
            if (who.ownId != null && !StyleKeys.belongs(sender, who.memberIds + who.ownId.lowercase())) continue
            val key = StyleKeys.keyOf(who.accountOf(sender), sender, who.ownAccount, who.ownId)
            val ts = PositionPolicy.timestampMs(f.toString())
            val before = times[key]
            if (before == null || ts >= before) {
                found[key] = i
                times[key] = ts
            }
        }
        return found
    }
}
