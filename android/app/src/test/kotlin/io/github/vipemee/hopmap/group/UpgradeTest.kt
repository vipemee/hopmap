package io.github.vipemee.hopmap.group

import android.content.SharedPreferences
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import io.github.vipemee.hopmap.HopMapApp
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.pairing.Pairing
import io.github.vipemee.hopmap.sync.SoloSync
import io.github.vipemee.pond.MlsKmpEngine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val SERVER = "https://127.0.0.1:1" // nothing answers there
private const val DEVICE = "0123456789abcdef0123456789abcdef"
private val passphrase = "P".repeat(43)

/** The names and values as 0.1.0-beta42 stored them, on purpose without the constants of today. */
private fun beta42(p: SharedPreferences, groups: Boolean, solo: ByteArray) {
    val e = p.edit()
        .putString("server", SERVER).putString("login_name", "alice").putString("app_password", "app-secret")
        .putString("device_id", DEVICE)
        .putString("solo_mls_state_b64", Base64.encodeToString(solo, Base64.NO_WRAP))
        .putString("viewer_passphrase", passphrase).putString("own_username", "Alix").putInt("own_style", 5)
        .putLong("group_vehicle_upload_interval_ms", 45_000L).putInt("user_retention_days", 77)
        .putString("own_last_position_json", position("2026-12-26T10:00:00.000Z"))
        .putBoolean("sharing_active", true)
    if (groups) {
        fun session(gid: String, mode: String) = JSONObject().put("server", SERVER).put("groupId", gid).put("groupName", "Old").put("memberId", "m-$gid")
            .put("role", "ADMIN").put("davMode", mode).put("webdavBase", "$SERVER/remote.php/webdav/HopMap/$gid").put("retentionDays", 30)
        e.putString("group_server", SERVER).putString("group_id", "g1").putString("group_name", "Old").putString("member_id", "m-g1").putString("role", "ADMIN")
            .putString("dav_mode", "ACCOUNT").putString("webdav_base", "$SERVER/remote.php/webdav/HopMap/g1").putString("invite_link", "hopmap://join#x")
            .putString("group_sessions", JSONArray().put(session("g1", "ACCOUNT")).put(session("g2", "ACCOUNT")).put(session("g3", "PUBLIC_LINK")).toString())
            .putString("mls_state_g1", "AAAA").putString("mls_state_b64", "AAAA").putLong("group_joined_at_g1", 5L)
            .putStringSet("group_share_consent", setOf("g1")).putString("pending_invite_link", "hopmap://join#y")
    }
    check(e.commit())
}

/** Starts as after the update: the real application, on what the earlier version left. */
open class UpdatedApp : HopMapApp() {
    protected open val oldGroups get() = true
    lateinit var solo: ByteArray

    override fun onCreate() {
        startSecrets(this)
        MlsKmpEngine(persister = { solo = it }).createGroup("cd".repeat(16), DEVICE)
        beta42(secrets(this), oldGroups, solo)
        super.onCreate()
    }
}

class UpdatedAppWithoutGroups : UpdatedApp() {
    override val oldGroups get() = false
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = UpdatedApp::class)
class UpgradeTest {
    private val app: UpdatedApp get() = ApplicationProvider.getApplicationContext()

    private fun started() = waitFor("start") { secrets(app).getBoolean("old_groups_forgotten", false) }

    private fun accountTraceSettingsAndPairingAreKept() {
        assertEquals("$SERVER alice app-secret", app.pond.account!!.let { "${it.server} ${it.login} ${it.appPassword}" })
        assertEquals(DEVICE, SecureStore.getOrCreateMemberId(app))
        assertArrayEquals(app.solo, SecureStore.loadSoloMlsState(app))
        assertEquals("cd".repeat(16), MlsKmpEngine().also { it.importState(SecureStore.loadSoloMlsState(app)!!) }.groupId)
        assertTrue(Pairing.isPaired(app))
        assertEquals(passphrase, SecureStore.loadViewerPassphrase(app))
        assertEquals("Alix", SecureStore.loadOwnUsername(app))
        assertEquals(5, SecureStore.loadOwnStyle(app))
        assertEquals(77, SecureStore.loadUserRetentionDays(app))
        assertEquals(45_000L, SecureStore.loadGroupVehicleUploadIntervalMs(app))
        assertEquals(position("2026-12-26T10:00:00.000Z"), SecureStore.loadOwnLastPosition(app))
        assertTrue(SecureStore.loadSharingActive(app))
    }

    @Test fun onlyTheOldGroupsAreForgotten() {
        started()
        accountTraceSettingsAndPairingAreKept()
        assertTrue(app.pond.views.isEmpty())
        val left = secrets(app).all.keys
        val old = listOf("group_id", "group_server", "group_name", "group_sessions", "member_id", "webdav_base", "invite_link", "pending_invite_link",
            "mls_state_b64", "mls_state_g1", "group_joined_at_g1", "group_share_consent")
        assertEquals(emptyList<String>(), old.filter { it in left })
        assertFalse(SecureStore.isGroupSharingEnabled(app, "g1"))
    }

    @Test fun theOwnPositionIsStillToBeRemovedFromTheOldGroupsAndTheUserIsToldOnce() {
        started()
        background { GroupSync.removeWithdrawn(app) } // no network
        assertEquals(
            setOf("$SERVER/remote.php/webdav/HopMap/g1/pos/m-g1.bin", "$SERVER/remote.php/webdav/HopMap/g2/pos/m-g2.bin"),
            SecureStore.loadPositionsToRemove(app),
        )
        assertTrue(SecureStore.hasOldGroupsNotice(app))
        SecureStore.clearOldGroupsNotice(app)
        SecureStore.forgetOldGroups(app)
        assertFalse(SecureStore.hasOldGroupsNotice(app))
        accountTraceSettingsAndPairingAreKept()
    }

    @Config(application = UpdatedAppWithoutGroups::class)
    @Test fun withoutAnOldGroupNothingIsSaid() {
        started()
        accountTraceSettingsAndPairingAreKept()
        assertFalse(SecureStore.hasOldGroupsNotice(app))
        assertTrue(SecureStore.loadPositionsToRemove(app).isEmpty())
    }

    /** config.bin of the private trace, as 0.1.0-beta42 wrote it. */
    @Test fun theDescriptionOfThePrivateTraceKeepsItsFormat() = assertEquals(
        """{"version":1,"groupId":"g","name":"solo","retentionDays":30,"createdBy":"m","createdAt":"t","members":[{"memberId":"m","role":"ADMIN","addedAt":"t"}]}""",
        SoloSync.config("g", "m", 30, "t"),
    )
}
