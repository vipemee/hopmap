package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.webdav.WebDavClient
import io.github.vipemee.pond.Cloud

/**
 * B1-1: what kind of failure an upload had (pure, unit-tested). The old code took every exception of a slot
 * for "no network" or retried it at once, so a damaged file on the server looked like a lost connection for hours.
 *
 * - [Kind.NETWORK]: the request did not get an answer (no route, DNS, timeout, reset). The only kind that means "offline".
 * - [Kind.REMOTE_CORRUPT]: the server answered, but a file it holds cannot be read (cut JSON, an error page).
 * - [Kind.SERVER_REFUSED]: the server answered with an error status or refused the credentials.
 * - [Kind.OTHER]: anything else (a bug, a missing key); never "offline" either.
 */
object UploadFailure {

    enum class Kind(val code: String) {
        NETWORK("network"),
        REMOTE_CORRUPT("remote_corrupt"),
        SERVER_REFUSED("server_refused"),
        OTHER("other"),
    }

    /** A remote history file that was read (HTTP 200) but cannot be used. [truncated] = it starts like ours and stops short. */
    class RemoteCorruptException(
        val size: Int,
        val truncated: Boolean,
        cause: Throwable?,
    ) : Exception("remote file unreadable (size=$size, truncated=$truncated)", cause)

    private val HTTP_STATUS = Regex("HTTP \\d{3}")

    fun classify(e: Throwable?): Kind {
        // The whole cause chain is read first: a parse error wrapped in an IOException is still a damaged file.
        val chain = generateSequence(e) { it.cause }.take(6).toList()
        if (chain.any { it is RemoteCorruptException || it is org.json.JSONException }) return Kind.REMOTE_CORRUPT
        if (chain.any {
                it is WebDavClient.NotFoundException || it is WebDavClient.PreconditionFailedException ||
                    it is WebDavClient.ConflictException || it is WebDavClient.AuthException ||
                    it is Cloud.NotFound || it is Cloud.Denied || it is Cloud.Refused ||
                    (it is java.io.IOException && HTTP_STATUS.containsMatchIn(it.message ?: ""))
            }
        ) return Kind.SERVER_REFUSED
        if (chain.any { it is java.io.IOException }) return Kind.NETWORK // no answer: no route, DNS, timeout, reset, TLS
        return Kind.OTHER
    }
    /** F8: "PUT HTTP 409" style words of the failure (verb and status), or the class name; no URL, no path. */
    fun verbAndCode(e: Throwable?): String {
        val m = generateSequence(e) { it.cause }.take(6).mapNotNull { it.message }.firstOrNull { HTTP_STATUS.containsMatchIn(it) }
        val hit = m?.let { Regex("([A-Z]+) HTTP (\\d{3})").find(it) }
        return if (hit != null) "${hit.groupValues[1]} HTTP ${hit.groupValues[2]}" else "class=${classify(e).code} ${e?.javaClass?.simpleName ?: "-"}"
    }

    /** F3: a cancelled coroutine (screen closed, mode switched) is not a failure: never logged as an error, never shown. */
    fun isCancellation(e: Throwable?): Boolean = generateSequence(e) { it.cause }.take(6).any { it is java.util.concurrent.CancellationException }

    /** Offline is claimed for [Kind.NETWORK] only; every other kind proves the server answered. */
    fun meansOffline(k: Kind): Boolean = k == Kind.NETWORK

    /** A failure that repeating at once cannot cure: it goes through the backoff ([UploadBackoff]). */
    fun isDeterministic(k: Kind): Boolean = k != Kind.NETWORK

    /**
     * Detail word of the status reason `upload_failing`: "corrupt" (a damaged file on the server), "refused" (the server
     * answered with an error or refused the login), or "" (some other failure: the plain sentence, no cause named).
     */
    fun statusDetail(k: Kind): String = when (k) {
        Kind.REMOTE_CORRUPT -> "corrupt"
        Kind.SERVER_REFUSED -> "refused"
        else -> ""
    }
}

/**
 * B1-4: waiting time after consecutive deterministic failures: 5, 10, 20, then 60 minutes (the steps are a setting, in
 * minutes), back to the first on a success. Pure.
 */
object UploadBackoff {

    val DEFAULT_STEPS_MIN: List<Long> = listOf(5L, 10L, 20L, 60L)

    /** B3-2: the steps after a real connection error: short, a lost signal outdoors often comes back within minutes. */
    val NET_DEFAULT_STEPS_MIN: List<Long> = listOf(1L, 2L, 5L, 15L)

    fun parseNetSteps(csv: String?): List<Long> {
        val v = csv?.split(",", ";", " ")?.mapNotNull { it.trim().toLongOrNull() }?.filter { it > 0 } ?: emptyList()
        return if (v.isEmpty()) NET_DEFAULT_STEPS_MIN else v
    }

    /** Parses the setting "5,10,20,60"; anything unreadable gives the defaults. */
    fun parseSteps(csv: String?): List<Long> {
        val v = csv?.split(',', ';', ' ')?.mapNotNull { it.trim().toLongOrNull() }?.filter { it > 0 } ?: emptyList()
        return if (v.isEmpty()) DEFAULT_STEPS_MIN else v
    }

    /** Wait (ms) after the [failures]-th consecutive failure (1 = the first). */
    fun delayMs(failures: Int, stepsMin: List<Long>): Long {
        if (failures <= 0) return 0L
        val steps = if (stepsMin.isEmpty()) DEFAULT_STEPS_MIN else stepsMin
        return steps[(failures - 1).coerceAtMost(steps.size - 1)] * 60_000L
    }

    /** True while the wait that followed the last failure ([lastFailureMs] + delay) has not passed. */
    fun waiting(failures: Int, lastFailureMs: Long, nowMs: Long, stepsMin: List<Long>): Boolean =
        failures > 0 && nowMs < lastFailureMs + delayMs(failures, stepsMin)
}

/**
 * B1-4: the queue of positions waiting for an upload never grows without limit. Above [cap] the oldest points are
 * thinned (every second one of the oldest part is dropped, the shape is kept) down to about 90 percent of the cap.
 * The points stay in the local trace in any case: only the upload copy is thinned. The caller logs the numbers.
 */
object QueueCap {

    /** Ids (oldest first in [ids]) to remove, or empty when the queue is within [cap]. */
    fun dropPlan(ids: List<Long>, cap: Int): List<Long> {
        if (cap <= 0 || ids.size <= cap) return emptyList()
        val target = (cap * 9L / 10L).toInt().coerceAtLeast(1)
        val excess = ids.size - target
        // Dropping every second point among the oldest 2 * excess points removes exactly `excess` of them.
        val region = ids.take((excess * 2).coerceAtMost(ids.size))
        return region.filterIndexed { i, _ -> i % 2 == 1 }.take(excess)
    }
}

/**
 * B1-3: layout 2 (small create-only files, never a rewritten day file) is the default. A phone that stored the old
 * default (1) before this version is moved to 2 ONCE; after that the stored value is the owner's own choice (the
 * Advanced setting) and is kept. Pure.
 */
object HistLayoutPolicy {
    const val DEFAULT = 2

    class Resolved(val layout: Int, val storeLayout: Boolean, val storeMigratedFlag: Boolean)

    /** [stored] = the value found in the settings (null when never written), [migrated] = the one-time move was done. */
    fun resolve(stored: Long?, migrated: Boolean): Resolved = when {
        migrated -> Resolved(if (stored == 1L) 1 else 2, storeLayout = false, storeMigratedFlag = false)
        else -> Resolved(DEFAULT, storeLayout = stored != null && stored != DEFAULT.toLong(), storeMigratedFlag = true)
    }
}