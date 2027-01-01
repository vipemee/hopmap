package io.github.vipemee.hopmap.store

import android.content.SharedPreferences
import io.github.vipemee.hopmap.auth.SplitPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CR-I1: every failure and every stop of the move, one after the other, with newer values stored in between: the newest value always wins. */
class CrI1MoveFailuresTest {
    private class Killed : Error()

    /** A file as Android keeps it: a write changes the memory first; the disk follows, or not, and the answer does not always say which. */
    private class Disk {
        var onDisk: Map<String, Any> = emptyMap()
        var memory: Map<String, Any> = emptyMap()
        /** Asked for each commit: null = it works, false = it fails, true = it fails and has reached the disk all the same. */
        var commit: () -> Boolean? = { null }
        fun restart() { memory = onDisk }

        @Suppress("UNCHECKED_CAST")
        val prefs: SharedPreferences = object : SharedPreferences {
            override fun getAll(): Map<String, *> = memory
            override fun getString(k: String, d: String?) = memory[k] as String? ?: d
            override fun getStringSet(k: String, d: Set<String>?) = memory[k] as Set<String>? ?: d
            override fun getInt(k: String, d: Int) = memory[k] as Int? ?: d
            override fun getLong(k: String, d: Long) = memory[k] as Long? ?: d
            override fun getFloat(k: String, d: Float) = memory[k] as Float? ?: d
            override fun getBoolean(k: String, d: Boolean) = memory[k] as Boolean? ?: d
            override fun contains(k: String) = k in memory
            override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun edit() = object : SharedPreferences.Editor {
                val put = LinkedHashMap<String, Any?>()
                var clear = false
                fun set(k: String, v: Any?) = apply { put[k] = v }
                override fun putString(k: String, v: String?) = set(k, v)
                override fun putStringSet(k: String, v: Set<String>?) = set(k, v)
                override fun putInt(k: String, v: Int) = set(k, v)
                override fun putLong(k: String, v: Long) = set(k, v)
                override fun putFloat(k: String, v: Float) = set(k, v)
                override fun putBoolean(k: String, v: Boolean) = set(k, v)
                override fun remove(k: String) = set(k, null)
                override fun clear() = apply { clear = true }
                private fun change() {
                    val m = if (clear) LinkedHashMap() else LinkedHashMap(memory)
                    for ((k, v) in put) if (v == null) m.remove(k) else m[k] = v
                    memory = m
                }
                override fun commit(): Boolean {
                    change()
                    val failed = commit.invoke()
                    if (failed != false) onDisk = memory
                    return failed == null
                }
                override fun apply() { change(); onDisk = memory }
            }
        }
    }

    /** What goes wrong in one start of the app. [commits]: which write of the move, and how ([Disk.commit]). */
    private class Trouble(val name: String, val commits: (Int) -> Boolean? = { null }, val verified: Boolean = true, val killAt: String = "")

    private val troubles = listOf(Trouble("none"), Trouble("not verified", verified = false)) +
        listOf("copied", "used", "removed").map { Trouble("stopped after $it", killAt = it) } +
        listOf(false, true).flatMap { how ->
            (1..4).map { n -> Trouble("write $n fails, on the disk: $how", { if (it == n) how else null }) } +
                Trouble("every write fails, on the disk: $how", { how }) + Trouble("every write but the first fails, on the disk: $how", { if (it > 1) how else null })
        }

    private val mls = "solo_mls_state_b64"
    private val held = setOf(mls, "gone", "added")

    private fun start(main: Disk, part: Disk, t: Trouble): SharedPreferences? {
        main.restart(); part.restart()
        var n = 0
        main.commit = { t.commits(++n) }; part.commit = main.commit
        val p = SplitPrefs.Part(part.prefs, "mls") { it in held }
        val inUse = try { p.adopt(main.prefs, { t.verified }) { if (it == t.killAt) throw Killed() } } catch (e: Killed) { return null }
        main.commit = { null }; part.commit = { null } // the disk works again
        return SplitPrefs(main.prefs, if (inUse) listOf(p) else emptyList())
    }

    @Test fun `the newest value wins after any three starts in a row`() {
        for (a in troubles) for (b in troubles) for (c in troubles) for (writes in 0..7) {
            val main = Disk(); val part = Disk()
            var state = "v0"
            main.onDisk = mapOf(mls to state, "gone" to 1L, "app_password" to "x")
            var gone = true
            var added = false
            for ((i, t) in listOf(a, b, c, troubles[0], troubles[0]).withIndex()) {
                val what = "${listOf(a, b, c).take(i + 1).map { it.name }}, writes $writes"
                val s = start(main, part, t) ?: continue
                assertEquals(what, state, s.getString(mls, null))
                assertEquals(what, gone, s.contains("gone"))
                assertEquals(what, added, s.contains("added"))
                assertEquals("$what: only values of the app", setOfNotNull(mls, "app_password", "gone".takeIf { gone }, "added".takeIf { added }), s.all.keys)
                if (i < 3 && writes shr i and 1 == 1) {
                    state = "v${i + 1}"
                    assertTrue(s.edit().putString(mls, state).remove("gone").putLong("added", 1L).commit())
                    gone = false; added = true
                }
            }
            assertTrue("moved in the end", main.onDisk.keys.none { it in held } && part.onDisk[mls] == state)
        }
    }

    @Test fun `what was cleared does not come back`() {
        for (a in troubles) for (b in troubles) {
            val main = Disk(); val part = Disk()
            main.onDisk = mapOf(mls to "v0", "gone" to 1L)
            val s = start(main, part, a) ?: continue
            assertTrue(s.edit().clear().commit())
            start(main, part, b)?.let { assertEquals("${a.name}, ${b.name}", emptySet<String>(), it.all.keys) }
            assertEquals("${a.name}, ${b.name}", emptySet<String>(), start(main, part, troubles[0])!!.all.keys)
        }
    }

    @Test fun `a copy that is not verified is not used, now or at the next start`() {
        val main = Disk(); val part = Disk()
        main.onDisk = mapOf(mls to "OLD")
        val s = start(main, part, troubles.single { !it.verified })!!
        assertEquals(SplitPrefs.COPIED, part.onDisk[SplitPrefs.MARK])
        assertTrue(s.edit().putString(mls, "NEWER").commit())
        assertFalse(part.onDisk[mls] == "NEWER")
        assertEquals("NEWER", start(main, part, troubles[0])!!.getString(mls, null))
    }

    @Test fun `old values that cannot be removed do not win`() {
        val main = Disk(); val part = Disk()
        main.onDisk = mapOf(mls to "OLD")
        val s = start(main, part, troubles.single { it.name == "write 3 fails, on the disk: false" })!!
        assertEquals("OLD", main.onDisk[mls])
        assertTrue(s.edit().putString(mls, "NEWER").commit())
        assertEquals("NEWER", start(main, part, troubles[0])!!.getString(mls, null))
        assertFalse(mls in main.onDisk)
    }
}
