package io.github.vipemee.hopmap.sync

import io.github.vipemee.hopmap.sync.UploadFailure.Kind
import io.github.vipemee.hopmap.webdav.DavCredentials
import io.github.vipemee.hopmap.webdav.WebDavClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * B1: a damaged day file on the server must not look like "no network", must not be retried three times,
 * must not block the queue, and must be repaired without destroying anything. Synthetic data only.
 */
class UploadFailureTest {

    private val creds = DavCredentials.Account("user", "secret")
    private val day = "hist/2026-12-12.bin"
    private val tNow = 1_797_080_000_000L

    /** A day file cut at exactly 98,304 bytes in the middle of a string, as found on the beta phone's server. */
    private fun truncatedBody(size: Int = 98_304): String {
        val head = "{\"v\":1,\"points\":[\"QUJDRA==\",\""
        return head + "A".repeat(size - head.length)
    }

    private fun points(f: FakeDav, rel: String): List<String> {
        val arr = JSONObject(String(f.files[f.path(rel)]!!)).getJSONArray("points")
        return (0 until arr.length()).map { arr.getString(it) }
    }

    private fun repairOf(pending: MutableSet<String>, rebuilt: List<String>, rebuildCalls: IntArray = IntArray(1)) = DayRepair(
        nowMs = tNow,
        rebuild = { rebuildCalls[0]++; rebuilt },
        isPending = { "d" in pending },
        setPending = { if (it) pending.add("d") else pending.remove("d") },
    )

    // ---- B1-1: classification --------------------------------------------------------------------

    @Test fun onlyRealConnectionErrorsAreNetwork() {
        assertEquals(Kind.NETWORK, UploadFailure.classify(java.net.UnknownHostException("murena.io")))
        assertEquals(Kind.NETWORK, UploadFailure.classify(java.net.SocketTimeoutException("timeout")))
        assertEquals(Kind.NETWORK, UploadFailure.classify(java.net.ConnectException("refused")))
        assertEquals(Kind.NETWORK, UploadFailure.classify(java.net.SocketException("reset")))
        assertEquals(Kind.NETWORK, UploadFailure.classify(java.io.EOFException()))
        assertEquals(Kind.NETWORK, UploadFailure.classify(RuntimeException("wrapped", java.net.UnknownHostException("x"))))
        assertTrue(UploadFailure.meansOffline(Kind.NETWORK))
    }

    @Test fun aParseErrorOfAServerFileIsItsOwnClassAndNeverOffline() {
        val cut = UploadFailure.RemoteCorruptException(98_304, true, org.json.JSONException("Unterminated string at character 98304"))
        assertEquals(Kind.REMOTE_CORRUPT, UploadFailure.classify(cut))
        assertEquals(Kind.REMOTE_CORRUPT, UploadFailure.classify(org.json.JSONException("Unterminated string")))
        assertEquals(Kind.REMOTE_CORRUPT, UploadFailure.classify(java.io.IOException("wrapped", org.json.JSONException("x"))))
        assertFalse(UploadFailure.meansOffline(Kind.REMOTE_CORRUPT))
        assertTrue(UploadFailure.isDeterministic(Kind.REMOTE_CORRUPT))
        assertEquals("corrupt", UploadFailure.statusDetail(Kind.REMOTE_CORRUPT))
    }

    @Test fun anAnswerWithAnErrorStatusOrARefusalIsNotOffline() {
        assertEquals(Kind.SERVER_REFUSED, UploadFailure.classify(java.io.IOException("PUT HTTP 500")))
        assertEquals(Kind.SERVER_REFUSED, UploadFailure.classify(WebDavClient.PreconditionFailedException("PUT HTTP 412")))
        assertEquals(Kind.SERVER_REFUSED, UploadFailure.classify(WebDavClient.NotFoundException("GET HTTP 404")))
        assertEquals(Kind.SERVER_REFUSED, UploadFailure.classify(io.github.vipemee.hopmap.webdav.WebDavClient.AuthException("HTTP 401")))
        assertFalse(UploadFailure.meansOffline(Kind.SERVER_REFUSED))
        assertEquals("refused", UploadFailure.statusDetail(Kind.SERVER_REFUSED))
        assertEquals(Kind.OTHER, UploadFailure.classify(IllegalStateException("bug")))
        assertFalse(UploadFailure.meansOffline(Kind.OTHER))
        assertEquals("", UploadFailure.statusDetail(Kind.OTHER))
    }

    // ---- B1-2: the beta phone's failure, reproduced -----------------------------------------------

    @Test fun theTruncatedDayFileIsOneClassifiedFailureNotThreeRetries() {
        val f = FakeDav()
        f.put(day, truncatedBody())
        assertEquals(98_304, f.files[f.path(day)]!!.size)
        try {
            appendHistPoints(WebDavClient(f.client()), f.url(day), creds, listOf("new"), "T", 3)
            fail("must throw")
        } catch (e: UploadFailure.RemoteCorruptException) {
            assertEquals(98_304, e.size)
            assertTrue(e.truncated)
            assertEquals(Kind.REMOTE_CORRUPT, UploadFailure.classify(e))
        }
        assertEquals("one read, not 3 (the old loop downloaded the file at every attempt)", 1, f.count("GET"))
        assertEquals(0, f.count("PUT"))
        assertEquals("server data untouched", 98_304, f.files[f.path(day)]!!.size)
    }

    @Test fun aDamagedFileIsMovedAsideNeverDeletedAndTheDayIsRebuiltFromTheLocalTrace() {
        val f = FakeDav()
        val damaged = truncatedBody()
        f.put(day, damaged)
        val pending = mutableSetOf<String>()
        val calls = IntArray(1)
        appendHistPoints(WebDavClient(f.client()), f.url(day), creds, listOf("new"), "T", 3, repairOf(pending, listOf("l1", "l2", "l3"), calls))
        // nothing destroyed: the damaged bytes sit under the new name
        val aside = f.files.keys.single { it.contains(".corrupt-") }
        assertTrue(aside, Regex(".*/hist/2026-12-12\\.corrupt-\\d{6}\\.bin").matches(aside))
        assertEquals(damaged, String(f.files[aside]!!))
        // the day file is back, from the local trace plus the new point
        assertEquals(listOf("l1", "l2", "l3", "new"), points(f, day))
        assertEquals(1, calls[0])
        assertTrue("no pending rebuild left", pending.isEmpty())
        // requests: two reads (confirmation of the same size), one MOVE, one create-only PUT
        assertEquals(2, f.count("GET"))
        assertEquals(1, f.count("MOVE"))
        assertTrue(f.requests.any { it.startsWith("PUT") && it.endsWith("-> 201") })
        assertEquals(0, f.requests.count { it.startsWith("DELETE") })
    }

    @Test fun anInterruptedPutAfterTheMoveIsFinishedAtTheNextCycle() {
        val f = FakeDav()
        f.put(day, truncatedBody())
        val pending = mutableSetOf<String>()
        f.beforePut = { throw java.io.IOException("connection reset") } // the network drops during the rebuilt PUT
        try {
            appendHistPoints(WebDavClient(f.client()), f.url(day), creds, listOf("new"), "T", 3, repairOf(pending, listOf("l1")))
            fail("must throw")
        } catch (e: java.io.IOException) { /* expected */ }
        assertTrue("the move was made, the rebuild is still due", "d" in pending)
        assertFalse("the day file is absent right now", f.files.containsKey(f.path(day)))
        // next cycle: the file is missing (a real 404) but the rebuild is pending: it is rebuilt, not started empty
        appendHistPoints(WebDavClient(f.client()), f.url(day), creds, listOf("new"), "T", 3, repairOf(pending, listOf("l1")))
        assertEquals(listOf("l1", "new"), points(f, day))
        assertTrue(pending.isEmpty())
    }

    @Test fun aFileThatChangesSizeBetweenTwoReadsIsNotTouched() {
        val f = FakeDav()
        f.put(day, truncatedBody(1000))
        var reads = 0
        f.forceGet = { if (++reads == 2) { f.put(day, truncatedBody(1200)); null } else null } // the second read sees another size
        try {
            appendHistPoints(WebDavClient(f.client()), f.url(day), creds, listOf("new"), "T", 3, repairOf(mutableSetOf(), listOf("l")))
            fail("must throw")
        } catch (e: UploadFailure.RemoteCorruptException) { /* expected */ }
        assertEquals(0, f.count("MOVE"))
        assertEquals(0, f.count("PUT"))
    }

    @Test fun anErrorPageOrAForeignFileIsNeverMovedOrRewritten() {
        val f = FakeDav()
        f.put(day, "<html>proxy error</html>")
        try {
            appendHistPoints(WebDavClient(f.client()), f.url(day), creds, listOf("new"), "T", 3, repairOf(mutableSetOf(), listOf("l")))
            fail("must throw")
        } catch (e: UploadFailure.RemoteCorruptException) { assertFalse(e.truncated) }
        assertEquals(0, f.count("MOVE"))
        assertEquals(0, f.count("PUT"))
        assertEquals("<html>proxy error</html>", String(f.files[f.path(day)]!!))
    }

    @Test fun aRealNotFoundWithoutAPendingRebuildStillMeansAnEmptyDay() {
        val f = FakeDav()
        appendHistPoints(WebDavClient(f.client()), f.url(day), creds, listOf("a"), "T", 3, repairOf(mutableSetOf(), listOf("never used")))
        assertEquals(listOf("a"), points(f, day))
    }

    @Test fun onlyAConflictIsRetriedAnyOtherFailureStopsAtOnce() {
        val f = FakeDav()
        f.put(day, """{"v":1,"points":["a"]}""")
        f.forceGet = { 500 }
        try {
            appendHistPoints(WebDavClient(f.client()), f.url(day), creds, listOf("n"), "T", 3)
            fail("must throw")
        } catch (e: java.io.IOException) { /* expected */ }
        assertEquals("a server error is not retried in a loop", 1, f.count("GET"))
    }

    // ---- B1-3: the one-time check of the legacy day file after the move to layout 2 -------------------

    @Test fun legacyCheckRepairsADamagedFileOnceAndLeavesTheOthersAlone() {
        val f = FakeDav()
        val dav = WebDavClient(f.client())
        f.put(day, truncatedBody())
        val written = ArrayList<List<String>>()
        val pending = mutableSetOf<String>()
        val st = checkLegacyDay(dav, f.url(day), creds, "T", tNow, { "d" in pending }, { if (it) pending.add("d") else pending.remove("d") },
            { listOf("l1", "l2") }, { written.add(it) })
        assertEquals(LegacyDayState.REPAIRED, st)
        assertEquals(listOf(listOf("l1", "l2")), written)
        assertTrue(f.files.keys.any { it.contains(".corrupt-") })
        assertFalse(f.files.containsKey(f.path(day)))
        // healthy file: untouched
        val g = FakeDav(); g.put(day, """{"v":1,"points":["a"]}""")
        assertEquals(LegacyDayState.HEALTHY, checkLegacyDay(WebDavClient(g.client()), g.url(day), creds, "T", tNow, { false }, {}, { emptyList() }, { fail("no write") }))
        assertEquals(0, g.count("MOVE"))
        // missing file: nothing
        val h = FakeDav()
        assertEquals(LegacyDayState.ABSENT, checkLegacyDay(WebDavClient(h.client()), h.url(day), creds, "T", tNow, { false }, {}, { emptyList() }, { fail("no write") }))
        // not ours: untouched
        val k = FakeDav(); k.put(day, "<html>x</html>")
        assertEquals(LegacyDayState.UNREADABLE, checkLegacyDay(WebDavClient(k.client()), k.url(day), creds, "T", tNow, { false }, {}, { emptyList() }, { fail("no write") }))
        assertEquals(0, k.count("MOVE"))
    }

    @Test fun layout2NeverReadsOrRewritesAFile() {
        val f = FakeDav()
        f.put(day, truncatedBody()) // the damaged legacy file is simply not involved
        putHistBatch(WebDavClient(f.client()), f.url("hist"), creds, listOf("a", "b"), tNow, "T")
        assertEquals(0, f.count("GET"))
        assertEquals(98_304, f.files[f.path(day)]!!.size)
    }

    @Test fun aDamagedFilePutAsideIsPurgedWithItsDayButNeverRead() {
        assertNotNull(histPurgeDayOf("2026-12-12.corrupt-134502.bin"))
        assertEquals(histDayOf("2026-12-12.bin"), histPurgeDayOf("2026-12-12.corrupt-134502.bin"))
        assertNull(histDayOf("2026-12-12.corrupt-134502.bin")) // readers ignore it
        val f = FakeDav()
        f.put("hist/2026-12-12.bin", """{"v":1,"points":["a"]}""")
        f.put("hist/2026-12-12.corrupt-134502.bin", "damaged")
        val listed = listHistFiles(WebDavClient(f.client()), f.url("hist"), creds, 0L).map { it.substringAfterLast('/') }
        assertEquals(listOf("2026-12-12.bin"), listed)
    }

    @Test fun layoutDefaultIsTwoAndTheOldDefaultIsMovedOnce() {
        val fresh = HistLayoutPolicy.resolve(null, false)
        assertEquals(2, fresh.layout); assertFalse(fresh.storeLayout); assertTrue(fresh.storeMigratedFlag)
        val old = HistLayoutPolicy.resolve(1L, false) // an existing install that stored 1
        assertEquals(2, old.layout); assertTrue(old.storeLayout); assertTrue(old.storeMigratedFlag)
        val already = HistLayoutPolicy.resolve(2L, false)
        assertEquals(2, already.layout); assertFalse(already.storeLayout)
        // after the one-time move the owner's choice is kept
        assertEquals(1, HistLayoutPolicy.resolve(1L, true).layout)
        assertEquals(2, HistLayoutPolicy.resolve(2L, true).layout)
        assertEquals(2, HistLayoutPolicy.resolve(null, true).layout)
    }

    // ---- B1-4: backoff and queue cap ----------------------------------------------------------------

    @Test fun backoffGoesFiveTenTwentySixtyAndStaysThere() {
        val s = UploadBackoff.DEFAULT_STEPS_MIN
        assertEquals(listOf(5L, 10L, 20L, 60L, 60L, 60L), (1..6).map { UploadBackoff.delayMs(it, s) / 60_000L })
        assertEquals(0L, UploadBackoff.delayMs(0, s)) // success resets: no wait
        assertTrue(UploadBackoff.waiting(1, 1_000_000L, 1_000_000L + 4 * 60_000L, s))
        assertFalse(UploadBackoff.waiting(1, 1_000_000L, 1_000_000L + 5 * 60_000L, s))
        assertFalse(UploadBackoff.waiting(0, 1_000_000L, 1_000_001L, s))
    }

    @Test fun backoffStepsAreASetting() {
        assertEquals(listOf(1L, 2L, 3L), UploadBackoff.parseSteps("1, 2;3"))
        assertEquals(UploadBackoff.DEFAULT_STEPS_MIN, UploadBackoff.parseSteps(""))
        assertEquals(UploadBackoff.DEFAULT_STEPS_MIN, UploadBackoff.parseSteps("abc"))
        assertEquals(UploadBackoff.DEFAULT_STEPS_MIN, UploadBackoff.parseSteps(null))
    }

    @Test fun theQueueIsCappedOldestThinnedNewestKept() {
        val ids = (1L..2001L).toList()
        assertTrue(QueueCap.dropPlan(ids.take(2000), 2000).isEmpty()) // at the cap: nothing
        val drop = QueueCap.dropPlan(ids, 2000)
        assertEquals(201, drop.size)
        assertEquals("down to 90 percent of the cap", 1800, ids.size - drop.size)
        assertTrue("only the oldest part is thinned", drop.all { it <= 402L })
        assertFalse("the very oldest point stays (the shape is kept)", 1L in drop)
        assertTrue("the newest stay", drop.none { it > 1000L })
        assertTrue(QueueCap.dropPlan(ids, 0).isEmpty()) // 0 = no cap
        // the 305 points of the beta phone are far below the default cap: untouched
        assertTrue(QueueCap.dropPlan((1L..305L).toList(), 2000).isEmpty())
    }

    // ---- B1-5: honest status --------------------------------------------------------------------------

    @Test fun uploadFailingIsItsOwnReasonAndNoNetworkWinsOnlyWhileReallyOffline() {
        fun r(i: StatusReport.ReasonInput) = StatusReport.reasonOf(i)
        assertEquals("upload_failing", r(StatusReport.ReasonInput(uploadFailing = true)))
        assertEquals("upload_failing", r(StatusReport.ReasonInput(uploadFailing = true, still = true)))
        assertEquals("no_network", r(StatusReport.ReasonInput(uploadFailing = true, noNetwork = true)))
        assertEquals("battery_saver", r(StatusReport.ReasonInput(uploadFailing = true, batterySaver = true)))
        assertEquals("still", r(StatusReport.ReasonInput(still = true)))
    }

    private fun status(reason: String, detail: String?, since: Long) = StatusReport.Status(
        seq = 5, at = 2_000_000L, app = "x", state = "walking", stillSince = 0, lastFixAt = 0, lastFixAccM = Double.NaN,
        declaredMs = 300_000, nextNewsBy = 2_600_000, mode = "normal", reason = reason, reasonSince = since, gasp = null,
        watch = null, fix = null, battery = null, detail = detail,
    )

    @Test fun theStatusCarriesTheDetailAndTheSentenceNamesTheCause() {
        val s = status("upload_failing", "corrupt", 1_000_000L)
        val back = StatusReport.fromJson(StatusReport.toJson(s, 0))!!
        assertEquals("corrupt", back.detail)
        assertEquals("status_upload_failing_corrupt", StatusSentence.compose(back, 2_100_000L).key)
        assertEquals("status_upload_failing_refused", StatusSentence.compose(status("upload_failing", "refused", 1_000_000L), 2_100_000L).key)
        assertEquals("status_upload_failing", StatusSentence.compose(status("upload_failing", null, 1_000_000L), 2_100_000L).key)
        assertEquals("status_upload_failing", StatusSentence.compose(status("upload_failing", "something new", 1_000_000L), 2_100_000L).key) // a reader ignores a word it does not know
        assertEquals(StatusSentence.Kind.PROBLEM, StatusSentence.compose(back, 2_100_000L).kind)
        // an older status without the field still parses
        assertNull(StatusReport.fromJson(StatusReport.toJson(status("none", null, 0), 0))!!.detail)
        // a change of the detail is worth a write, nothing else changed
        assertTrue(StatusReport.needsWrite(status("upload_failing", "refused", 1_000_000L), status("upload_failing", "corrupt", 1_000_000L), 2_100_000L))
        assertFalse(StatusReport.needsWrite(status("upload_failing", "corrupt", 1_000_000L), status("upload_failing", "corrupt", 1_000_000L), 2_100_000L))
    }

    @Test fun anyAnswerFromTheServerEndsTheOfflineState() {
        var seen = 0
        io.github.vipemee.hopmap.util.ConnectivityEvidence.onResponse = { seen++ }
        try {
            val f = FakeDav()
            f.forceGet = { 500 } // an error status is still an answer
            val client = f.client().newBuilder().apply { interceptors().add(0, io.github.vipemee.hopmap.util.UsageInterceptor()) }.build()
            try { WebDavClient(client).get(f.url("pos.bin"), creds) } catch (e: java.io.IOException) { /* HTTP 500 */ }
            assertEquals(1, seen)
        } finally {
            io.github.vipemee.hopmap.util.ConnectivityEvidence.onResponse = null
        }
    }
}
