package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.eval.Checks
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 读已装应用存储占用(system_app_storage):移植 Mika #1295 的 StorageStatsQueryTest、PhoneStorageAgentTest 和 #1330 里「只看得见自己不算读到」。 */
class AppStorageTest {
    private val own = "xianhuang.mobile"

    @Test fun retriesOneTransientFailure() {
        var attempts = 0

        val result = retryStorageQuery {
            attempts++
            if (attempts == 1) error("stats not ready")
            "ok"
        }

        assertEquals("ok", result)
        assertEquals(2, attempts)
    }

    @Test fun stopsAfterSecondFailure() {
        var attempts = 0
        try {
            retryStorageQuery<String> {
                attempts++
                error("still unavailable")
            }
            fail("expected the second query failure")
        } catch (_: IllegalStateException) {
            assertEquals(2, attempts)
        }
    }

    @Test fun doesNotRetryCancellation() {
        var attempts = 0
        try {
            retryStorageQuery<String> {
                attempts++
                throw CancellationException("cancelled")
            }
            fail("expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, attempts)
        }
    }

    @Test fun doesNotRetryMissingPermission() {
        var attempts = 0
        try {
            retryStorageQuery<String> {
                attempts++
                throw SecurityException("refused")
            }
            fail("expected SecurityException")
        } catch (_: SecurityException) {
            assertEquals(1, attempts)
        }
    }

    // 整个读不了(助手太旧、拿不到存储统计服务)重试也没用
    @Test fun doesNotRetryWhenTheWholeReadIsUnavailable() {
        var attempts = 0
        try {
            retryStorageQuery<String> {
                attempts++
                throw AppStorageUnavailable("helper_outdated", "old helper")
            }
            fail("expected AppStorageUnavailable")
        } catch (_: AppStorageUnavailable) {
            assertEquals(1, attempts)
        }
    }

    private fun row(pkg: String, bytes: Long) = StorageRow(pkg, pkg, bytes, 0, 0)

    // 系统拒绝读某个应用时:不能返回只有读得到的那一两项的列表,要在第一个被拒的应用上就抛出(工具据此报 permission_missing),
    // 也不再把余下几百个包挨个查一遍
    @Test fun refusedReadThrowsInsteadOfListingOnlyReadableApps() = runTest {
        val queried = mutableListOf<String>()
        val installed = listOf(own, "com.other.a", "com.other.b", "com.other.c")
        try {
            storageReport(installed, 50, { it }) { pkg ->
                queried += pkg
                if (pkg == own) row(pkg, 10) else throw SecurityException("Caller does not have access")
            }
            fail("expected SecurityException")
        } catch (_: SecurityException) {
            assertEquals(listOf(own, "com.other.a"), queried)
        }
    }

    // 读得到时按总量倒序取前几项;个别包的其它失败记下来,不影响其余
    @Test fun ranksReadableAppsAndKeepsOtherFailures() = runTest {
        val out = storageReport(listOf("a", "b", "c", "d"), 2, { it }) { pkg ->
            when (pkg) {
                "b" -> throw StorageQueryFailed("NameNotFoundException")
                else -> row(pkg, mapOf("a" to 5L, "c" to 30L, "d" to 20L).getValue(pkg))
            }
        }
        assertEquals(listOf("c", "d"), out["apps"]!!.jsonArray.map { it.jsonObject["package"]!!.jsonPrimitive.content })
        assertEquals(4, out["scanned_packages"]!!.jsonPrimitive.int)
        assertEquals(3, out["readable_packages"]!!.jsonPrimitive.int)
        assertEquals(1, out["failed_packages"]!!.jsonPrimitive.int)
        val failure = out["failures"]!!.jsonArray.single().jsonObject
        assertEquals("b", failure["package"]!!.jsonPrimitive.content)
        assertEquals("NameNotFoundException", failure["error"]!!.jsonPrimitive.content)
    }

    // 总量 = 安装包 + 数据;数据已含缓存,缓存单列、不重复计。名字只给取出来的那几项补
    @Test fun totalCountsCacheOnceAndOnlyReturnedRowsAreDescribed() = runTest {
        val described = mutableListOf<String>()
        val out = storageReport(
            listOf("big", "small"), 1, { it },
            describe = { described += it.pkg; it.copy(app = "大应用 13800138000") },
        ) { pkg ->
            if (pkg == "big") StorageRow(pkg, pkg, 500_000_000, 11_800_000_000, 2_100_000_000, system = false)
            else StorageRow(pkg, pkg, 1_000_000, 2_000_000, 500_000, system = true)
        }
        assertEquals(listOf("big"), described)
        val app = out["apps"]!!.jsonArray.single().jsonObject
        assertEquals(12_300_000_000, app["total_bytes"]!!.jsonPrimitive.long)
        assertEquals("12.3 GB", app["total"]!!.jsonPrimitive.content)
        assertEquals("500 MB", app["app_size"]!!.jsonPrimitive.content)
        assertEquals("11.8 GB", app["data"]!!.jsonPrimitive.content)
        assertEquals("2.1 GB", app["cache"]!!.jsonPrimitive.content)
        assertFalse(app["system"]!!.jsonPrimitive.boolean)
        // 应用名里的长数字和 phone_list_apps 一样打码
        assertEquals("大应用 138******00", app["app"]!!.jsonPrimitive.content)
    }

    // 任务取消了就不再往下查
    @Test fun stopsQueryingOnceCancelled() {
        val job = Job()
        var queried = 0
        try {
            runBlocking(job) {
                storageReport((1..100).map { "p$it" }, 50, { it }) { pkg ->
                    if (++queried == 3) job.cancel()
                    row(pkg, 1)
                }
            }
            fail("expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(3, queried)
        }
    }

    @Test fun appListWithOnlyOurselvesIsNotASuccessfulRead() {
        for (list in listOf(listOf(own), emptyList())) {
            try {
                requireOtherApps(list, own) { it }
                fail("a list with no app but 闲晃 must not count as read: $list")
            } catch (_: SecurityException) {
            }
        }
    }

    @Test fun appListWithOtherAppsPassesThrough() {
        val list = listOf(own, "android", "com.android.systemui")
        assertEquals(list, requireOtherApps(list, own) { it })
    }

    @Test fun sizesUsePowersOfTenLikeSettings() {
        assertEquals("12.3 GB", storageSize(12_345_678_901))
        assertEquals("1.0 GB", storageSize(1_000_000_000))
        assertEquals("512 MB", storageSize(512_400_000))
        assertEquals("0 KB", storageSize(0))
    }

    private fun toolCall(args: String) = ModelReply(listOf(Part.ToolCall("s1", APP_STORAGE, args)), StopReason.ToolUse, null)

    private fun resultOf(m: FakeModel) = m.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single().content

    // 「哪个 App 最占空间」:模型调 system_app_storage,读到的排名进结果,也进核查材料(回答里的名字和数值对得上)
    @Test fun naturalLanguageQuestionReadsAndReportsLargestInstalledApp() = runTest {
        var asked = 0
        val src = AppStorageSource { limit ->
            asked = limit
            storageReport(listOf("com.example.small", "com.example.large"), limit, { it }, describe = { it.copy(app = if (it.pkg.endsWith("large")) "大块头" else "小不点") }) { pkg ->
                if (pkg.endsWith("large")) StorageRow(pkg, pkg, 1_000_000_000, 8_000_000_000, 3_000_000_000, system = false)
                else StorageRow(pkg, pkg, 200_000_000, 1_000_000_000, 100_000_000, system = true)
            }
        }
        val answer = "占空间最多的是大块头，总占用 9.0 GB，其中缓存 3 GB。"
        val m = FakeModel(toolCall("""{"limit":5}"""), answerReply(answer))
        val events = mutableListOf<RunEvent>()
        AgentLoop(m, toolDispatcher(FakeScreen(), appStorage = src), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run("哪个应用最占空间")

        assertEquals(5, asked)
        val apps = Json.parseToJsonElement(resultOf(m)).jsonObject["apps"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("com.example.large", "com.example.small"), apps.map { it["package"]!!.jsonPrimitive.content })
        assertEquals("大块头", apps.first()["app"]!!.jsonPrimitive.content)
        val evidence = events.filterIsInstance<RunEvent.Observed>().map { it.text }.single { "应用存储占用" in it }
        assertTrue(evidence, "大块头(com.example.large):总占用 9 GB(9.0 GB),安装包 1 GB(1.0 GB),数据 8 GB(8.0 GB)(其中缓存 3 GB(3.0 GB))" in evidence)
        assertTrue(evidence, "小不点(com.example.small,系统自带):总占用 1.2 GB" in evidence)
        assertTrue(evidence, Checks.grounded(answer, listOf(evidence), 2))
    }

    // 助手没连着、系统不让读:如实报错,不当成「没有应用」
    @Test fun unavailableAndRefusedReadsAreReportedAsErrors() = runTest {
        for ((thrown, code) in listOf<Pair<Exception, String>>(
            AppStorageUnavailable("helper_unavailable", "helper is not connected") to "helper_unavailable",
            SecurityException("only itself is visible") to "permission_missing",
        )) {
            val m = FakeModel(toolCall("{}"), answerReply("读不到"))
            AgentLoop(m, toolDispatcher(FakeScreen(), appStorage = { throw thrown }), "BASE").run("哪个应用最占空间")
            val result = Json.parseToJsonElement(resultOf(m)).jsonObject
            assertFalse(result.toString(), result["ok"]!!.jsonPrimitive.boolean)
            assertEquals(code, result["error"]!!.jsonPrimitive.content)
            assertFalse(result.toString(), "apps" in result)
        }
    }

    // 宿主没给端口(商店包)时不提供这个工具
    @Test fun notOfferedWithoutASource() {
        assertFalse(toolDispatcher(FakeScreen()).ctx.deferrable.containsKey(APP_STORAGE))
        assertTrue(toolDispatcher(FakeScreen(), appStorage = { error("unused") }).ctx.deferrable.containsKey(APP_STORAGE))
    }
}
