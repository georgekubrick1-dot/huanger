package ai.xianhuang.agent.core.cap.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 上报 1a70953a(0.7.2):「去淘宝、京东、拼多多比一下 iPhone 的折叠屏」开局把用户连过的腾讯文档、云效、高德、滴滴全连了,
 * 腾讯文档没连上,任务卡片报「MCP 服务器连接失败:腾讯文档」。只连和任务对得上的连接应用。
 */
class McpTaskScopeTest {
    private val catalog = McpConnectorCatalog.bundled()
    private fun c(id: String) = requireNotNull(catalog.byId(id)) { id }

    /** 这位用户实际连着的四个应用(轨迹里 load_tools 目录列着云效、高德、滴滴,腾讯文档没连上)。 */
    private val linked = listOf("tencent-docs" to "腾讯文档", "yunxiao" to "云效", "amap" to "高德地图", "didi" to "滴滴出行")

    private fun picked(vararg texts: String) =
        linked.filter { (id, name) -> McpTaskScope.relevant(texts.toList(), c(id), name) }.map { it.first }

    @Test fun shoppingComparisonConnectsNothing() {
        for (task in listOf(
            "去淘宝、京东、拼多多比一下iPhone的折叠屏，谁家的更便宜？我要512G的。",
            "帮我在淘宝买一包抽纸",
            "拼多多上看看这个耳机多少钱",
            "点个外卖，常点的那家牛肉粿条",
        )) assertEquals(task, emptyList<String>(), picked(task))
    }

    @Test fun docsTasksStillConnectTencentDocs() {
        for (task in listOf(
            "把这三家的价格整理到腾讯文档里",
            "比完价做成一个表格发我",
            "在线文档里新建一份周报",
            "打开我的智能表格看看",
        )) assertTrue(task, "tencent-docs" in picked(task))
    }

    @Test fun earlierTurnsCount() {
        assertTrue("tencent-docs" in picked("接着做吧", "把会议纪要写进腾讯文档"))
        assertEquals(emptyList<String>(), picked("接着做吧", "去京东看看显卡价格"))
    }

    @Test fun otherCategoriesMatchTheirOwnTasks() {
        assertEquals(listOf("didi"), picked("帮我打车去机场"))
        assertEquals(listOf("amap"), picked("从公司怎么去汇公馆"))
        assertEquals(listOf("yunxiao"), picked("看下云效上那条流水线挂了没"))
    }

    @Test fun manuallyAddedServersAreAlwaysConnected() {
        assertTrue(McpTaskScope.relevant(listOf("去淘宝比价"), null, "我的服务"))
    }

    @Test fun blankTaskConnectsNoCatalogApp() {
        assertFalse(McpTaskScope.relevant(listOf(""), c("tencent-docs"), "腾讯文档"))
    }
}
