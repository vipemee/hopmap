package io.github.vipemee.hopmap.store

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.github.vipemee.hopmap.HopMapApp
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.auth.SplitPrefs
import io.github.vipemee.hopmap.auth.StoreFiles
import io.github.vipemee.hopmap.group.FakeKeys
import io.github.vipemee.hopmap.group.HopMapOnMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.InvocationTargetException
import javax.crypto.spec.SecretKeySpec

/** CR-I1: the stored values in several files, and the move of an existing install. Invented values only. */
@RunWith(RobolectricTestRunner::class)
@Config(application = HopMapOnMemory::class, sdk = [34])
class CrI1SplitStoreTest {
    private val app get() = RuntimeEnvironment.getApplication() as HopMapOnMemory
    private val old = "hopmap_secure_prefs"

    private class Killed : Error()

    /** The start of the app writes too: it must be over. */
    @Before fun started() {
        Thread.getAllStackTraces().keys.filter { it.name == HopMapApp.START_THREAD }.forEach { it.join(20_000) }
        // each application of the simulated phone has its own files: the store of the test before is closed
        TraceStore::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        FakeKeys.keys["hopmap_store_mac_v1"] = SecretKeySpec(ByteArray(32) { it.toByte() }, "HmacSHA256")
    }

    /** Everything an existing install holds that must survive, in the one file of before. */
    private val before = mapOf<String, Any>(
        "server" to "https://cloud.example", "login_name" to "alice", "app_password" to "app-secret", "device_id" to "ab".repeat(16),
        "solo_mls_state_b64" to "AAECAwQF+/==", "viewer_passphrase" to "P".repeat(43), "own_username" to "Alix", "user_retention_days" to 77,
        "group_share_consent" to setOf("g1", "g2"), "sharing_active" to true, "mv_probation" to 0f,
        "own_last_position_json" to """{"type":"Feature","geometry":{"type":"Point","coordinates":[20.0,10.0]}}""", "last_published_ts" to 5L,
        "last_published_ts_g1@3" to 6L, "viewer_base_id" to 7L, "watch_state" to """{"from":"m1"}""",
        "movement_class" to "vehicle", "next_fix_due_ts" to 8L, "displacement_seen" to true, "last_check_src" to "gps", "status_seq" to 9L,
    )

    /** As in a new process: what is only in memory is gone, the files are read again. */
    private fun newProcess() {
        val cache = Class.forName("android.app.ContextImpl").getDeclaredField("sSharedPrefsCache").apply { isAccessible = true }
        Class.forName("android.app.QueuedWork").getDeclaredMethod("waitToFinish").apply { isAccessible = true }.invoke(null)
        cache.set(null, null)
        // a context keeps its own map of files, not of values: nothing more to drop
        SecureStore::class.java.getDeclaredField("prefsInstance").apply { isAccessible = true }.set(SecureStore, null)
    }

    private fun sealed(file: String): SharedPreferences = EncryptedSharedPreferences.create(
        app, file, MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    private fun file(name: String) = File(app.dataDir, "shared_prefs/$name.xml")

    private fun install() {
        newProcess()
        for (f in listOf(old, StoreFiles.MLS, StoreFiles.STATE, StoreFiles.RUNTIME)) file(f).delete()
        newProcess()
        val e = sealed(old).edit()
        @Suppress("UNCHECKED_CAST")
        for ((k, v) in before) when (v) {
            is String -> e.putString(k, v)
            is Long -> e.putLong(k, v)
            is Int -> e.putInt(k, v)
            is Boolean -> e.putBoolean(k, v)
            is Float -> e.putFloat(k, v)
            else -> e.putStringSet(k, v as Set<String>)
        }
        check(e.commit())
        newProcess()
    }

    /** Opens the store as the app does; [killAt]: the app stops at that step (0 = before anything, counted over all the files). */
    private fun open(killAt: Int = Int.MAX_VALUE): SharedPreferences? {
        var n = 0
        val step = { _: String -> if (++n == killAt) throw Killed() }
        val m = SecureStore::class.java.getDeclaredMethod("open", Context::class.java, Function1::class.java).apply { isAccessible = true }
        return try { m.invoke(SecureStore, app, step) as SharedPreferences } catch (e: InvocationTargetException) {
            if (e.targetException !is Killed) throw e.targetException
            null
        }
    }

    @Test fun `an existing install loses nothing, wherever the app is stopped`() {
        for (killAt in 1..9) {
            install()
            assertNull("stopped at step $killAt", open(killAt))
            newProcess()
            val store = open()!!
            assertEquals("after a stop at step $killAt", before, store.all.toMap())
            newProcess()
            assertEquals("and at the start after it", before, open()!!.all.toMap())
        }
    }

    @Test fun `after the move each value is in one place, and only times and counters are in clear`() {
        install()
        open(); newProcess()
        val runtime = app.getSharedPreferences(StoreFiles.RUNTIME, Context.MODE_PRIVATE).all.keys - SplitPrefs.MARK
        assertEquals(setOf("movement_class", "next_fix_due_ts", "displacement_seen", "last_check_src", "status_seq"), runtime)
        assertEquals(setOf("solo_mls_state_b64"), sealed(StoreFiles.MLS).all.keys - SplitPrefs.MARK)
        val left = sealed(old).all.keys
        assertTrue(left.none { it in StoreFiles.RUNTIME_KEYS || it in StoreFiles.STATE_KEYS || it in StoreFiles.MLS_KEYS || it.startsWith(StoreFiles.STATE_PREFIX) })
        val clear = listOf(old, StoreFiles.MLS, StoreFiles.STATE).joinToString("") { file(it).readText() }
        for (secret in listOf("app-secret", "coordinates", "vehicle", "P".repeat(43), "movement_class")) assertFalse(secret, secret in clear)
        assertTrue("no key is in two lists", (StoreFiles.RUNTIME_KEYS intersect StoreFiles.STATE_KEYS).isEmpty())
        // Whatever names a position, a place, a group, a member, a pairing or a key is not in the list of what is written in clear.
        val private = Regex("position|coord|lat|lon|place|member|group|viewer|pass|key|token|mls|account|login|server|id$|_id_|state_b64|json")
        assertEquals(emptyList<String>(), StoreFiles.RUNTIME_KEYS.filter { private.containsMatchIn(it.replace("late", "")) && it != "displacement_seen" })
    }

    @Test fun `a newer value is never replaced by the old copy`() {
        install()
        open(1) // the first file was copied, its old values are still there
        newProcess()
        val s = open()!!
        assertTrue(s.edit().putString("solo_mls_state_b64", "NEWER").putLong("status_seq", 10L).commit())
        newProcess()
        assertEquals("NEWER", open()!!.getString("solo_mls_state_b64", null))
        assertEquals(10L, open()!!.getLong("status_seq", 0L))
    }

    @Test fun `when the copy cannot be written the old place stays the only one`() {
        install()
        val main = sealed(old)
        val full = object : SharedPreferences by app.getSharedPreferences("full_disk", Context.MODE_PRIVATE) {
            override fun edit(): SharedPreferences.Editor {
                val e = app.getSharedPreferences("full_disk", Context.MODE_PRIVATE).edit()
                return java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { p, m, a ->
                    if (m.name == "commit") false else { m.invoke(e, *(a ?: emptyArray())); p }
                } as SharedPreferences.Editor
            }
        }
        assertFalse(SplitPrefs.Part(full) { it in StoreFiles.RUNTIME_KEYS }.adopt(main, { true }))
        assertFalse(SplitPrefs.Part(app.getSharedPreferences("other", 0)) { it in StoreFiles.RUNTIME_KEYS }.adopt(main, { false }))
        assertEquals(before, main.all.toMap())
    }

    @Test fun `sign out, delete all my trace and clear all reach every file`() {
        install()
        SecureStore::class.java.getDeclaredField("prefsInstance").apply { isAccessible = true }.set(SecureStore, open())
        SecureStore.clearOwnTrace(app)
        assertNull(SecureStore.loadOwnLastPosition(app))
        assertEquals("the pairing stays", "P".repeat(43), SecureStore.loadViewerPassphrase(app))
        SecureStore.saveAccount(app, null)
        SecureStore.clearAccountData(app)
        newProcess()
        val s = open()!!
        for (k in listOf("app_password", "solo_mls_state_b64", "viewer_passphrase", "viewer_resealed_at", "last_published_ts", "last_published_ts_g1@3", "sign_out_pending")) assertFalse(k, s.contains(k))
        assertEquals("this phone and its settings stay", "ab".repeat(16) to 77, s.getString("device_id", null) to s.getInt("user_retention_days", 0))
        assertTrue(s.edit().clear().commit())
        newProcess()
        assertEquals(emptyMap<String, Any>(), open()!!.all.toMap())
    }

    @Test fun `a flag that says something is still to be done goes last`() {
        install()
        val s = open()!!
        val order = ArrayList<String>()
        fun spy(name: String): SharedPreferences = object : SharedPreferences by s {
            override fun edit(): SharedPreferences.Editor = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { p, m, _ ->
                if (m.name == "commit") { order += name; true } else p
            } as SharedPreferences.Editor
        }
        val split = SplitPrefs(spy("main"), listOf(SplitPrefs.Part(spy("mls")) { it == "solo_mls_state_b64" }))
        split.edit().remove("sign_out_pending").remove("solo_mls_state_b64").commit()
        assertEquals(listOf("mls", "main"), order)
    }

    @Test fun `an equal value costs no write, except for a commit`() {
        install()
        val s = open()!!
        fun gen() = app.getSharedPreferences(StoreFiles.STATE, 0).let { p -> p.javaClass.getDeclaredField("mCurrentMemoryStateGeneration").apply { isAccessible = true }.getLong(p) }
        val g = gen()
        s.edit().putLong("viewer_base_id", 7L).remove("trace_thin_state").apply()
        assertEquals(g, gen())
        assertTrue(s.edit().putLong("viewer_base_id", 7L).commit())
        assertEquals(g + 1, gen())
    }
}
