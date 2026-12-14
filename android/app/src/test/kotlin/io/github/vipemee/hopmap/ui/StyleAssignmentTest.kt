package io.github.vipemee.hopmap.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** U7-5: the chosen look, the payload wish, the clash rule, the purge keys. */
class StyleAssignmentTest {
    private val n = 8
    private fun e(key: String, want: Int?, joined: Long?) = StyleAssignment.Entry(key, want, joined)

    @Test fun anOldPayloadWithoutTheNewPropertiesHasNoWish() {
        val old = JSONObject("""{"_login_hash":"abc","accuracy_m":5.0,"hopmap_status":{"v":1}}""")
        assertNull(StyleAssignment.desiredOf(old, n))
        assertNull(StyleAssignment.joinedOf(old))
        assertNull(StyleAssignment.desiredOf(null, n))
        // Out of range or a wrong type: ignored, never a crash.
        assertNull(StyleAssignment.desiredOf(JSONObject("""{"hopmap_style":9}"""), n))
        assertNull(StyleAssignment.desiredOf(JSONObject("""{"hopmap_style":-1}"""), n))
        assertNull(StyleAssignment.desiredOf(JSONObject("""{"hopmap_style":"x"}"""), n))
        assertEquals(3, StyleAssignment.desiredOf(JSONObject("""{"hopmap_style":3,"hopmap_joined":1797000000000}"""), n))
        assertEquals(1797000000000L, StyleAssignment.joinedOf(JSONObject("""{"hopmap_joined":1797000000000}""")))
    }

    @Test fun membersWithoutAWishKeepTheAutomaticAssignment() {
        val stored = mapOf("own:self" to 0, "a" to 1, "b" to 2)
        val r = StyleAssignment.resolve(listOf(e("own:self", 0, 10L), e("a", null, null), e("b", null, null), e("c", null, null)), stored, n)
        assertEquals(mapOf("own:self" to 0, "a" to 1, "b" to 2, "c" to 3), r)
    }

    @Test fun aWishIsGrantedWhenFree() {
        val r = StyleAssignment.resolve(listOf(e("own:self", 5, 10L), e("a", 2, 20L)), emptyMap(), n)
        assertEquals(5, r["own:self"]); assertEquals(2, r["a"])
    }

    @Test fun inAClashTheMemberWhoJoinedFirstKeepsTheStyle() {
        // me (joined 100) and a (joined 50) both want the toad (1): a keeps it, I am drawn with the first free style.
        val r = StyleAssignment.resolve(listOf(e("own:self", 1, 100L), e("a", 1, 50L)), emptyMap(), n)
        assertEquals(1, r["a"])
        assertEquals(0, r["own:self"])
        assertFalse("the picker is told the wish was not granted", StyleAssignment.isGranted(1, r))
        // The other way round: I joined first.
        val r2 = StyleAssignment.resolve(listOf(e("own:self", 1, 40L), e("a", 1, 50L)), emptyMap(), n)
        assertEquals(1, r2["own:self"]); assertEquals(0, r2["a"])
        assertTrue(StyleAssignment.isGranted(1, r2))
    }

    @Test fun theOutcomeDoesNotDependOnTheOrderOfTheList() {
        val list = listOf(e("x", 4, 30L), e("y", 4, 20L), e("z", 4, null), e("w", null, 5L))
        val a = StyleAssignment.resolve(list, emptyMap(), n)
        val b = StyleAssignment.resolve(list.reversed(), emptyMap(), n)
        assertEquals(a, b)
        assertEquals(4, a["y"]) // the oldest of the three that wanted it
        assertEquals("nobody shares a style", 4, a.values.toSet().size)
    }

    @Test fun anAutomaticStyleGivesWayToAWishAndNobodySharesAStyle() {
        val stored = mapOf("a" to 3, "b" to 0)
        val r = StyleAssignment.resolve(listOf(e("a", null, null), e("b", null, null), e("c", 3, 10L)), stored, n)
        assertEquals(3, r["c"])
        assertEquals(3, r.values.toSet().size)
        assertEquals("b keeps its stored style", 0, r["b"])
        assertEquals("a, whose style was wished by c, takes the first free one", 1, r["a"])
    }

    @Test fun whenAllEightAreTakenTheNinthReusesOneInsteadOfFailing() {
        val list = (0 until 9).map { e("m$it", null, it.toLong() + 1) }
        val r = StyleAssignment.resolve(list, emptyMap(), n)
        assertEquals(9, r.size)
        assertTrue(r.values.all { it in 0 until n })
    }

    @Test fun thePickerGreysWhatOthersUseNotWhatIUse() {
        val table = mapOf("own:self" to 2, "a" to 1, "own:other" to 4)
        assertEquals(setOf(1, 4), StyleAssignment.takenByOthers(table))
        assertEquals(emptySet<Int>(), StyleAssignment.takenByOthers(mapOf("own:self" to 0)))
    }

    @Test fun theGroupPurgeRemovesItsStyleTableAndHiddenPhonesButNotTheOwnChoice() {
        val keys = StyleKeys.purgeKeys("AbC-123")
        assertEquals(listOf("member_styles_abc-123", "hidden_devices_abc-123"), keys)
        assertFalse("own_style" in keys)
    }

    @Test fun inSoloTheOwnMarkerUsesTheChosenStyleWhateverLeftoversSay() {
        val leftovers = mapOf("pt" to 0, "abc123" to 1, "own:self" to 3)
        assertEquals(5, StyleKeys.styleFor("own:self", leftovers, solo = true, count = 8, ownChoice = 5))
        assertEquals(0, StyleKeys.styleFor("own:self", leftovers, solo = true, count = 8))
    }
}
