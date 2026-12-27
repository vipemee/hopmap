package io.github.vipemee.hopmap.webdav

import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import io.github.vipemee.hopmap.util.LogFile
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * WebDAV credentials (Basic Auth): the Murena account, login + app password (Login Flow v2),
 * endpoints /remote.php/webdav/ or /remote.php/dav/files/{login}/.
 */
sealed interface DavCredentials {
    val authHeader: String

    data class Account(val login: String, val appPassword: String) : DavCredentials {
        override val authHeader: String
            get() = Credentials.basic(login, appPassword, StandardCharsets.UTF_8)
    }
}

/**
 * WebDAV client (Nextcloud/Murena) on OkHttp — Android's HttpURLConnection rejects arbitrary methods
 * (PROPFIND/MKCOL/DELETE), OkHttp accepts them. TLS = default system authorities,
 * no custom CA (see res/xml/network_security_config.xml).
 *
 * The Basic header is only built in [DavCredentials.authHeader], never logged
 * or concatenated into a URL.
 *
 * For the private trace. The groups use pond-kit's own client.
 */
class WebDavClient(private val http: OkHttpClient = defaultHttp()) {

    companion object {
        private const val TAG = "WebDavClient"
        private const val USER_AGENT = "HopMap/0.1 (Android; WebDAV)"

        /** App context set at startup (HopMapApp) so the HTTP timeout can be a user setting. */
        var appContext: android.content.Context? = null

        /** ST2: the wait before the single retry of a PUT answered 423 (setting, Advanced). */
        private fun lockRetryMs(): Long =
            appContext?.let { io.github.vipemee.hopmap.auth.MvSettings.ms(it, io.github.vipemee.hopmap.auth.MvSettings.LOCK_RETRY) } ?: 1_500L

        private fun timeoutMs(): Long =
            appContext?.let { io.github.vipemee.hopmap.auth.SecureStore.loadDavHttpTimeoutMs(it) } ?: 20_000L

        /**
         * Allowed (decoded) paths, by EXACT segments under the WebDAV root (A1-9 — the former
         * `contains("/HopMap")` let `/HopMapX/` and `/HopMap/../Documents` through):
         * - `<root>/` alone (connectivity probe), `<root>/HopMap[/…]`, `<root>/[…/]<32-hex groupId>[/…]`
         *   (group folder share mounted in a member's tree: only to take this phone's position away from
         *   a group of an earlier version), where `<root>` = `/remote.php/webdav` or
         *   `/remote.php/dav/files/<user>`, optionally behind a server sub-path (`/nextcloud`)
         *   that may not itself contain `remote.php`.
         * Any `.` / `..` / empty segment is refused.
         */
        private val ALLOWED_DAV_PATH = Regex(
            "^(?:/(?!remote\\.php(?:/|$))[^/]+)*" +
                "/remote\\.php/(?:webdav|dav/files/[^/]+)" +
                // HopMap tree, or a group folder share mounted anywhere (server share_folder
                // such as /Shared) and possibly renamed on conflict ("<id> (2)").
                "(?:/|/HopMap(?:/.*)?|(?:/[^/]+)*/[0-9a-f]{32}(?: \\(\\d+\\))?(?:/.*)?)?$"
        )

        /** Characters a URL path segment may carry as they are (RFC 3986 "pchar"). */
        private const val PATH_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~!$&'()*+,;=:@"

        /** A DECODED path as URL path: each segment percent-encoded (UTF-8), "/" kept. */
        fun encodePath(path: String): String = buildString {
            for (b in path.toByteArray(Charsets.UTF_8)) {
                val c = (b.toInt() and 0xff).toChar()
                if (c == '/' || c in PATH_CHARS) append(c) else append("%%%02X".format(b.toInt() and 0xff))
            }
        }

        /** True when [path] (decoded URI path) is inside HopMap's own folders. */
        fun isAllowedDavPath(path: String): Boolean {
            if (path.isEmpty() || !path.startsWith("/")) return false
            // Segment check on the decoded path: no traversal, no "//" tricks (a trailing "/" is fine).
            val segs = path.trimEnd('/').split('/').drop(1)
            if (segs.any { it == "." || it == ".." || it.isEmpty() }) return false
            return ALLOWED_DAV_PATH.matches(path)
        }

        @Volatile private var sharedHttp: OkHttpClient? = null
        @Volatile private var sharedHttpTimeoutMs: Long = -1L

        /**
         * ONE process-wide OkHttpClient (connection pool + TLS session reuse): a client per
         * WebDavClient instance meant a new TLS handshake on every call (battery, latency).
         * Rebuilt only when the user changes the timeout setting.
         */
        @Synchronized
        fun defaultHttp(): OkHttpClient {
            val t = timeoutMs()
            sharedHttp?.let { if (t == sharedHttpTimeoutMs) return it }
            return OkHttpClient.Builder()
                .connectTimeout(t, TimeUnit.MILLISECONDS)
                .readTimeout(t, TimeUnit.MILLISECONDS)
                .writeTimeout(t, TimeUnit.MILLISECONDS)
                .addInterceptor(io.github.vipemee.hopmap.util.UsageInterceptor())
                .build()
                .also { sharedHttp = it; sharedHttpTimeoutMs = t }
        }

        /** findAccountBase results, per server+login, for the process lifetime (saves 1–2 PROPFINDs per cycle). */
        private val accountBaseCache = java.util.concurrent.ConcurrentHashMap<String, String>()

        /** Forget the cached account bases (logout / account change). */
        fun clearAccountBaseCache() = accountBaseCache.clear()
    }

    /** Entry of a PROPFIND Depth:1 (file or folder). */
    data class DavEntry(
        val href: String,          // absolute URL
        val etag: String?,         // to re-download only modified files
        val size: Long,
        val lastModified: String?,
        val isCollection: Boolean, // true = folder (href ends with '/')
    )

    /**
     * Client-side confinement guard: a Murena app password is account-wide (Nextcloud has no
     * per-folder app password — server-side limitation), so HopMap enforces the boundary
     * itself. Every WebDAV URL must be either under /HopMap/ in the owner's tree, or a mounted
     * group share (…/files/<login>/<32-hex groupId>…), or a bare endpoint root (connectivity probing
     * by findAccountBase). Anything else throws before any network call.
     */
    private fun guardPath(url: String) {
        val path = try { java.net.URI(url).path ?: "" } catch (e: Exception) { "" }
        if (!isAllowedDavPath(path)) {
            throw SecurityException("HopMap refuses to touch a path outside its own folder: $path")
        }
    }

    /** PROPFIND — authenticated connectivity test. Returns the HTTP code. */
    @Throws(IOException::class)
    fun propfind(url: String, creds: DavCredentials, depth: Int = 0): Int {
        guardPath(url)
        val req = Request.Builder()
            .url(url)
            .method("PROPFIND", null)
            .header("Depth", depth.toString())
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(req).execute().use { resp ->
            resp.body?.string() // consumes the response
            LogFile.log(TAG, "PROPFIND $url -> ${resp.code}")
            return resp.code
        }
    }

    /**
     * PROPFIND Depth:1 — lists a folder's content (absolute hrefs + ETag + size + date).
     * Folders are included with isCollection=true (e.g. hist/YYYY-MM-DD/ for the purge).
     */
    @Throws(IOException::class)
    fun list(folderUrl: String, creds: DavCredentials): List<DavEntry> {
        guardPath(folderUrl)
        val req = Request.Builder()
            .url(folderUrl)
            .method("PROPFIND", null)
            .header("Depth", "1")
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: ""
            val code = resp.code
            LogFile.log(TAG, "PROPFIND(Depth:1) $folderUrl -> $code")
            if (code == 401 || code == 403) {
                throw AuthException("HTTP $code: WebDAV credentials rejected (revoked app password?).")
            }
            if (code == 404) throw NotFoundException("PROPFIND HTTP 404") // F3: the folder is not there (e.g. after Delete all my trace)
            if (code != 207 && code != 200) {
                throw IOException("PROPFIND HTTP $code")
            }
            val origin = folderUrl.substring(0, folderUrl.indexOf("/", folderUrl.indexOf("://") + 3))
            val responseP = Pattern.compile("(?is)<(?:[a-z0-9]+:)?response>(.*?)</(?:[a-z0-9]+:)?response>")
            val hrefP = Pattern.compile("(?is)<(?:[a-z0-9]+:)?href>([^<]+)</(?:[a-z0-9]+:)?href>")
            val etagP = Pattern.compile("(?is)<(?:[a-z0-9]+:)?getetag>([^<]+)</(?:[a-z0-9]+:)?getetag>")
            val sizeP = Pattern.compile("(?is)<(?:[a-z0-9]+:)?getcontentlength>([^<]+)</(?:[a-z0-9]+:)?getcontentlength>")
            val dateP = Pattern.compile("(?is)<(?:[a-z0-9]+:)?getlastmodified>([^<]+)</(?:[a-z0-9]+:)?getlastmodified>")
            val collectionP = Pattern.compile("(?i)<(?:[a-z0-9]+:)?collection\\s*/?>")
            fun extract(block: String, p: Pattern): String? {
                val mm = p.matcher(block)
                return if (mm.find()) mm.group(1).trim() else null
            }
            val entries = mutableListOf<DavEntry>()
            val m = responseP.matcher(body)
            while (m.find()) {
                val block = m.group(1)
                val href = extract(block, hrefP) ?: continue
                entries.add(
                    DavEntry(
                        // Re-encoded so the URL is valid whatever the folder names are ("+" is not a space in a path).
                        href = origin + encodePath(URLDecoder.decode(href.replace("+", "%2B"), "UTF-8")),
                        etag = extract(block, etagP)?.trim('"'),
                        size = extract(block, sizeP)?.toLongOrNull() ?: -1L,
                        lastModified = extract(block, dateP),
                        isCollection = collectionP.matcher(block).find(),
                    )
                )
            }
            return entries
        }
    }

    /** MKCOL — creates a folder. 405 = already exists, which is acceptable. */
    @Throws(IOException::class)
    fun mkcol(folderUrl: String, creds: DavCredentials) {
        guardPath(folderUrl)
        val req = Request.Builder()
            .url(folderUrl)
            .method("MKCOL", null)
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(req).execute().use { resp ->
            resp.body?.string()
            val code = resp.code
            LogFile.log(TAG, "MKCOL $folderUrl -> $code")
            if (code == 201 || code == 200 || code == 405) return
            if (code == 409) throw ConflictException("MKCOL HTTP 409") // F3: the parent folder is missing
            if (code == 401 || code == 403) {
                throw AuthException("HTTP $code: WebDAV credentials rejected.")
            }
            throw IOException("MKCOL HTTP $code")
        }
    }

    /** PUT — uploads a binary file (MLS-encrypted content on the app side). */
    @Throws(IOException::class)
    fun put(fileUrl: String, content: ByteArray, creds: DavCredentials) {
        guardPath(fileUrl)
        // ST2: HTTP 423 (locked by a concurrent writer) is retried ONCE after a short wait (the next write succeeds in practice).
        for (attempt in 0..1) {
            val req = Request.Builder()
                .url(fileUrl)
                .put(content.toRequestBody("application/octet-stream".toMediaType()))
                .header("Authorization", creds.authHeader)
                .header("User-Agent", USER_AGENT)
                .build()
            val locked = http.newCall(req).execute().use { resp ->
                resp.body?.string()
                val code = resp.code
                LogFile.log(TAG, "PUT $fileUrl -> $code")
                if (code in 200..299) return
                if (code == 401 || code == 403) {
                    throw AuthException("HTTP $code: WebDAV credentials rejected.")
                }
                if (code != 423 || attempt > 0) throw IOException("PUT HTTP $code")
                true
            }
            if (locked) pause(lockRetryMs())
        }
    }

    /** ST2: waits before the one retry after a 423; overridable in tests. */
    var pause: (Long) -> Unit = { ms -> try { Thread.sleep(ms) } catch (_: InterruptedException) { Thread.currentThread().interrupt() } }

    /** GET — downloads a file. Returns its binary content. */
    @Throws(IOException::class)
    fun get(fileUrl: String, creds: DavCredentials): ByteArray {
        guardPath(fileUrl)
        val req = Request.Builder()
            .url(fileUrl)
            .get()
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(req).execute().use { resp ->
            val data = resp.body?.bytes() ?: ByteArray(0)
            val code = resp.code
            LogFile.log(TAG, "GET $fileUrl -> $code (${data.size} bytes)")
            if (code == 401 || code == 403) {
                throw AuthException("HTTP $code: WebDAV credentials rejected.")
            }
            if (code == 404) throw NotFoundException("GET HTTP 404")
            if (code != 200) {
                throw IOException("GET HTTP $code")
            }
            return data
        }
    }

    /** The resource does not exist (HTTP 404) — distinct from any other (transient) failure. */
    class NotFoundException(message: String) : IOException(message)

    /** 401/403: the app password is rejected (invalid or revoked). */
    class AuthException(message: String) : IOException(message)

    /** A conditional write lost the race (HTTP 412): re-read and retry. */
    class PreconditionFailedException(message: String) : IOException(message)

    /** The parent folder is missing (HTTP 409 on a PUT): create it, then retry. */
    class ConflictException(message: String) : IOException(message)

    /** GET with the response ETag (null if the server sent none). 404 → [NotFoundException]. */
    @Throws(IOException::class)
    fun getWithEtag(fileUrl: String, creds: DavCredentials): Pair<ByteArray, String?> {
        guardPath(fileUrl)
        val req = Request.Builder()
            .url(fileUrl)
            .get()
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(req).execute().use { resp ->
            val data = resp.body?.bytes() ?: ByteArray(0)
            val code = resp.code
            LogFile.log(TAG, "GET $fileUrl -> $code (${data.size} bytes)")
            if (code == 401 || code == 403) throw AuthException("HTTP $code: WebDAV credentials rejected.")
            if (code == 404) throw NotFoundException("GET HTTP 404")
            if (code != 200) throw IOException("GET HTTP $code")
            return Pair(data, resp.header("ETag"))
        }
    }

    /** Result of [getIfNoneMatch]. */
    sealed class Conditional {
        /** 304: the file is unchanged since the ETag we sent (no body). */
        object NotModified : Conditional()
        /** 404: there is no such file. */
        object Missing : Conditional()
        /** 200: the file, with its ETag (null if the server sent none). */
        class Body(val data: ByteArray, val etag: String?) : Conditional()
    }

    /**
     * F6: cheap conditional GET for a small file that usually has not changed: with [etag] the server
     * answers 304 without a body. A server that ignores the header simply answers 200. 404 is a normal
     * answer (no request), every other status is an error.
     */
    @Throws(IOException::class)
    fun getIfNoneMatch(fileUrl: String, creds: DavCredentials, etag: String?): Conditional {
        guardPath(fileUrl)
        val b = Request.Builder().url(fileUrl).get()
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
        if (!etag.isNullOrEmpty()) b.header("If-None-Match", if (etag.startsWith("\"") || etag.startsWith("W/")) etag else "\"$etag\"")
        http.newCall(b.build()).execute().use { resp ->
            val data = resp.body?.bytes() ?: ByteArray(0)
            val code = resp.code
            LogFile.log(TAG, "GET(cond) $fileUrl -> $code (${data.size} bytes)")
            if (code == 401 || code == 403) throw AuthException("HTTP $code: WebDAV credentials rejected.")
            return when (code) {
                304 -> Conditional.NotModified
                404 -> Conditional.Missing
                200 -> Conditional.Body(data, resp.header("ETag"))
                else -> throw IOException("GET HTTP $code")
            }
        }
    }

    /**
     * Conditional PUT: [ifMatch] = the ETag read before (update only if unchanged), or null to
     * create only if ABSENT (If-None-Match: *). 412 → [PreconditionFailedException].
     */
    @Throws(IOException::class)
    fun putConditional(fileUrl: String, content: ByteArray, creds: DavCredentials, ifMatch: String?) {
        guardPath(fileUrl)
        val b = Request.Builder()
            .url(fileUrl)
            .put(content.toRequestBody("application/octet-stream".toMediaType()))
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
        if (ifMatch != null) b.header("If-Match", ifMatch) else b.header("If-None-Match", "*")
        http.newCall(b.build()).execute().use { resp ->
            resp.body?.string()
            val code = resp.code
            LogFile.log(TAG, "PUT(cond) $fileUrl -> $code")
            if (code in 200..299) return
            if (code == 401 || code == 403) throw AuthException("HTTP $code: WebDAV credentials rejected.")
            if (code == 412) throw PreconditionFailedException("PUT HTTP 412")
            if (code == 409) throw ConflictException("PUT HTTP 409")
            throw IOException("PUT HTTP $code")
        }
    }

    /**
     * MOVE — renames a file on the server WITHOUT overwriting anything (`Overwrite: F`): a taken destination is a
     * [PreconditionFailedException] (412). Used to put a damaged history file aside (B1-2); nothing is deleted.
     */
    @Throws(IOException::class)
    fun move(fromUrl: String, toUrl: String, creds: DavCredentials) {
        guardPath(fromUrl)
        guardPath(toUrl)
        val req = Request.Builder()
            .url(fromUrl)
            .method("MOVE", null)
            .header("Destination", toUrl)
            .header("Overwrite", "F")
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(req).execute().use { resp ->
            resp.body?.string()
            val code = resp.code
            LogFile.log(TAG, "MOVE $fromUrl -> $code")
            if (code in 200..299) return
            if (code == 401 || code == 403) throw AuthException("HTTP $code: WebDAV credentials rejected.")
            if (code == 404) throw NotFoundException("MOVE HTTP 404")
            if (code == 412) throw PreconditionFailedException("MOVE HTTP 412")
            throw IOException("MOVE HTTP $code")
        }
    }

    /** DELETE — deletes a file/folder. 404 = already gone, acceptable. */
    @Throws(IOException::class)
    fun delete(url: String, creds: DavCredentials) {
        guardPath(url)
        val req = Request.Builder()
            .url(url)
            .delete()
            .header("Authorization", creds.authHeader)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(req).execute().use { resp ->
            resp.body?.string()
            val code = resp.code
            LogFile.log(TAG, "DELETE $url -> $code")
            if (code == 200 || code == 204 || code == 404) return
            if (code == 401 || code == 403) {
                throw AuthException("HTTP $code: WebDAV credentials rejected.")
            }
            throw IOException("DELETE HTTP $code")
        }
    }

    /** Tries the usual WebDAV endpoints of the Murena account and returns the first that answers 200/207. */
    @Throws(IOException::class)
    fun findAccountBase(serverUrl: String, account: DavCredentials.Account): String {
        val cacheKey = "$serverUrl|${account.login}"
        accountBaseCache[cacheKey]?.let { return it }
        return probeAccountBase(serverUrl, account).also { accountBaseCache[cacheKey] = it }
    }

    @Throws(IOException::class)
    private fun probeAccountBase(serverUrl: String, account: DavCredentials.Account): String {
        val paths = listOf(
            "/remote.php/webdav/",
            "/remote.php/dav/files/${account.login}/",
        )
        var last: IOException? = null
        for (p in paths) {
            val base = serverUrl + p
            try {
                val code = propfind(base, account, 0)
                if (code == 200 || code == 207) {
                    return base
                }
                if (code == 401 || code == 403) {
                    throw AuthException(
                        "HTTP $code: app password rejected (invalid or revoked?). " +
                            "Sign in again to generate a new one."
                    )
                }
            } catch (e: AuthException) {
                throw e
            } catch (e: IOException) {
                last = e
                LogFile.log(TAG, "PROPFIND $base -> error ${e.message}")
            }
        }
        throw IOException(
            "No WebDAV endpoint reachable on $serverUrl" +
                (last?.let { " (${it.message})" } ?: "")
        )
    }
}
