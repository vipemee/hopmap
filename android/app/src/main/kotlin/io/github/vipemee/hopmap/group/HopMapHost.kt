package io.github.vipemee.hopmap.group

import android.app.Activity
import android.content.Context
import io.github.vipemee.hopmap.auth.SecureStore
import io.github.vipemee.hopmap.location.LocationForegroundService
import io.github.vipemee.hopmap.pairing.Pairing
import io.github.vipemee.hopmap.sync.PublishSerializer
import io.github.vipemee.hopmap.sync.SoloSync
import io.github.vipemee.hopmap.sync.SyncScheduler
import io.github.vipemee.hopmap.ui.GroupCard
import io.github.vipemee.hopmap.util.LogFile
import io.github.vipemee.hopmap.util.UsageInterceptor
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import io.github.vipemee.pond.Cloud
import io.github.vipemee.pond.Confinement
import io.github.vipemee.pond.FileStorage
import io.github.vipemee.pond.GroupView
import io.github.vipemee.pond.LoginFlow
import io.github.vipemee.pond.MurenaCloud
import io.github.vipemee.pond.PondHost
import io.github.vipemee.pond.PondStorage
import io.github.vipemee.pond.SyncWork
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** HopMap's part of the shared account and groups (library pond-kit). */
open class HopMapHost(final override val context: Context) : PondHost() {
    override val rootFolder get() = SoloSync.ROOT_FOLDER
    override val linkScheme get() = "hopmap"
    /** Also the name of the app password in Murena's security settings. */
    override val userAgent get() = "HopMap/0.1 (Android; LoginFlowV2)"

    /** The account stays where the earlier versions kept it, with the other secrets. */
    override val storage: PondStorage by lazy {
        object : FileStorage(context, "hopmap_groups") {
            override fun loadAccount() = SecureStore.readAccount(context)
            override fun saveAccount(account: LoginFlow.Account?) = SecureStore.saveAccount(context, account)
        }
    }

    override val httpTimeoutMs get() = SecureStore.loadMurenaHttpTimeoutMs(context)
    override val loginPollMs get() = SecureStore.loadLoginPollIntervalMs(context)
    override val loginAttempts get() = SecureStore.loadLoginPollMaxAttempts(context)
    override val loginExtraHosts get() = SecureStore.loadLoginExtraHosts(context)

    override val groupFolders get() = listOf(GroupPositions.FOLDER, GroupSync.WATCH_FOLDER, MeetingPoints.FOLDER)
    override fun memberFiles(memberId: String) = groupFolders.map { "$it/$memberId.bin" }

    override fun connect(account: LoginFlow.Account, guard: Confinement): Cloud = MurenaCloud(
        account.server, account.login, account.appPassword, guard, { SecureStore.loadDavHttpTimeoutMs(context) }, userAgent,
        OkHttpClient.Builder().addInterceptor(UsageInterceptor()).build(),
    )

    private val states = ConcurrentHashMap<String, String>()

    override fun log(tag: String, message: String) {
        if (tag != "state" || states.put(message.substringBefore(':'), message) != message) LogFile.log("Pond", "$tag: $message")
    }

    override fun failed(where: String, e: Throwable) = LogFile.log("Pond", "$where failed: ${LogFile.brief(e)}")

    /** A sign-out may still be cleaning up when the user signs in again. */
    private val accountLock = Any()

    override fun signedIn() {
        justSignedIn = true
        thread {
            synchronized(accountLock) {
                LogFile.log(TAG, "signed in")
                // The trace recorded without an account: the phone keeps it, Murena gets a copy.
                try {
                    val account = SecureStore.loadAccount(context) ?: return@thread
                    val dav = WebDavClient()
                    val base = dav.findAccountBase(account.server, DavCredentials.Account(account.login, account.appPassword))
                    val n = SoloSync.prepare(context, dav, account, base, SecureStore.getOrCreateMemberId(context)).backupLocalTrace(context)
                    if (n > 0) LogFile.log(TAG, "$n local point(s) backed up to Murena (local kept)")
                } catch (e: Exception) {
                    LogFile.log(TAG, "backup error: ${LogFile.brief(e)}")
                }
            }
            SyncScheduler.enqueue(context)
        }
    }

    private var left: List<GroupView> = emptyList()

    /** The recording stops; the trace, the settings, the id of this phone and what was chosen for each group stay. */
    override fun signedOut(groups: List<GroupView>) {
        left = groups.filter { it.joined }
        // Whatever happens next: what is not deleted now is deleted once this account is back.
        left.forEach { SecureStore.setPositionToRemove(context, it.id, true) }
        left.forEach { MeetingSync.forget(context, it.id) }
        LocationForegroundService.stop(context)
        SyncScheduler.cancel(context)
    }

    override fun beforeRevoke(account: LoginFlow.Account) = synchronized(accountLock) {
        val cloud = connect(account, Confinement(rootFolder) { left.map { it.folder } })
        PublishSerializer.lock.withLock { // an upload may still be running
            for (g in left) {
                val done = memberFiles(g.memberId).map { file ->
                    runCatching { cloud.delete("${g.folder}/$file") }.onFailure { failed("sign-out", it) }.isSuccess
                }
                if (done.all { it }) SecureStore.setPositionToRemove(context, g.id, false)
            }
            for (url in SecureStore.loadPositionsToRemove(context)) if ("://" in url) {
                runCatching { GroupSync.removeAt(url, account) }.onFailure { failed("sign-out", it) }
            }
        }
        if (Pairing.isPaired(context)) runCatching { Pairing.unpair(context, account) }.onFailure { failed("unpair", it) }
        SecureStore.clearAccountData(context)
        WebDavClient.clearAccountBaseCache()
        SoloSync.forgetEngine()
        LogFile.log(TAG, "signed out")
    }

    override fun joined(group: GroupView) {
        // Another account of this phone may have been in it: its answer about sharing is not this one's.
        SecureStore.forgetSharingAnswer(context, group.id)
        SecureStore.saveActiveGroup(context, group.id)
    }

    /** The newcomer cannot read what was sent before: they get the last position now, not at the next upload. */
    override fun memberAdmitted(group: GroupView) {
        thread { GroupSync.publishLast(context, group.id) }
    }

    override fun groupGone(group: GroupView, left: Boolean) {
        MeetingSync.forget(context, group.id)
        SecureStore.forgetGroup(context, group.id)
    }

    override fun syncWork(): SyncWork = GroupSync.Reading(context)

    override fun groupRows(activity: Activity, group: GroupView) = GroupCard.rows(activity, group)

    companion object {
        private const val TAG = "HopMapHost"

        /** Set by a sign-in, for the map: it then starts recording, unless the guided tour is there to ask. */
        @Volatile var justSignedIn = false
    }
}
