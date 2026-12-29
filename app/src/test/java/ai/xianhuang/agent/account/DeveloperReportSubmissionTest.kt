package ai.xianhuang.agent.account

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class DeveloperReportSubmissionTest {
    private val engine = DeveloperReportSubmission()
    private fun report(id: String = "c") = DevReport("dr-1", id, false, "receipt")

    @Test fun partialUploadIsRetainedAndExplicitRetryDoesNotReupload() = runTest {
        var receipt: String? = null
        var uploads = 0
        var sends = 0
        suspend fun attempt() = engine.submit("c", false, receipt, {}, {},
            { uploads++; "receipt" }, { receipt = it }, {
                assertEquals("receipt", it); sends++
                if (sends == 1) throw ReportRequestException("submit_report", 429, "rate_limited", "req-1")
                report()
            })
        try { attempt(); fail() } catch (_: ReportRequestException) { }
        assertEquals("receipt", receipt)
        assertEquals(report(), attempt())
        assertEquals(1, uploads); assertEquals(2, sends)
    }

    @Test fun cloudNotSyncedIsOnlyAutomaticRetryAndForcesOneSync() = runTest {
        val syncs = mutableListOf<Boolean>()
        var sends = 0
        val result = engine.submit("c", true, null, {}, { syncs += it }, { error("unexpected upload") }, {}, {
            assertNull(it)
            if (++sends == 1) throw ReportRequestException("submit_report", 409, "not_synced", null)
            report()
        })
        assertEquals("dr-1", result.reportId)
        assertEquals(listOf(false, true), syncs); assertEquals(2, sends)
    }

    @Test fun uploadFailuresAndNonNotSyncedPostErrorsNeverConfirm() = runTest {
        for (status in listOf(400, 403, 413)) {
            var sends = 0
            try {
                engine.submit("c", false, null, {}, {}, { throw ReportRequestException("upload_developer", status, "invalid_record", null) }, {}, { sends++; report() })
                fail()
            } catch (e: ReportRequestException) { assertEquals(status, e.status) }
            assertEquals(0, sends)
        }
        for (status in listOf(404, 429, 401, 409)) {
            var sends = 0
            try {
                engine.submit("c", true, null, {}, {}, { error("unexpected upload") }, {}, {
                    sends++; throw ReportRequestException("submit_report", status, "other", null)
                }); fail()
            } catch (e: ReportRequestException) { assertEquals(status, e.status) }
            assertEquals(1, sends)
        }
    }

    @Test fun ownerSwitchAfterUploadPreventsPostAndStaleReceiptWrite() = runTest {
        var ours = true
        var receipt: String? = null
        try {
            engine.submit("c", false, null, { check(ours) }, {}, { ours = false; "receipt" }, { receipt = it }, { error("must not send") })
            fail()
        } catch (_: IllegalStateException) { }
        assertNull(receipt)
    }

    @Test fun ownerSwitchAtCompletionAndWrongConversationRejectConfirmation() = runTest {
        var ours = true
        try {
            engine.submit("c", true, null, { check(ours) }, {}, { error("upload") }, {}, { ours = false; report() }); fail()
        } catch (_: IllegalStateException) { }
        try {
            engine.submit("c", true, null, {}, {}, { error("upload") }, {}, { report("other") }); fail()
        } catch (_: IllegalStateException) { }
    }

    @Test fun cancellationRejectsLateResult() = runTest {
        var confirmed = false
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val job = launch {
            engine.submit("c", true, null, {}, {}, { error("upload") }, {}, {
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
                report()
            })
            confirmed = true
        }
        started.await(); job.cancel(); finish.complete(Unit); job.join()
        assertFalse(confirmed)
    }

    @Test fun mockTransportRetainsSafeStageStatusCodeRequestIdOnly() = runBlocking {
        MockWebServer().use { server ->
            val client = OkHttpClient()
            for ((method, stage, statuses) in listOf(Triple("PUT", "upload_developer", listOf(400, 403, 413)), Triple("POST", "submit_report", listOf(401, 404, 409, 429)))) {
                for (status in statuses) {
                    server.enqueue(MockResponse().setResponseCode(status).setHeader("X-Request-Id", "req-1")
                        .setBody("""{"error":{"code":"fixture_error","message":"SECRET BODY"}}"""))
                    val request = Request.Builder().url(server.url("/fixture")).method(method, okhttp3.RequestBody.create(null, "private content")).build()
                    try { ReportRequest.execute(client, request, stage); fail() }
                    catch (e: ReportRequestException) {
                        assertEquals(status, e.status); assertEquals(stage, e.stage)
                        assertEquals("fixture_error", e.code); assertEquals("req-1", e.requestId)
                        assertFalse(e.message!!.contains("SECRET")); assertFalse(e.message!!.contains("private"))
                    }
                    assertEquals(method, server.takeRequest().method)
                }
            }
            server.enqueue(MockResponse().setBody("""{"report":{"id":"dr-1","conversation":"c","status":"RECEIVED"}}"""))
            val response = ReportRequest.execute(client, Request.Builder().url(server.url("/fixture")).build(), "submit_report")
            assertEquals("dr-1", DevReports.parse(response, true, null).reportId)
        }
    }

    @Test fun malformedReportAfterUploadRetainsPartialReceipt() = runTest {
        var receipt: String? = null
        try {
            engine.submit("c", false, null, {}, {}, { "receipt" }, { receipt = it }, {
                DevReports.parse(buildJsonObject { putJsonObject("report") { put("id", "") } }, false, it)
            }); fail()
        } catch (_: IllegalArgumentException) { }
        assertEquals("receipt", receipt)
    }

    @Test fun membershipExpiresDuringNotSyncedRecoveryFallsBackOnce() = runTest {
        var sends = 0
        var uploads = 0
        var receipt: String? = null
        val result = engine.submit("c", true, null, {}, { force -> if (force) throw RecordCloud.MemberRequired() },
            { uploads++; "receipt" }, { receipt = it }, {
                if (++sends == 1) throw ReportRequestException("submit_report", 409, "not_synced", null)
                assertEquals("receipt", it); report()
            })
        assertEquals("dr-1", result.reportId); assertEquals(1, uploads); assertEquals("receipt", receipt)
    }

    @Test fun unknownInvalidRecordAndSizeFailuresDoNotFallbackOrPost() = runTest {
        for (status in listOf(400, 413)) {
            try {
                engine.submit("c", true, null, {}, { throw ReportRequestException("upload_backups", status, "invalid_record", null) },
                    { error("no fallback") }, {}, { error("no post") }); fail()
            } catch (e: ReportRequestException) { assertEquals("upload_backups", e.stage) }
        }
    }

    @Test fun privateBackupQuotaFallsBackToOneAuthorizedUploadIncludingForcedSync() = runTest {
        for (forced in listOf(false, true)) {
            var uploads = 0
            var sends = 0
            var receipt: String? = null
            val syncs = mutableListOf<Boolean>()
            val result = engine.submit("c", true, null, {}, { force ->
                syncs += force
                if (force == forced) throw ReportRequestException("upload_backups", 400, "invalid_record", "quota-request", ReportRecordProblem.Quota)
            }, { uploads++; "receipt" }, { receipt = it }, {
                sends++
                if (it == null) throw ReportRequestException("submit_report", 409, "not_synced", null)
                assertEquals("receipt", it); report()
            })
            assertEquals("dr-1", result.reportId)
            assertEquals(1, uploads); assertEquals("receipt", receipt)
            assertEquals(if (forced) listOf(false, true) else listOf(false), syncs)
            assertEquals(if (forced) 2 else 1, sends)
        }
    }

    @Test fun knownBackupQuotaPreservesReceiptForManualRegistrationRetry() = runTest {
        var receipt: String? = null
        var uploads = 0
        var syncs = 0
        var sends = 0
        suspend fun attempt() = engine.submit("c", true, receipt, {},
            { syncs++; throw RecordCloud.QuotaExceeded() }, { uploads++; "receipt" }, { receipt = it }, {
                assertEquals("receipt", it)
                if (++sends == 1) throw ReportRequestException("submit_report", 500, "unavailable", null)
                report()
            })
        try { attempt(); fail() } catch (_: ReportRequestException) { }
        assertEquals(report(), attempt())
        assertEquals(1, syncs); assertEquals(1, uploads); assertEquals(2, sends)
    }

    @Test fun quotaFallbackNeverSwallowsDeveloperQuotaOrOwnerChange() = runTest {
        var sends = 0
        var saved = false
        try {
            engine.submit("c", true, null, {}, { throw RecordCloud.QuotaExceeded() }, {
                throw ReportRequestException("upload_developer", 400, "invalid_record", "req", ReportRecordProblem.Quota)
            }, { saved = true }, { sends++; report() }); fail()
        } catch (e: ReportRequestException) { assertEquals("upload_developer", e.stage) }
        assertFalse(saved); assertEquals(0, sends)
        var ours = true
        try {
            engine.submit("c", true, null, { check(ours) }, { ours = false; throw RecordCloud.QuotaExceeded() },
                { error("must not upload for switched account") }, { saved = true }, { sends++; report() }); fail()
        } catch (_: IllegalStateException) { }
        assertFalse(saved); assertEquals(0, sends)
    }

    @Test fun transportReportsActualBytesAndWhitelistsRecordReason() = runBlocking {
        MockWebServer().use { server ->
            val bytes = ByteArray(256 * 1024) { (it % 127).toByte() }
            server.enqueue(MockResponse().setResponseCode(400).setHeader("X-Request-Id", "quota-request")
                .setBody("""{"error":{"code":"invalid_record","message":"quota exceeded"}}"""))
            val events = java.util.Collections.synchronizedList(mutableListOf<Pair<Long, Long>>())
            val req = Request.Builder().url(server.url("/records/backups/fixture")).put(bytes.toRequestBody()).build()
            try {
                ReportRequest.execute(OkHttpClient(), req, "upload_backups") { sent, total -> events += sent to total }
                fail()
            } catch (e: ReportRequestException) {
                assertEquals(ReportRecordProblem.Quota, e.problem)
                assertEquals("quota-request", e.requestId)
                assertFalse(e.message!!.contains("quota exceeded"))
            }
            assertArrayEquals(bytes, server.takeRequest().body.readByteArray())
            assertEquals(0L to bytes.size.toLong(), events.first())
            assertEquals(bytes.size.toLong() to bytes.size.toLong(), events.last())
            assertTrue(events.size > 2)
            assertTrue(events.zipWithNext().all { (a, b) -> b.first >= a.first && b.second == a.second })
        }
    }

    @Test fun cancellingTransportDoesNotReturnLateSuccess() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{}" ).setBodyDelay(1, TimeUnit.SECONDS))
            var confirmed = false
            val job = launch(Dispatchers.Default) {
                ReportRequest.execute(OkHttpClient(), Request.Builder().url(server.url("/fixture")).build(), "submit_report")
                confirmed = true
            }
            assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertFalse(confirmed)
        }
    }

    @Test fun cancellingDuringUploadStopsByteProgressAndNeverConfirms() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("{}"))
            val bytes = ByteArray(2 * 1024 * 1024)
            val events = java.util.Collections.synchronizedList(mutableListOf<Long>())
            var confirmed = false
            lateinit var job: Job
            job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
                val req = Request.Builder().url(server.url("/records/developer/fixture")).put(bytes.toRequestBody()).build()
                ReportRequest.execute(OkHttpClient(), req, "upload_developer") { sent, _ ->
                    events += sent
                    if (sent > 0) job.cancel()
                }
                confirmed = true
            }
            job.start()
            withTimeout(5_000) { job.join() }
            assertFalse(confirmed)
            assertEquals(2, events.size)
            assertEquals(0L, events.first())
            assertTrue(events.last() in 1 until bytes.size.toLong())
        }
    }

    @Test fun slowUploadIsNotCutByWholeCallTimeoutButPlainRequestStillIs() = runBlocking {
        MockWebServer().use { server ->
            // 服务器每秒只收 64 KB:256 KB 要约 4 秒,超过客户端 1 秒的整次上限(真机慢网络上 40 秒传不完 1 MB)
            server.enqueue(MockResponse().setBody("""{"ok":true}""").throttleBody(64 * 1024, 1, TimeUnit.SECONDS))
            val client = OkHttpClient.Builder().callTimeout(1, TimeUnit.SECONDS).build()
            val bytes = ByteArray(256 * 1024)
            val req = Request.Builder().url(server.url("/records/developer/fixture")).put(bytes.toRequestBody()).build()
            val response = withTimeout(20_000) { ReportRequest.execute(client, req, "upload_developer") { _, _ -> } }
            assertEquals(JsonPrimitive(true), response["ok"])
            assertEquals(bytes.size.toLong(), server.takeRequest().bodySize)

            server.enqueue(MockResponse().setBody("{}").setHeadersDelay(3, TimeUnit.SECONDS))
            try {
                ReportRequest.execute(client, Request.Builder().url(server.url("/fixture")).build(), "submit_report"); fail()
            } catch (e: ReportRequestException) { assertEquals("network", e.code) }
        }
    }
}
