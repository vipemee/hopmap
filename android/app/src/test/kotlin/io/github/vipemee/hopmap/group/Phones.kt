package io.github.vipemee.hopmap.group

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import io.github.vipemee.hopmap.HopMapApp
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.pond.Cloud
import io.github.vipemee.pond.Confinement
import io.github.vipemee.pond.LoginFlow
import io.github.vipemee.pond.Pond
import io.github.vipemee.pond.PondHost
import io.github.vipemee.pond.PondStorage
import org.robolectric.Shadows.shadowOf
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

// Phones and a server in memory, for the tests of the groups. Synthetic names only.

/** In-memory stand-in for the Android Keystore, which the simulated Android does not have. */
object FakeKeys {
    val keys = HashMap<String, SecretKey>()

    class Store : KeyStoreSpi() {
        override fun engineGetKey(alias: String, password: CharArray?): Key? = keys[alias]
        override fun engineLoad(stream: InputStream?, password: CharArray?) {}
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCreationDate(alias: String): Date? = null
        override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) {}
        override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) {}
        override fun engineSetCertificateEntry(alias: String, cert: Certificate) {}
        override fun engineDeleteEntry(alias: String) {}
        override fun engineAliases() = Collections.enumeration(keys.keys)
        override fun engineContainsAlias(alias: String) = alias in keys
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(alias: String) = alias in keys
        override fun engineIsCertificateEntry(alias: String) = false
        override fun engineGetCertificateAlias(cert: Certificate): String? = null
        override fun engineStore(stream: OutputStream?, password: CharArray?) {}
    }

    class Generator : KeyGeneratorSpi() {
        private var alias = ""
        override fun engineInit(random: SecureRandom?) {}
        override fun engineInit(params: AlgorithmParameterSpec, random: SecureRandom?) {
            alias = (params as KeyGenParameterSpec).keystoreAlias
        }
        override fun engineInit(keysize: Int, random: SecureRandom?) {}
        override fun engineGenerateKey(): SecretKey =
            SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES").also { keys[alias] = it }
    }

    fun install() {
        // another simulated Android of the same run may have left its own, with classes that do not fit here
        val there = Security.getProvider("AndroidKeyStore")
        if (there != null && there.javaClass.classLoader === FakeKeys::class.java.classLoader) return
        if (there != null) Security.removeProvider("AndroidKeyStore")
        Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "test") {
            init {
                put("KeyStore.AndroidKeyStore", Store::class.java.name)
                put("KeyGenerator.AES", Generator::class.java.name)
            }
        })
    }
}

/** The files and shares of a few accounts, each request checked by the app's guard. */
class MemoryServer {
    private class Share(val id: Long, val owner: String, val path: String, val with: String, val note: String) {
        /** Where the recipient has it: at the top of their files, until they move it. */
        @Volatile var mount = path.substringAfterLast('/')
    }
    val files = ConcurrentSkipListMap<String, ByteArray>()
    private val shares = CopyOnWriteArrayList<Share>()
    private var version = 0L
    @Volatile var offline = false
    /** Nothing under this path can be read or written. */
    @Volatile var broken: String? = null
    private val tags = ConcurrentHashMap<String, Long>()
    /** Folders made. */
    val made: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun cloud(user: String, guard: Confinement) = object : Cloud {
        private fun real(path: String): String {
            guard.check(path)
            if (offline) throw ConnectException("no network")
            if (broken?.let { path.startsWith(it) } == true) throw Cloud.Refused("HTTP 500", "")
            val share = shares.firstOrNull { it.with == user && (path == it.mount || path.startsWith(it.mount + "/")) } ?: return "$user:$path"
            return "${share.owner}:${share.path}${path.removePrefix(share.mount)}"
        }
        override fun list(path: String) = real(path).let { dir ->
            files.keys.toList().filter { it.startsWith("$dir/") }.groupBy { it.removePrefix("$dir/").substringBefore('/') }
                .map { (name, inside) -> Cloud.Entry(name, "${tags["$dir/$name"]}", inside.any { it != "$dir/$name" }) }
        }
        override fun get(path: String) = files[real(path)] ?: throw Cloud.NotFound(path)
        override fun put(path: String, data: ByteArray) {
            // As the real server: no file without its folder. Checked where a group can be older than the folder.
            val folder = real(path).substringBeforeLast('/')
            if (folder.endsWith("/${MeetingPoints.FOLDER}") && folder !in made) throw Cloud.NotFound(folder)
            tags[real(path)] = ++version
            files[real(path)] = data
        }
        override fun mkdir(path: String) {
            made.add(real(path))
        }
        /** Only a received folder, as a whole. */
        override fun move(from: String, to: String) {
            real(from)
            real(to)
            (shares.firstOrNull { it.with == user && it.mount == from } ?: throw Cloud.NotFound(from)).mount = to
        }
        override fun delete(path: String) {
            val p = real(path)
            files.keys.removeAll { it == p || it.startsWith("$p/") }
        }
        override fun resolve(typed: String) = typed.takeIf { it != user }
        override fun share(path: String, account: String, note: String): Long {
            guard.checkShare(path)
            shares.add(Share(++version, user, path, account, note))
            return version
        }
        override fun unshare(shareId: Long) { shares.removeAll { it.id == shareId } }
        override fun received() = shares.filter { it.with == user }
            .map { Cloud.Received("/${it.mount}", it.mount, it.owner, it.note, it.id) }
    }
}


fun secrets(context: Context) =
    SecureStore::class.java.getDeclaredMethod("prefs", Context::class.java).apply { isAccessible = true }.invoke(SecureStore, context) as SharedPreferences

/**
 * The secret settings are kept open for the whole process, and the tests share one: each application starts with
 * its own, empty, once the application of the test before has finished starting.
 */
fun startSecrets(context: Context) {
    FakeKeys.install()
    Thread.getAllStackTraces().keys.filter { it.name == HopMapApp.START_THREAD }.forEach { it.join(20_000) }
    SecureStore::class.java.getDeclaredField("prefsInstance").apply { isAccessible = true }.set(SecureStore, null)
    check(secrets(context).edit().clear().commit())
}

/** What the app keeps of the groups, in memory (a file cannot be replaced on Windows in the simulated Android). */
class GroupsInMemory(private val context: Context) : PondStorage {
    @Volatile private var groups: String? = null
    override fun loadAccount() = SecureStore.readAccount(context)
    override fun saveAccount(account: LoginFlow.Account?) = SecureStore.saveAccount(context, account)
    override fun loadGroups() = groups
    override fun saveGroups(text: String?) { groups = text }
}

/** HopMap itself, on a server in memory. */
class HopMapOnMemory : HopMapApp() {
    val server = MemoryServer()
    override val pond by lazy {
        Pond(object : HopMapHost(this@HopMapOnMemory) {
            override val storage: PondStorage = GroupsInMemory(this@HopMapOnMemory)
            override fun connect(account: LoginFlow.Account, guard: Confinement) = server.cloud(account.login, guard)
        })
    }

    override fun onCreate() {
        startSecrets(this)
        super.onCreate()
    }
}

/** Alice's HopMap and [bob]'s phone signed in, in one group, with the recording on. Returns the id of the group. */
fun HopMapOnMemory.together(bob: Pond): String {
    pond.signedIn(account("alice"))
    bob.signedIn(account("bob"))
    val id = pond.now { create("Family") }
    pond.now { invite(id, "bob") }
    bob.now { join(invitations().single()) }
    check(pond.syncNow() == null && bob.syncNow() == null)
    check(bob.views.single().folder == "HopMap/$id") { "the received folder is in the app's own" }
    SecureStore.saveSharingActive(this, true)
    return id
}

/** The phone of another member: the library alone. */
class OtherPhone(private val server: MemoryServer) : PondHost(), PondStorage {
    private var account: LoginFlow.Account? = null
    @Volatile private var groups: String? = null
    override val rootFolder get() = "HopMap"
    override val linkScheme get() = "hopmap"
    override val userAgent get() = "test"
    override val storage: PondStorage get() = this
    override val httpTimeoutMs get() = 1000L
    override val loginPollMs get() = 10L
    override val loginAttempts get() = 1
    override val groupFolders get() = listOf(GroupPositions.FOLDER, GroupSync.WATCH_FOLDER)
    override fun memberFiles(memberId: String) = groupFolders.map { "$it/$memberId.bin" }
    override fun connect(account: LoginFlow.Account, guard: Confinement) = server.cloud(account.login, guard)
    override fun loadAccount() = account
    override fun saveAccount(account: LoginFlow.Account?) { this.account = account }
    override fun loadGroups() = groups
    override fun saveGroups(text: String?) { groups = text }
}

/** Nothing answers at that address. */
fun account(login: String) = LoginFlow.Account("https://127.0.0.1:1", login, "secret")

fun waitFor(what: String, condition: () -> Boolean) {
    val end = System.currentTimeMillis() + 20_000
    while (true) {
        shadowOf(Looper.getMainLooper()).idle()
        if (condition()) return
        if (System.currentTimeMillis() > end) throw AssertionError("still waiting: $what")
        Thread.sleep(5)
    }
}

fun <T> Pond.now(work: Pond.Session.() -> T): T {
    var result: Result<T>? = null
    run(work) { result = it }
    waitFor("operation") { result != null }
    return result!!.getOrThrow()
}

fun Pond.syncNow(): Throwable? {
    var ended = false
    var failure: Throwable? = null
    sync {
        failure = it
        ended = true
    }
    waitFor("sync") { ended }
    return failure
}

/** Runs [work] as the app does, off the main thread. */
fun <T> background(work: () -> T): T {
    var result: Result<T>? = null
    kotlin.concurrent.thread { result = runCatching(work) }
    waitFor("background work") { result != null }
    return result!!.getOrThrow()
}

fun position(time: String, lon: Double = 2.35): String =
    """{"type":"Feature","geometry":{"type":"Point","coordinates":[$lon,48.85]},"properties":{"timestamp":"$time"}}"""
