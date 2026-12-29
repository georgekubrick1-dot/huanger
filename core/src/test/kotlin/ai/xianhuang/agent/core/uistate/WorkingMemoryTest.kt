package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 2-A 结构化工作记忆 / 证据表测试:
 * - 跨翻页提取并合并 (entity, attributes) 事实(车次/价格/评分/销量/店铺);
 * - 零逐轮历史改写: 正常步不附带 workingMemory，仅在 compacted() 后向新屏一次性带出保留事实;
 * - 受保护页与密码节点绝不进入 WorkingMemory。
 */
class WorkingMemoryTest {
    private fun trainCard(code: String, dep: String, arr: String, seat: String, price: String, top: Int) = UiTreeNode(
        role = "LinearLayout",
        bounds = listOf(20, top, 980, top + 120),
        ref = "@card-$code",
        clickable = true,
        children = listOf(
            UiTreeNode("TextView", listOf(40, top + 10, 200, top + 50), text = code),
            UiTreeNode("TextView", listOf(220, top + 10, 420, top + 50), text = dep),
            UiTreeNode("TextView", listOf(440, top + 10, 640, top + 50), text = arr),
            UiTreeNode("TextView", listOf(40, top + 60, 400, top + 100), text = seat),
            UiTreeNode("TextView", listOf(760, top + 10, 940, top + 50), text = price),
        ),
    )

    private fun shopCard(name: String, rating: String, price: String, dist: String, top: Int) = UiTreeNode(
        role = "LinearLayout",
        bounds = listOf(20, top, 980, top + 140),
        ref = "@shop-$top",
        clickable = true,
        children = listOf(
            UiTreeNode("TextView", listOf(40, top + 10, 600, top + 50), text = name),
            UiTreeNode("TextView", listOf(40, top + 60, 200, top + 100), text = rating),
            UiTreeNode("TextView", listOf(220, top + 60, 400, top + 100), text = price),
            UiTreeNode("TextView", listOf(720, top + 60, 940, top + 100), text = dist),
        ),
    )

    @Test fun retainsAndMergesFactsAcrossScrollsAndSurfacesOnlyAfterCompaction() = runTest {
        val page1 = ScreenSnapshot(
            snapshotId = "p1",
            packageName = "ctrip.android.view",
            elements = listOf(UiElement("@e1", "Button", "G1234", 100, 150, listOf(20, 100, 980, 220), null, true, false, false)),
            width = 1080,
            height = 2400,
            windows = listOf(
                UiWindowTree(
                    1, "application", 0, "高铁", "ctrip.android.view", true, true,
                    listOf(
                        UiTreeNode(
                            "RecyclerView", listOf(0, 100, 999, 999), scrollable = true,
                            children = listOf(
                                trainCard("G1234", "07:35", "11:45", "二等座有票", "¥328", 120),
                                trainCard("G1238", "08:20", "12:30", "二等座余3张", "¥345", 260),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val page2 = ScreenSnapshot(
            snapshotId = "p2",
            packageName = "com.autonavi.minimap",
            elements = listOf(UiElement("@e1", "Button", "江汉路西餐厅", 100, 150, listOf(20, 100, 980, 240), null, true, false, false)),
            width = 1080,
            height = 2400,
            windows = listOf(
                UiWindowTree(
                    2, "application", 0, "美食", "com.autonavi.minimap", true, true,
                    listOf(
                        UiTreeNode(
                            "RecyclerView", listOf(0, 100, 999, 999), scrollable = true,
                            children = listOf(
                                shopCard("鹿角巷法式西餐厅(江汉路店)", "4.9分", "¥168/人", "1.2km", 120),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val page3 = page2.copy(snapshotId = "p3")

        var seq = 0
        val snaps = listOf(page1, page2, page3)
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = snaps[minOf(seq++, snaps.lastIndex)]
            override suspend fun peek() = snaps[minOf(seq, snaps.lastIndex)]
        }
        val d = toolDispatcher(port, stableRefs = false)

        // Step 1 (page1): 未发生压缩，不附带 workingMemory 字段
        val r1 = d.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        assertFalse("workingMemory must NOT be emitted before compaction", r1.content.containsKey("workingMemory"))

        // Step 2 (page2): 未发生压缩，不附带 workingMemory 字段
        val r2 = d.execute(Part.ToolCall("o2", "phone_observe", "{}"))
        assertFalse("workingMemory must NOT be emitted on normal scroll steps", r2.content.containsKey("workingMemory"))

        // 触发历史压缩钩子 (compaction-only)
        d.compacted(keepVisible = setOf("p2"))

        // Step 3 (压缩后第一次 observe): 新屏一次性带回跨翻页保留的 G1234 / G1238 / 西餐厅 事实
        val r3 = d.execute(Part.ToolCall("o3", "phone_observe", "{}"))
        val wm = r3.content["workingMemory"]?.jsonArray?.map { it.jsonPrimitive.content }
        assertNotNull("workingMemory must be surfaced once right after compaction", wm)
        val joined = wm!!.joinToString("\n")
        assertTrue("G1234 fact must survive scroll + compaction: $joined", "G1234" in joined && "¥328" in joined && "二等座有票" in joined)
        assertTrue("G1238 fact must survive scroll + compaction: $joined", "G1238" in joined && "¥345" in joined)
        assertTrue("shop fact must survive compaction: $joined", "鹿角巷法式西餐厅" in joined && "4.9分" in joined && "¥168/人" in joined)

        // Step 4: 消费完压缩摘要后，后续普通步不再重复输出 workingMemory
        val r4 = d.execute(Part.ToolCall("o4", "phone_observe", "{}"))
        assertFalse("workingMemory must not repeat on subsequent non-compacted steps", r4.content.containsKey("workingMemory"))
    }

    @Test fun skipsProtectedScreensAndSecretNodesAndMergesSameEntityAttributes() {
        val wm = WorkingMemory()
        val protectedSnap = ScreenSnapshot(
            snapshotId = "sec-1",
            packageName = "com.eg.android.AlipayGphone",
            elements = listOf(UiElement("@e1", "TextView", "余额 ¥99999", 100, 100, listOf(10, 10, 300, 50), null, false, false, false)),
            width = 1080,
            height = 2400,
            protected = true,
        )
        assertEquals(0, wm.record(protectedSnap))
        assertEquals(0, wm.size)

        val secretNodeSnap = ScreenSnapshot(
            snapshotId = "sec-2",
            packageName = "com.example",
            elements = emptyList(),
            width = 1080,
            height = 2400,
            windows = listOf(
                UiWindowTree(
                    1, "application", 0, null, "com.example", true, true,
                    listOf(
                        UiTreeNode(
                            "LinearLayout", listOf(20, 100, 980, 220), clickable = true,
                            children = listOf(
                                UiTreeNode("TextView", listOf(40, 110, 300, 150), text = "私密密码项", secret = true),
                                UiTreeNode("TextView", listOf(40, 160, 300, 200), text = "¥100"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(0, wm.record(secretNodeSnap))
        assertEquals(0, wm.size)

        // 同一实体跨两页合并属性
        wm.put("汉庭酒店(武汉站店)", mapOf("price" to "¥239/晚"), "ctrip.android.view", "p1")
        wm.put("汉庭酒店(武汉站店)", mapOf("rating" to "4.8分", "distance" to "600m"), "ctrip.android.view", "p2")
        assertEquals(1, wm.size)
        val fact = wm.facts().single()
        assertEquals("¥239/晚", fact.attributes["price"])
        assertEquals("4.8分", fact.attributes["rating"])
        assertEquals("600m", fact.attributes["distance"])
    }
}
