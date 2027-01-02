package io.github.vipemee.hopmap.sync

import io.github.vipemee.pond.LoginFlow
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.group.HopMapOnMemory
import io.github.vipemee.hopmap.group.secrets
import io.github.vipemee.hopmap.mls.SealedKey
import io.github.vipemee.hopmap.pairing.Pairing
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** CR-X3: from version 1 to version 2 of the seal, as the viewer of docs/SEAL-V2.md would see the server. Synthetic data only. */
@RunWith(RobolectricTestRunner::class)
@Config(application = HopMapOnMemory::class, sdk = [34])
class ViewerSealRolloutTest {
    private val app get() = RuntimeEnvironment.getApplication() as HopMapOnMemory
    private val p1 = "P".repeat(43)
    private val p2 = "Q".repeat(43)
    private val base = "keystore.sealed.viewer"
    private lateinit var id: String
    private lateinit var dav: FakeDav
    private lateinit var solo: SoloSync

    @Before fun setUp() {
        id = SecureStore.getOrCreateMemberId(app)
        dav = FakeDav("https://dav.test/remote.php/dav/files/u/HopMap/solo/$id")
        solo = SoloSync.prepare(app, WebDavClient(dav.client()), LoginFlow.Account("https://dav.test", "u", "secret"), "https://dav.test/remote.php/dav/files/u", id)
        SecureStore.saveViewerDeltaEnabled(app, true)
        point(0)
    }

    private val start = System.currentTimeMillis() - 3_600_000L
    private fun point(n: Int) {
        val ts = java.time.Instant.ofEpochMilli(start + n * 60_000L).toString().substring(0, 19) + "Z"
        val g = """{"type":"Feature","geometry":{"type":"Point","coordinates":[10.0,${50 + n * 0.01}]},"properties":{"timestamp":"$ts","accuracy":5.0}}"""
        SecureStore.saveOwnTracePoint(app, g)
        SecureStore.saveOwnLastPosition(app, g)
    }

    private fun bytes(name: String) = dav.files.getValue(dav.path(name))
    private fun version(name: String) = SealedKey.versionOf(bytes(name))
    private fun open(name: String, pass: String = p1) = SealedKey.openV2(bytes(name), pass, name, id).let { it.first to JSONObject(String(it.second)) }
    private fun deltas() = dav.files.keys.filter { "/viewer-delta/" in it }.map { it.substringAfter("$id/") }.sorted()

    /** The viewer asks; the phone checks and notes what it says. */
    private fun ask(pass: String = p1, seal: Int? = 2, ageMin: Long = 0): WatchChecker.Result {
        val at = System.currentTimeMillis() - ageMin * 60_000
        val o = JSONObject(WatchRequest.build("r$at", at, at + 60_000, "viewer")).apply { if (seal != null) put("seal", seal) }
        dav.put("watch.req", "")
        dav.files[dav.path("watch.req")] = WatchSeal.seal(WatchSeal.KIND_REQUEST, o.toString().toByteArray(), pass, id)
        val mine = SecureStore.loadViewerPassphrase(app)!!
        return WatchChecker.checkSolo(WebDavClient(dav.client()), DavCredentials.Account("u", "secret"), dav.base, id, mine, System.currentTimeMillis(), WatchRequest.Params(), WatchRequest.State())
            .also { WatchChecker.noteSeal(app, mine, it) }
    }

    @Test fun `version 1 until the viewer says it reads 2, then for good`() {
        Pairing.publishFirstCopy(app, solo, p1)
        assertEquals(1, version(base))
        ask(seal = null)
        Pairing.resealViewerIfDue(app, solo) // deltas on: a first base with an id
        assertEquals(1, version(base))
        val v1Id = JSONObject(String(SealedKey.unseal(bytes(base), p1))).getString("baseId")

        assertEquals("a request that is too old still says what the viewer reads", "expired", ask(ageMin = 60).outcome)
        assertTrue(Pairing.viewerCopyDue(app))
        Thread.sleep(2)
        Pairing.resealViewerIfDue(app, solo)
        val (gen1, first) = open(base)
        assertNotEquals(v1Id, first.getString("baseId"))
        assertTrue("done once", !Pairing.viewerCopyDue(app))

        point(1)
        SecureStore.saveViewerLastUploadAt(app, 0L)
        SecureStore.saveViewerResealedAt(app, System.currentTimeMillis() - 2 * 3_600_000L)
        Pairing.resealViewerIfDue(app, solo)
        val name = deltas().single()
        val (gen2, delta) = open(name)
        assertTrue("the generation grows over all the files", gen2 > gen1)
        assertEquals(first.getString("baseId"), delta.getString("baseId"))

        ask(seal = null) // an older viewer opened once: the phone does not go back
        SecureStore.saveViewerResealedAt(app, 1L)
        Pairing.resealViewerIfDue(app, solo)
        assertTrue(open(base).first > gen2)
    }

    @Test fun `the switch makes parking due, also when it did not change`() {
        Pairing.publishFirstCopy(app, solo, p1)
        SecureStore.saveParkingUploadEnabled(app, true)
        SecureStore.saveDaysUploadState(app, DaysUpload.State(parkingSeq = 4, parkingSig = "1:false").toJson().toString())
        SecureStore.saveDaysUploadDirty(app, false)
        assertTrue(!DaysUploadRunner.due(app, System.currentTimeMillis()))
        ask()
        assertTrue(DaysUploadRunner.due(app, System.currentTimeMillis()))
    }

    @Test fun `a new pairing starts again at version 1, and an old request says nothing to it`() {
        Pairing.publishFirstCopy(app, solo, p1)
        ask()
        Pairing.publishFirstCopy(app, solo, p2)
        assertEquals(1, version(base))
        assertEquals("sealed for the other pairing", 0, ask(pass = p1).viewerSeal)
        Pairing.resealViewerIfDue(app, solo)
        assertEquals(1, version(base))
        ask(pass = p2)
        Pairing.resealViewerIfDue(app, solo)
        open(base, p2)
    }

    @Test fun `the unpair marker has the seal of the pairing it ends`() {
        Pairing.publishFirstCopy(app, solo, p1)
        ask()
        Pairing.resealViewerIfDue(app, solo)
        val gen = open(base).first
        Pairing.unpair(app, solo)
        assertTrue(open(ViewerUnpairMarker.FILE).first > gen)
        assertNull(dav.files[dav.path(base)])
        assertNull(SecureStore.loadViewerPassphrase(app))
        assertTrue(!secrets(app).contains("viewer_seal"))

        Pairing.publishFirstCopy(app, solo, p2)
        Pairing.unpair(app, solo)
        assertEquals(1, version(ViewerUnpairMarker.FILE))
    }

    @Test fun `the generation is stored before the upload, a failed one leaves a gap`() {
        Pairing.publishFirstCopy(app, solo, p1)
        ask()
        dav.forcePut = { 507 }
        Pairing.resealViewerIfDue(app, solo)
        val stored = ViewerSeal.stateFor(secrets(app).getString("viewer_seal", null), p1)
        assertTrue(stored.gen > 0 && stored.baseVersion == 1)
        dav.forcePut = { null }
        assertTrue("still due", Pairing.viewerCopyDue(app))
        Pairing.resealViewerIfDue(app, solo)
        assertTrue(open(base).first > stored.gen)
    }

    @Test fun `the clock set back never lowers the generation`() {
        assertEquals(1001L, ViewerSeal.nextGen(1000L, 5L))
        assertEquals(2000L, ViewerSeal.nextGen(1000L, 2000L))
        val s = ViewerSeal.State(ViewerSeal.pairingOf(p1), 2, 9, 2)
        assertEquals("back to a new pairing", 1, ViewerSeal.stateFor(s.toJson(), p2).version)
        assertEquals(9L, ViewerSeal.stateFor(s.toJson(), p1).gen)
        assertEquals("damaged", 1, ViewerSeal.stateFor("{", p1).version)
        assertEquals("a typed passphrase stays at 1", 1, ViewerSeal.declared(ViewerSeal.State("x"), 2, "typed by hand").version)
    }

    @Test fun `a seal taken before the pairing ended writes nothing afterwards`() {
        Pairing.publishFirstCopy(app, solo, p1)
        ask()
        val old = SecureStore.viewerSeal(app, p1)
        Pairing.unpair(app, solo)
        assertThrows(IllegalStateException::class.java) { old.seal(base, ByteArray(1)) }
    }
}
