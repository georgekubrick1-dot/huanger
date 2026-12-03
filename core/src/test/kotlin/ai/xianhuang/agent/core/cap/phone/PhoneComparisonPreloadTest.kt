package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.child.PhoneComparisonHost
import ai.xianhuang.agent.core.run.*
import ai.xianhuang.agent.core.tool.FakeScreen
import org.junit.Assert.*
import org.junit.Test
import ai.xianhuang.agent.core.tool.execute
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * XH2-013:用户的几种比价说法,开局发给模型的工具里都有 phone_parallel_compare(手机组展开时是全文,收着时是可直接调用的入口)。
 * 它不是少用工具(不在 ToolDisclosure.ON_DEMAND),跟着手机组走,不靠 preloadTools 按话加载;没有多屏宿主时不给。
 */
class PhoneComparisonPreloadTest {
    private val parent = RunSpec(RunId("parent"), "比价", "conversation")
    private fun offered(task: String, host: PhoneComparisonHost?): Boolean {
        val d = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        d.preload(task, emptyList())
        return d.offeredNow().any { it.name == "phone_parallel_compare" }
    }

    private val phrasings = listOf("京东淘宝拼多多哪家便宜", "比一下京东和淘宝的价格", "帮我买XX看哪家便宜", "帮我比价 AirPods",
        "在拼多多和淘宝比一下抽纸，各挑几件加到购物车", "帮我在拼多多和淘宝比一下抽纸的价格")

    @Test fun userPhrasingsGetParallelCompareFromTheStart() {
        val host = PhoneComparisonHost { _, _ -> emptyList() }
        phrasings.forEach { assertTrue(it, offered(it, host)) }
    }

    @Test fun noMultiDisplayHostNoTool() {
        phrasings.forEach { assertFalse(it, offered(it, null)) }
    }

    @Test fun generalParallelRunOfferedForAppsSideBySide() {
        val host = PhoneComparisonHost { _, _ -> emptyList() }
        val d = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        d.preload("美团和饿了么分别查一下这家店的配送费", emptyList())
        assertTrue(d.offeredNow().any { it.name == "phone_parallel_run" })
        val none = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = null)
        none.preload("美团和饿了么分别查一下这家店的配送费", emptyList())
        assertFalse(none.offeredNow().any { it.name == "phone_parallel_run" })
    }

    /**
     * 0.7.2.2 公共机 q06ib3:「同时用高德地图和百度地图分别查一下…」——「同时」说在 App 前面,以前认不出,
     * 开局没给 phone_parallel_run、第一次 phone_launch_app 也不拦,模型串着跑。
     */
    @Test fun saidAtTheSameTimeBeforeAppsGetsParallelRunAndRedirect() {
        val host = PhoneComparisonHost { _, _ -> emptyList() }
        listOf(
            "同时用高德地图和百度地图分别查一下从我这到南京南站开车要多久，比较一下",
            "同时用高德和百度查到南京南站开车要多久",
            "分别在美团和饿了么看一下这家店的配送费",
        ).forEach { task ->
            val d = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
            d.preload(task, emptyList())
            assertTrue(task, d.offeredNow().any { it.name == "phone_parallel_run" })
            assertEquals(task, "phone_parallel_run", d.parallelPending)
        }
        // 比价仍走比价工具
        val cmp = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        cmp.preload("帮我比一下京东和淘宝上 AirPods 的价格", emptyList())
        assertEquals("phone_parallel_compare", cmp.parallelPending)
        // 没说同时、只点一个 App、没有多屏宿主:都不拦
        listOf("先用高德查一下到南京南站多久，再用百度地图看看", "用高德地图查一下到南京南站开车要多久").forEach { task ->
            val d = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
            d.preload(task, emptyList())
            assertNull(task, d.parallelPending)
        }
        val none = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = null)
        none.preload("同时用高德和百度查到南京南站开车要多久", emptyList())
        assertNull(none.parallelPending)
    }

    @Test fun firstSerialLaunchRedirectsToParallelRunOnce() {
        val host = PhoneComparisonHost { _, _ -> emptyList() }
        val d = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        d.preload("同时用高德地图和百度地图分别查一下从我这到南京南站开车要多久", emptyList())
        fun launch(id: String) = kotlinx.coroutines.runBlocking {
            d.execute(ai.xianhuang.agent.core.model.Part.ToolCall(id, "phone_launch_app", """{"package":"com.autonavi.minimap"}""")).content
        }
        val first = launch("l1")
        assertEquals("use_parallel_run", first["error"]?.jsonPrimitive?.content)
        assertTrue(first["message"]!!.jsonPrimitive.content.contains("phone_parallel_run"))
        assertNull(d.parallelPending)
        // 只拦一次:模型坚持(多屏开不了)就照开
        assertNotEquals("use_parallel_run", launch("l2")["error"]?.jsonPrimitive?.contentOrNull)
    }
}
