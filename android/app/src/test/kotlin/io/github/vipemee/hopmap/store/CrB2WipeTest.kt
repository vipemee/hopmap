package io.github.vipemee.hopmap.store

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** CR-B2: "Delete all my trace" empties the upload queue and every stored value that holds an own position. */
class CrB2WipeTest {
    private fun src(rel: String) = File("src/main/kotlin/io/github/vipemee/hopmap/$rel").readText()

    @Test fun `the upload queue is emptied with the trace`() {
        assertTrue(OwnTraceWipe.TABLES.contains("pending"))
        assertTrue(OwnTraceWipe.TABLES.containsAll(listOf("trace", "days", "daysteps", "places", "parking")))
    }

    @Test fun `every wiped table exists in the database schema`() {
        val schema = src("store/TraceStore.kt")
        for (t in OwnTraceWipe.TABLES) assertTrue("table $t", Regex("CREATE TABLE (IF NOT EXISTS )?$t \\(").containsMatchIn(schema))
    }

    @Test fun `the held-back point, the gate states and the last status are wiped`() {
        for (k in listOf("trace_thin_state", "acceptance_state", "good_fix_window", "last_status_json", "own_last_position_json")) {
            assertTrue(k, OwnTraceWipe.PREF_KEYS.contains(k))
        }
    }

    @Test fun `every wiped key is a key really written by SecureStore`() {
        val s = src("auth/SecureStore.kt")
        for (k in OwnTraceWipe.PREF_KEYS) assertTrue("key $k", s.contains("\"$k\""))
    }
}
