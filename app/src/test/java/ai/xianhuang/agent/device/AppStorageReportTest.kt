package ai.xianhuang.agent.device

import ai.xianhuang.agent.cap.phone.shell.ShellAppStorage
import ai.xianhuang.agent.core.general.AppStorageUnavailable
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 把内置助手给的包列表和逐包占用拼成 system_app_storage 的结果(移植 Mika #1295、#1330 的行为,闲晃经助手读):
 * 只看得见自己、系统拒绝、助手太旧、拿不到存储统计服务时都如实报读不了,不返回残缺的列表。
 */
class AppStorageReportTest {
    private val own = "xianhuang.mobile"
    private fun stats(app: Long, data: Long = 0, cache: Long = 0, system: Boolean? = false) = HelperStats(app, data, cache, system)

    @Test fun ranksByTotalAndNamesOnlyTheReturnedApps() = runTest {
        val labelled = mutableListOf<String>()
        val out = appStorageReport(
            own, 2,
            packages = { listOf(own, "com.a", "com.b", "com.gone") },
            stats = { pkg ->
                when (pkg) {
                    own -> stats(100_000_000)
                    "com.a" -> stats(1_000_000_000, 4_000_000_000, 1_500_000_000)
                    "com.b" -> stats(2_000_000_000, 500_000_000, system = true)
                    else -> HelperStats(0, 0, 0, null, error = "NameNotFoundException")
                }
            },
            label = { pkg -> labelled += pkg; if (pkg == "com.a") "甲应用" else null },
        )
        val apps = out["apps"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("com.a", "com.b"), apps.map { it["package"]!!.jsonPrimitive.content })
        // 取不到名字的用包名
        assertEquals(listOf("甲应用", "com.b"), apps.map { it["app"]!!.jsonPrimitive.content })
        assertEquals(listOf("com.a", "com.b"), labelled)
        assertEquals("5.0 GB", apps[0]["total"]!!.jsonPrimitive.content)
        assertEquals("1.5 GB", apps[0]["cache"]!!.jsonPrimitive.content)
        assertTrue(apps[1]["system"]!!.jsonPrimitive.boolean)
        assertEquals(4, out["scanned_packages"]!!.jsonPrimitive.int)
        assertEquals(3, out["readable_packages"]!!.jsonPrimitive.int)
        assertEquals(1, out["failed_packages"]!!.jsonPrimitive.int)
        assertEquals("NameNotFoundException", out["failures"]!!.jsonArray.single().jsonObject["error"]!!.jsonPrimitive.content)
    }

    // 一个包第一次没查到(存储统计还在初始化)再查一次
    @Test fun retriesAPackageOnce() = runTest {
        var asked = 0
        val out = appStorageReport(own, 5, { listOf(own, "com.a") }, { pkg ->
            if (pkg == "com.a" && ++asked == 1) HelperStats(0, 0, 0, null, error = "IOException") else stats(1_000_000)
        }, { null })
        assertEquals(2, asked)
        assertEquals(0, out["failed_packages"]!!.jsonPrimitive.int)
    }

    // 列表里只有闲晃自己不算读到
    @Test fun listShowingOnlyOurselvesIsRefused() = runTest {
        var queried = 0
        try {
            appStorageReport(own, 50, { listOf(own) }, { queried++; stats(1) }, { null })
            fail("expected SecurityException")
        } catch (_: SecurityException) {
            assertEquals(0, queried)
        }
    }

    // 系统拒绝读别的应用:第一个被拒就停,不返回只有自己的列表
    @Test fun refusalStopsAtTheFirstRefusedApp() = runTest {
        val queried = mutableListOf<String>()
        try {
            appStorageReport(own, 50, { listOf(own, "com.a", "com.b") }, { pkg ->
                queried += pkg
                if (pkg == own) stats(1) else HelperStats(0, 0, 0, null, error = ShellAppStorage.ERROR_DENIED)
            }, { null })
            fail("expected SecurityException")
        } catch (_: SecurityException) {
            assertEquals(listOf(own, "com.a"), queried)
        }
    }

    @Test fun reportsWhyTheWholeReadIsUnavailable() = runTest {
        val cases = listOf<Pair<String, suspend () -> Unit>>(
            // 助手没给出包列表
            "app_list_unavailable" to { appStorageReport(own, 50, { null }, { stats(1) }, { null }) },
            // 还在跑的是没有这个方法的旧助手
            "helper_outdated" to { appStorageReport(own, 50, { listOf(own, "com.a") }, { null }, { null }) },
            // 助手拿不到存储统计服务
            "storage_stats_unavailable" to {
                appStorageReport(own, 50, { listOf(own, "com.a") }, { HelperStats(0, 0, 0, null, error = ShellAppStorage.ERROR_UNAVAILABLE) }, { null })
            },
        )
        for ((code, read) in cases) {
            try {
                read()
                fail("expected $code")
            } catch (e: AppStorageUnavailable) {
                assertEquals(code, e.code)
            }
        }
        assertEquals("helper_unavailable", helperOff().code)
    }
}
