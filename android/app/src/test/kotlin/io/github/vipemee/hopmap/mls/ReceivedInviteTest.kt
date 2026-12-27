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

    private val gets = mutableListOf<String>() // encoded paths of the GETs
    private var listing = "" // PROPFIND answer

    private fun client(vararg shares: JSONObject): WebDavClient {
        val body = JSONObject().put("ocs", JSONObject().put("data", JSONArray(shares.toList()))).toString()
        return WebDavClient(OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            val path = req.url.encodedPath
            val (code, text) = when {
                path.startsWith("/ocs/") -> 200 to body
                req.method == "PROPFIND" && listing.isNotEmpty() -> 207 to listing
                req.method == "GET" -> { gets += path; 200 to "welcome" }
                else -> 404 to ""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }).build())
    }

    private fun repo(vararg shares: JSONObject) = GroupRepository(client(*shares), MlsKmpEngine())

    private val note = GroupRepository.serverSideInvite(gid, secret, "alice")

    /** The link sent by e-mail: its "by" is the admin's login, not necessarily the account id. */
    private fun mailInvite(by: String = "alice@example.org") =
        InviteLink.parse(InviteLink.build(gid, joinSecret = secret, inviter = by))!!

    private fun root(invite: InviteLink.Invite, vararg shares: JSONObject) =
        repo(*shares).resolveSharedGroupRoot("https://dav.test", account, base, invite)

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
            "/a [b] {c}|^\u00a0#?%/$gid" to "/a%20%5Bb%5D%20%7Bc%7D%7C%5E%C2%A0%23%3F%25/$gid",
        )) {
            val root = root(mailInvite(), share(path, note))
            assertEquals(base + mount, root)
            assertTrue(root, WebDavClient.isAllowedDavPath(java.net.URI(root).path))
        }
    }

    @Test fun listedFilesOfAnOddlyNamedMountCanBeRead() {
        val root = root(mailInvite(), share("/My [x]+y\u00a0/$gid (2)", note))
        val dav = client()
        // As the server writes hrefs: encoded, "+" sometimes left as it is.
        val folder = "/remote.php/dav/files/bob/My%20%5bx%5d+y%c2%a0/$gid%20(2)/mls"
        listing = "<d:multistatus xmlns:d=\"DAV:\"><d:response><d:href>$folder/w.bin</d:href></d:response></d:multistatus>"
        val entry = dav.list("$root/mls", account).single()
        dav.get(entry.href, account)
        assertEquals("/remote.php/dav/files/bob/My [x]+y\u00a0/$gid (2)/mls/w.bin", java.net.URI(entry.href).path)
        assertEquals(1, gets.size)
    }

    @Test fun usualHrefsAreUnchanged() {
        val path = "/remote.php/dav/files/alice@murena.io/HopMap/$gid/mls/c-2026-12-27T10-00-00Z-ab.bin"
        assertEquals(path, WebDavClient.encodePath(path))
    }

    @Test fun aFolderNamedByAnotherPersonIsNotJoined() {
        val stranger = share("/$gid", GroupRepository.serverSideInvite(gid, JoinAuth.newSecret(), "mallory"), owner = "mallory")
        val genuine = share("/$gid (2)", note)
        assertEquals("$base/$gid%20(2)", root(mailInvite(), stranger, genuine))
        assertEquals("$base/$gid%20(2)", root(InviteLink.parse(note)!!, stranger, genuine))
        for (bad in listOf(
            stranger,
            share("/$gid", "", owner = "mallory"),
            share("/$gid", "hello"),
            share("/$gid", note, shareType = 1),
            share("/$gid", note, itemType = "file"),
        )) {
            assertTrue(bad.toString(), runCatching { root(mailInvite("alice"), bad) }.isFailure)
        }
    }

    @Test fun aShareWithoutNoteIsAcceptedFromTheInviterOnly() {
        assertEquals("$base/$gid", root(mailInvite("Alice"), share("/$gid", "")))
    }

    @Test fun aRefusedOrUsedInvitationStaysHiddenAndANewOneShows() {
        val dismissed = setOf(GroupRepository.invitationKey(gid, secret))
        fun found(s: JSONObject) = repo(s).findPendingInvites("https://dav.test", account, base, emptySet(), dismissed)
        assertTrue(found(share("/$gid", note)).isEmpty())
        assertEquals(1, found(share("/$gid", GroupRepository.serverSideInvite(gid, JoinAuth.newSecret(), "alice"))).size)
        // Leaving a group: the keys of what is still shared are the ones to hide.
        assertEquals(dismissed, repo(share("/$gid", note)).receivedInvitationKeys("https://dav.test", account, gid))
    }
}
