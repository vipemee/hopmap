package io.github.vipemee.hopmap.mls

import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Invitations found among received shares, with `path` as Nextcloud gives it: the recipient's. */
class ReceivedInviteTest {
    private val gid = "0123456789abcdef0123456789abcdef"
    private val other = "fedcba9876543210fedcba9876543210"
    private val secret = JoinAuth.newSecret()
    private val account = DavCredentials.Account("bob", "pw")
    private val base = "https://dav.test/remote.php/dav/files/bob"

    private fun share(
        path: String,
        note: String = GroupRepository.serverSideInvite(gid, secret, "claimed"),
        owner: String = "alice",
        shareType: Int = 0,
        itemType: String = "folder",
    ) = JSONObject().put("id", 1).put("uid_owner", owner).put("path", path).put("file_target", path)
        .put("permissions", 15).put("note", note).put("share_type", shareType).put("item_type", itemType)

    private fun repo(vararg shares: JSONObject): GroupRepository {
        val body = JSONObject().put("ocs", JSONObject().put("data", JSONArray(shares.toList()))).toString()
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val ocs = chain.request().url.encodedPath.startsWith("/ocs/")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (ocs) 200 else 404)
                .message("x").body((if (ocs) body else "").toResponseBody("application/json".toMediaType())).build()
        }).build()
        return GroupRepository(WebDavClient(http), MlsKmpEngine())
    }

    private fun pending(vararg shares: JSONObject, known: Set<String> = emptySet()) =
        repo(*shares).findPendingInvites("https://dav.test", account, base, known).map { InviteLink.parse(it)!! }

    @Test fun recipientPathsAreFoundAndTheInviterIsTheOwner() {
        for (path in listOf("/$gid", "/Shared/$gid", "/My shares/$gid (2)")) {
            val invite = pending(share(path)).single()
            assertEquals(path, gid, invite.groupId)
            assertEquals(secret, invite.joinSecret)
            assertEquals("alice", invite.inviter)
        }
    }

    @Test fun sharesThatAreNotOurInvitationAreIgnored() {
        val ignored = listOf(
            share("/Holiday photos"),
            share("/x$gid"),
            share("/$gid backup"),
            share("/$gid/sub"),
            share("/$other"), // note names another group than the folder
            share("/$gid", note = "hello"),
            share("/$gid", note = InviteLink.build(gid)), // no join secret
            share("/$gid", owner = ""),
            share("/$gid", shareType = 1), // group share
            share("/$gid", itemType = "file"),
        )
        for (s in ignored) assertTrue(s.toString(), pending(s).isEmpty())
        assertTrue(pending(share("/$gid"), known = setOf(gid)).isEmpty())
    }

    @Test fun theFolderUnderItsOwnNameWinsOverARenamedOne() {
        val invite = pending(share("/$gid (2)", owner = "mallory"), share("/$gid")).single()
        assertEquals("alice", invite.inviter)
    }

    @Test fun groupRootIsTheMountPointAndPassesTheFolderGuard() {
        for ((path, mount) in listOf(
            "/$gid" to "/$gid",
            "/Shared/$gid" to "/Shared/$gid",
            "/My shares/$gid (2)" to "/My%20shares/$gid%20(2)",
        )) {
            val root = repo(share(path)).resolveSharedGroupRoot("https://dav.test", account, base, gid)
            assertEquals(base + mount, root)
            assertTrue(root, WebDavClient.isAllowedDavPath(java.net.URI(root).path))
        }
    }
}
