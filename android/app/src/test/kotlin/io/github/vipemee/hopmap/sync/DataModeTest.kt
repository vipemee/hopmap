package io.github.vipemee.hopmap.sync

import androidx.appcompat.app.AlertDialog
import android.widget.CheckBox
import android.widget.RadioButton
import io.github.vipemee.hopmap.HopMapApp
import io.github.vipemee.hopmap.R
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.FakeKeys
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.location.AdaptiveInterval
import io.github.vipemee.hopmap.mls.SealedKey
import io.github.vipemee.hopmap.pairing.Pairing
import io.github.vipemee.hopmap.store.TraceStore
import io.github.vipemee.hopmap.ui.ModesActivity
import io.github.vipemee.hopmap.webdav.WebDavClient
import io.github.vipemee.pond.LoginFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** M3: the real upload slot against a server in memory, in both data modes. Invented positions. */
@RunWith(RobolectricTestRunner::class)
@Config(application = HopMapOnMemory::class, sdk = [34])
class DataModeTest {
    private val app get() = RuntimeEnvironment.getApplication() as HopMapOnMemory
    private val pass = "P".repeat(43)
    private lateinit var id: String
    private lateinit var dav: FakeDav
    private val start = System.currentTimeMillis() - 3_600_000L

    private fun http(client: OkHttpClient?) = WebDavClient::class.java.getDeclaredField("sharedHttp").apply { isAccessible = true }.set(null, client)

    @Before fun setUp() {
        Thread.getAllStackTraces().keys.filter { it.name == HopMapApp.START_THREAD }.forEach { it.join(20_000) }
        // each application of the simulated phone has its own files: the store of the test before is closed
        TraceStore::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        FakeKeys.keys["hopmap_store_mac_v1"] = javax.crypto.spec.SecretKeySpec(ByteArray(32) { it.toByte() }, "HmacSHA256")
        id = SecureStore.getOrCreateMemberId(app)
        dav = FakeDav("https://dav.test/remote.php/dav/files/u/HopMap/solo/$id")
        dav.folders += "/remote.php/dav/files/u"
        WebDavClient.clearAccountBaseCache()
        SoloSync.forgetEngine()
        WebDavClient::class.java.getDeclaredField("sharedHttpTimeoutMs").apply { isAccessible = true }.set(null, SecureStore.loadDavHttpTimeoutMs(app))
        WebDavClient.appContext = app
        http(dav.client())
        SecureStore.saveAccount(app, LoginFlow.Account("https://dav.test", "u", "secret"))
        SecureStore.saveSharingActive(app, true)
        NetBackoff.reset(app, "test")
    }

    @After fun tearDown() { http(null); SoloSync.forgetEngine(); WebDavClient.clearAccountBaseCache() }

    private fun time(n: Int) = (start / 1000 + n * 60L) * 1000L
    private fun point(n: Int) {
        val ts = java.time.Instant.ofEpochMilli(time(n)).toString().substring(0, 19) + ".000Z"
        val g = """{"type":"Feature","geometry":{"type":"Point","coordinates":[10.0,${50 + n * 0.01}]},"properties":{"timestamp":"$ts","accuracy_m":5.0,"provider":"gps"}}"""
        SecureStore.saveOwnTracePoint(app, g)
        SecureStore.saveOwnLastPosition(app, g)
        UploadPacer.defer(app, g)
    }

    /** One upload slot; the files it wrote or deleted. */
    private fun slot(): List<String> {
        SecureStore.saveLastSoloUploadTs(app, 0L)
        dav.requests.clear()
        // as on the phone: a slot never runs on the main thread, and the main thread stays free
        var failed: Throwable? = null
        val t = kotlin.concurrent.thread { try { runBlocking { UploadPacer.runSlot(app) } } catch (e: Throwable) { failed = e } }
        val until = System.nanoTime() + 60_000_000_000L
        while (t.isAlive && System.nanoTime() < until) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(5) }
        assertFalse("the slot did not end", t.isAlive)
        failed?.let { throw it }
        return dav.requests.filter { !it.startsWith("GET") && !it.startsWith("PROPFIND") }.map { it.substringBefore(" ->").replace(dav.path(""), "") }
    }

    private fun solo() = SoloSync.prepare(app, WebDavClient(dav.client()), SecureStore.loadAccount(app)!!, "https://dav.test/remote.php/dav/files/u", id)
    private fun pair() = Pairing.publishFirstCopy(app, solo(), pass)
    private fun status() = JSONObject(String(WatchSeal.open(dav.files.getValue(dav.path("status.sealed")), WatchSeal.KIND_STATUS, pass, id)!!))
    private fun base() = JSONObject(String(SealedKey.unseal(dav.files.getValue(dav.path("keystore.sealed.viewer")), pass)))
    private fun copies() = dav.files.filterKeys { !it.endsWith("/pos.bin") && !it.endsWith("/status.sealed") && !it.endsWith("/config.bin") }.mapValues { it.value.toList() }

    /** Everything Full writes is on the server, days and parking too. */
    private fun full() {
        SecureStore.saveDaysUploadEnabled(app, true)
        point(0); point(1)
        pair()
        slot()
        dav.folders += dav.path("days")
        dav.put("days/2026-01.sealed", "x"); dav.put("parking.sealed", "x")
        assertTrue(dav.files.keys.any { "/hist/" in it })
        assertEquals("full", status().getString("dataMode"))
        assertFalse("as before: no position in the status", status().has("fix"))
    }

    @Test fun `the minimum writes the position and the status, nothing else, and deletes nothing`() {
        full()
        assertTrue(DataMode.toMinimum(app, deleteCopies = false))
        SecureStore.saveLastPurgeTs(app, 0L) // the purge of old days would be due
        val before = copies()
        dav.requests.clear()
        for (n in 2..6) {
            point(n)
            val wrote = slot()
            assertEquals(setOf("PUT status.sealed", "PUT pos.bin"), wrote.toSet())
            assertEquals("one status in a slot", 1, wrote.count { it == "PUT status.sealed" })
            assertFalse("no listing of folders", dav.requests.any { it.startsWith("PROPFIND") })
            val reads = dav.requests.filter { it.startsWith("GET") }.map { it.substringAfterLast('/').substringBefore(' ') }.toSet()
            assertTrue("$reads", reads.all { it == "watch.req" })
        }
        assertEquals(before, copies())
        assertEquals("the new points wait on the phone", 5, SecureStore.pendingPositionCount(app))
    }

    @Test fun `every status carries the last position with its own time, again only when it changed`() {
        full()
        DataMode.toMinimum(app, deleteCopies = false)
        assertEquals("the new mode is told although nothing else changed", listOf("PUT status.sealed"), slot())
        assertEquals("minimum", status().getString("dataMode"))
        assertEquals(time(1), status().getJSONObject("fix").getLong("t"))
        assertEquals("nothing new, nothing written", emptyList<String>(), slot())
        point(2)
        slot()
        val fix = status().getJSONObject("fix")
        assertEquals(time(2), fix.getLong("t"))
        assertEquals(50.02, fix.getDouble("lat"), 1e-9)
        assertEquals(10.0, fix.getDouble("lon"), 1e-9)
        assertEquals(5.0, fix.getDouble("accM"), 1e-9)
        assertNull("a group is not told", StatusPublisher.groupProperty(app)!!.opt("dataMode"))
        assertNull(StatusPublisher.groupProperty(app)!!.opt("fix"))
    }

    @Test fun `back to full sends what waited and the whole copy`() {
        full()
        DataMode.toMinimum(app, deleteCopies = false)
        slot()
        point(2); point(3)
        slot()
        DataMode.toFull(app)
        val hist = dav.files.keys.count { "/hist/" in it }
        slot()
        assertEquals("full", status().getString("dataMode"))
        assertFalse(status().has("fix"))
        assertEquals(4, base().getJSONArray("filtered").length())
        assertTrue(dav.files.keys.count { "/hist/" in it } > hist)
        assertEquals(0, SecureStore.pendingPositionCount(app))
    }

    @Test fun `the copies go only when it was asked, and come back with full`() {
        full()
        assertTrue(DataMode.toMinimum(app, deleteCopies = true))
        assertEquals("an empty copy says the desktop app is still paired", setOf(dav.path("keystore.sealed.viewer")), copies().keys)
        assertEquals(0, base().getJSONArray("filtered").length())
        assertTrue(dav.files.containsKey(dav.path("pos.bin")) && dav.files.containsKey(dav.path("status.sealed")))
        point(2)
        slot()
        assertEquals(1, copies().size)
        DataMode.toFull(app)
        val wrote = slot()
        assertEquals(3, base().getJSONArray("filtered").length())
        assertTrue("$wrote", wrote.any { it.startsWith("PUT days/") } && wrote.any { it.startsWith("PUT hist/") })
    }

    @Test fun `a deletion that fails is tried again and does not hold back the position`() {
        full()
        dav.forceDelete = { if (it.endsWith("/hist")) 503 else null }
        assertFalse(DataMode.toMinimum(app, deleteCopies = true))
        assertTrue(DataMode.minimum(app))
        point(2)
        assertTrue("PUT pos.bin" in slot())
        assertTrue(dav.files.keys.any { "/hist/" in it })
        dav.forceDelete = { null }
        slot()
        assertFalse(dav.files.keys.any { "/hist/" in it })
        assertEquals("", SecureStore.loadServerWipePending(app))
    }

    /** [fails]: what the server cannot do until the owner is back to full. */
    private fun backToFullWithADeletionThatWaits(fails: (String) -> Boolean) {
        full()
        val old = dav.files.keys.filter { "/hist/" in it }.toSet()
        dav.forceDelete = { if (fails(it)) 503 else null }
        dav.forcePut = { if (fails(it)) 503 else null }
        assertFalse(DataMode.toMinimum(app, deleteCopies = true))
        point(2)
        slot()
        DataMode.toFull(app)
        NetBackoff.reset(app, "test")
        slot()
        assertFalse("nothing is sent that the deletion would take", dav.requests.any { it.startsWith("PUT") && it.endsWith("201") && ("/hist/" in it || "/days/" in it) })
        dav.forceDelete = { null }; dav.forcePut = { null }
        NetBackoff.reset(app, "test"); SecureStore.saveUploadFailures(app, 0)
        slot()
        assertEquals("the deletion is done", "", SecureStore.loadServerWipePending(app))
        assertTrue("the old history is gone", dav.files.keys.none { it in old })
        assertFalse(dav.files.containsKey(dav.path("parking.sealed")))
        fun complete() {
            assertEquals("the whole copy, at once", 3, base().getJSONArray("filtered").length())
            assertTrue("${dav.files.keys}", dav.files.keys.any { "/hist/" in it } && dav.files.keys.any { "/days/" in it })
        }
        complete()
        slot()
        complete()
    }

    @Test fun `back to full while the whole deletion waits`() = backToFullWithADeletionThatWaits { !it.endsWith("/status.sealed") }

    @Test fun `back to full while only the days wait`() = backToFullWithADeletionThatWaits { it.endsWith("/days") }

    @Test fun `back to full while only the history waits`() = backToFullWithADeletionThatWaits { it.endsWith("/hist") }

    @Test fun `full for a moment does not forget the deletion that waits`() {
        full()
        dav.forceDelete = { 503 }; dav.forcePut = { 503 }
        assertFalse(DataMode.toMinimum(app, deleteCopies = true))
        DataMode.toFull(app)
        DataMode.toMinimum(app, deleteCopies = false)
        dav.forceDelete = { null }; dav.forcePut = { null }
        NetBackoff.reset(app, "test")
        slot()
        assertEquals("", SecureStore.loadServerWipePending(app))
        assertEquals(setOf(dav.path("keystore.sealed.viewer")), copies().keys)
        assertEquals("the old copy of the trace is gone", 0, base().getJSONArray("filtered").length())
    }

    @Test fun `a desktop app paired with the minimum gets no trace before full`() {
        point(0); point(1)
        DataMode.toMinimum(app, deleteCopies = false)
        pair()
        assertEquals(0, base().getJSONArray("filtered").length())
        slot()
        assertNotNull(status().optJSONObject("fix"))
        DataMode.toFull(app)
        slot()
        assertEquals(2, base().getJSONArray("filtered").length())
    }

    @Test fun `signed in with the minimum, the trace of before is backed up with full`() {
        point(0); point(1)
        SecureStore.pendingPositionBatch(app, 10).forEach { SecureStore.removePendingPosition(app, it.first) }
        DataMode.toMinimum(app, deleteCopies = false)
        assertEquals(0, solo().backupLocalTrace(app))
        slot()
        assertFalse(dav.files.keys.any { "/hist/" in it })
        DataMode.toFull(app)
        slot()
        assertTrue(dav.files.keys.any { "/hist/" in it })
        assertFalse(SecureStore.loadHistoryBackupDue(app))
    }

    @Test fun `full unless minimum was chosen`() {
        assertEquals("an install that never chose", "full", DataMode.of(app))
        assertEquals("full", DataMode.read("something new"))
        assertEquals("minimum", DataMode.read("minimum"))
    }

    @Test fun `the screen asks first, and keeping the copies is the default`() {
        val screen = Robolectric.buildActivity(ModesActivity::class.java).setup().get()
        fun <T> view(i: Int) = screen.findViewById<android.view.View>(i) as T
        assertTrue(view<RadioButton>(R.id.rbFull).isChecked)
        assertTrue(view<RadioButton>(R.id.rbAccurate).isChecked)
        view<RadioButton>(R.id.rbEco).performClick()
        assertEquals(AdaptiveInterval.ECO, SecureStore.loadIntervalTargets(app))
        view<RadioButton>(R.id.rbMinimum).performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertFalse(dialog.findViewById<CheckBox>(R.id.cbDeleteCopies)!!.isChecked)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(DataMode.minimum(app))
        assertTrue(view<RadioButton>(R.id.rbFull).isChecked)

        view<RadioButton>(R.id.rbMinimum).performClick()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        val end = System.currentTimeMillis() + 10_000L
        while (view<android.widget.TextView>(R.id.tvDataStatus).text.isEmpty() && System.currentTimeMillis() < end) {
            shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20)
        }
        assertTrue(DataMode.minimum(app))
        assertEquals("", SecureStore.loadServerWipePending(app))
        assertEquals(screen.getString(R.string.data_minimum_done), view<android.widget.TextView>(R.id.tvDataStatus).text.toString())
    }
}
