package io.github.vipemee.hopmap.cycle

import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.sync.FakeDav
import io.github.vipemee.hopmap.sync.SoloSync
import io.github.vipemee.hopmap.webdav.WebDavClient
import io.github.vipemee.pond.LoginFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * CR-I1: how many times the stored state is written during the recording. Counted by Android's own preference files: one more "generation" is
 * one more state of the file to write (Android may write two that follow each other at once in one go, so this is the most, not the least).
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = HopMapOnMemory::class, instrumentedPackages = [
        "io.github.vipemee.hopmap.location", "io.github.vipemee.hopmap.sync", "io.github.vipemee.hopmap.auth", "io.github.vipemee.hopmap.trace",
        "io.github.vipemee.hopmap.days", "io.github.vipemee.hopmap.store", "io.github.vipemee.hopmap.util", "io.github.vipemee.hopmap.phases",
    ],
    shadows = [FakeFixes::class, FakeSteps::class, FakeMotion::class, FakeMotionSample::class],
)
class CycleWritesTest {
    private var rig: CycleRig? = null

    @After fun close() { rig?.close() }

    private fun writes(app: Context, file: String): Long = app.getSharedPreferences(file, Context.MODE_PRIVATE).let { p ->
        p.javaClass.getDeclaredField("mCurrentMemoryStateGeneration").apply { isAccessible = true }.getLong(p)
    }

    private val files = listOf("hopmap_secure_prefs", "hopmap_state", "hopmap_mls", "hopmap_runtime")

    /** Writes per check, by file, over a rest, a drive and a walk. */
    private fun perCheck(by: CycleRig.By): Map<String, Double> {
        val r = CycleRig(by).also { rig = it }
        val beats = Scene().go(4, 300, 0f, moving = false).go(8, 60, 12f).go(3, 60, 0f, moving = false).go(8, 60, 1.3f, steps = 100L, stepAgeMs = 0L).beats
        r.beat(beats.first())
        val before = files.associateWith { writes(r.app, it) }
        for (b in beats.drop(1)) r.beat(b)
        return files.associateWith { (writes(r.app, it) - before.getValue(it)) / (beats.size - 1.0) }.also { println("WRITES $by ${it.mapValues { v -> "%.1f".format(v.value) }}") }
    }

    /** One write in the whole journey: the parking was found. */
    private val rare = 1 / 22.0

    // Before CR-I1 the one file of then was written 18.7 times per check by the service and 21.9 times by the alarm, in these same journeys.

    @Test fun `the recording does not write the file with the account and the settings`() {
        val service = perCheck(CycleRig.By.SERVICE)
        assertTrue("$service", service.getValue("hopmap_secure_prefs") <= rare)
        assertEquals(0.0, service.getValue("hopmap_mls"), 0.0)
        assertTrue("$service", service.getValue("hopmap_state") <= 6.0)
    }

    @Test fun `nor does the alarm`() {
        val alarm = perCheck(CycleRig.By.ALARM)
        assertTrue("$alarm", alarm.getValue("hopmap_secure_prefs") <= rare)
        assertEquals(0.0, alarm.getValue("hopmap_mls"), 0.0)
        assertTrue("$alarm", alarm.getValue("hopmap_state") <= 6.0)
    }

    @Test fun `the MLS state is written once for a batch of twenty points`() {
        val r = CycleRig(CycleRig.By.ALARM).also { rig = it }
        val id = SecureStore.getOrCreateMemberId(r.app)
        val dav = FakeDav("https://dav.test/remote.php/dav/files/u/HopMap/solo/$id")
        val solo = SoloSync.prepare(r.app, WebDavClient(dav.client()), LoginFlow.Account("https://dav.test", "u", "secret"), "https://dav.test/remote.php/dav/files/u", id)
        fun point(n: Int) = """{"type":"Feature","geometry":{"type":"Point","coordinates":[20.0,${10 + n * 0.001}]},"properties":{"timestamp":"2027-01-15T08:${10 + n}:00Z","accuracy":5.0}}"""
        solo.publishSlot(r.app, listOf(point(0)), point(0))
        val before = files.associateWith { writes(r.app, it) }
        var savedFirst: Boolean? = null
        dav.beforePut = { savedFirst = writes(r.app, "hopmap_mls") == before.getValue("hopmap_mls") + 1 }
        assertTrue(solo.publishSlot(r.app, (1..20).map { point(it) }, point(20)))
        val n = files.associateWith { writes(r.app, it) - before.getValue(it) }
        println("WRITES batch of 20 points $n")
        assertEquals("the state is saved before the first file leaves", true, savedFirst)
        assertEquals("21 messages, one save (21 before CR-I1)", 1L, n["hopmap_mls"])
        assertEquals(0L, n["hopmap_secure_prefs"])
        assertEquals(2, dav.files.keys.count { "/hist/" in it })
    }
}
