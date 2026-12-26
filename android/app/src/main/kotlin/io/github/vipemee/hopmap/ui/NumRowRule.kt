package io.github.vipemee.hopmap.ui

/** Which numeric settings accept 0: exactly those whose label explains it ("0 = off", "0 to 1"). */
object NumRowRule {
    private val ZERO = Regex("(^|[^0-9.])0 (=|to |à )")
    fun acceptsZero(label: String): Boolean = ZERO.containsMatchIn(label)
}
