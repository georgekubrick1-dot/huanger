package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 2-A 生成时紧凑 UI 树序列化测试:
 * - 验证深层纯容器套娃折叠、空占位 0 清理、冗余 resourceId/role/description 压缩;
 * - 验证所有可操作 ref、bounds、label、控件状态及 C-1 readOnlyText 100% 保留;
 * - 在真实高冗余屏幕夹具上实测并断言字符降幅 >= 45% (满足 >= 35%-45% 目标)，且零历史改写。
 */
class UiTreeCompactTest {
    private fun wrapDeep(depth: Int, inner: List<UiTreeNode>): UiTreeNode {
        var cur = UiTreeNode(
            role = "LinearLayout",
            bounds = listOf(0, 0, 999, 999),
            resourceId = "com.example.shop:id/wrapper_layer_$depth",
            children = listOf(UiTreeNode("View", listOf(0, 0, 999, 2), resourceId = "com.example.shop:id/divider")) + inner +
                listOf(UiTreeNode("View", listOf(0, 990, 999, 999), resourceId = "com.example.shop:id/spacer")),
        )
        repeat(depth - 1) { d ->
            cur = UiTreeNode(
                role = if (d % 2 == 0) "FrameLayout" else "ViewGroup",
                bounds = listOf(0, 0, 999, 999),
                resourceId = "com.example.shop:id/container_depth_$d",
                children = listOf(cur),
            )
        }
        return cur
    }

    private fun verboseShopSnapshot(): ScreenSnapshot {
        val elements = mutableListOf<UiElement>()
        val cards = mutableListOf<UiTreeNode>()
        var refSeq = 0
        fun nextRef() = "@e${++refSeq}"

        // 顶部搜索框 (editable + resourceId 必须保留短名)
        val searchRef = nextRef()
        elements += UiElement(
            searchRef, "EditText", "搜索商品", 500, 80, listOf(80, 40, 920, 120),
            "et_search_input", clickable = true, editable = true, scrollable = false, focused = true, hint = true,
        )
        val searchNode = UiTreeNode(
            role = "EditText",
            bounds = listOf(80, 40, 920, 120),
            ref = searchRef,
            text = "搜索商品",
            hintText = "搜索商品",
            resourceId = "com.example.shop:id/et_search_input",
            clickable = true,
            editable = true,
            focused = true,
            children = listOf(UiTreeNode("View", listOf(80, 40, 90, 120))),
        )

        // 15 张带多层套娃与重复 description / resourceId 的商品列表项
        for (i in 1..15) {
            val top = 140 + (i - 1) * 55
            val bot = top + 50
            val cardRef = nextRef()
            val titleRef = nextRef()
            val priceRef = nextRef()
            val buyRef = nextRef()
            val title = "第${i}款 精选咖啡豆 500g 中度烘焙"
            val price = "¥${59 + i}.90"
            elements += UiElement(cardRef, "LinearLayout", "$title $price", 500, top + 25, listOf(20, top, 980, bot), null, clickable = true, editable = false, scrollable = false)
            elements += UiElement(titleRef, "TextView", title, 360, top + 12, listOf(40, top + 4, 700, top + 24), null, clickable = false, editable = false, scrollable = false)
            elements += UiElement(priceRef, "TextView", price, 160, top + 36, listOf(40, top + 26, 280, bot - 4), null, clickable = false, editable = false, scrollable = false)
            elements += UiElement(
                buyRef, "Button", "加购", 860, top + 25, listOf(780, top + 8, 950, bot - 8),
                null, clickable = true, editable = false, scrollable = false, states = if (i == 1) setOf(UiStates.SELECTED) else emptySet(),
            )
            val cardNode = wrapDeep(
                5,
                listOf(
                    UiTreeNode(
                        role = "LinearLayout",
                        bounds = listOf(20, top, 980, bot),
                        ref = cardRef,
                        resourceId = "com.example.shop:id/ll_item_card_$i",
                        clickable = true,
                        children = listOf(
                            UiTreeNode("View", listOf(20, top, 30, bot)),
                            UiTreeNode(
                                role = "TextView", bounds = listOf(40, top + 4, 700, top + 24), ref = titleRef,
                                text = title, description = title, resourceId = "com.example.shop:id/tv_product_title_long_name",
                                children = listOf(UiTreeNode("View", listOf(40, top + 4, 45, top + 8))),
                            ),
                            UiTreeNode(
                                role = "TextView", bounds = listOf(40, top + 26, 280, bot - 4), ref = priceRef,
                                text = price, description = price, resourceId = "com.example.shop:id/tv_product_price_amount",
                            ),
                            UiTreeNode(
                                role = "Button", bounds = listOf(780, top + 8, 950, bot - 8), ref = buyRef,
                                text = "加购", resourceId = "com.example.shop:id/btn_add_to_cart_action",
                                clickable = true, checkable = (i == 2), checked = (i == 2), selected = (i == 1), enabled = (i != 3),
                            ),
                        ),
                    ),
                ),
            )
            cards += cardNode
        }

        val root = wrapDeep(6, listOf(searchNode, UiTreeNode("RecyclerView", listOf(0, 130, 999, 999), scrollable = true, children = cards)))
        return ScreenSnapshot(
            snapshotId = "snap-verbose-shop",
            packageName = "com.example.shop",
            elements = elements,
            width = 1080,
            height = 2400,
            windows = listOf(UiWindowTree(10, "application", 0, "商品列表", "com.example.shop", active = true, focused = true, nodes = listOf(root))),
            readOnlyTexts = listOf("限时满减 满99减20"),
        )
    }

    @Test fun emissionTimeCompactionAchievesAtLeast45PercentReductionWhilePreservingAllSemantics() = runTest {
        val snap = verboseShopSnapshot()
        val stats = UiTreeCompact.measure(snap, MAX_ELEMENTS)
        assertTrue(
            "Expected >= 45% char reduction on verbose shop screen, got ${(stats.savedRatio * 100).toInt()}% (${stats.originalChars} -> ${stats.compactChars})",
            stats.savedRatio >= 0.45,
        )

        // 通过 phone_observe 端到端验证输出结构
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = snap
            override suspend fun peek() = snap
        }
        val d = toolDispatcher(port, stableRefs = false)
        val exec = d.execute(Part.ToolCall("obs-1", "phone_observe", "{}"))
        val content = exec.content

        // 1. C-1 readOnlyText 100% 保留
        assertEquals(listOf("限时满减 满99减20"), content["readOnlyText"]!!.jsonArray.map { it.jsonPrimitive.content })

        // 2. 所有可操作 ref (EditText + 15 cards + 15 buy buttons = 31) 全部保留在 elements 和 tree 中
        val els = content["elements"]!!.jsonArray.map { it.jsonObject }
        val expectedActionableRefs = snap.elements.filter { it.clickable || it.editable || it.scrollable }.map { it.ref }.toSet()
        assertEquals(expectedActionableRefs, els.map { it["ref"]!!.jsonPrimitive.content }.toSet())
        assertEquals(ScreenJson.SLIM_FORMAT, content["elementsFormat"]!!.jsonPrimitive.content)

        // 3. 树中无空占位 0、无空包装 {"children":[...]}，所有状态与输入框短 resourceId 均保留
        val tree = content["tree"]!!.jsonArray
        val treeText = tree.toString()
        assertFalse("compact tree must not contain empty placeholder 0 in arrays", ",0" in treeText || "[0" in treeText)
        assertFalse("full package prefix must be stripped from resourceId", "com.example.shop:id/" in treeText)

        val byRef = LinkedHashMap<String, JsonObject>()
        fun collect(el: Any?) {
            when (el) {
                is JsonArray -> el.forEach(::collect)
                is JsonObject -> {
                    el["ref"]?.let { byRef[it.jsonPrimitive.content] = el }
                    el["nodes"]?.let(::collect)
                    el["children"]?.let(::collect)
                }
            }
        }
        collect(tree)

        // 输入框: EditText role、short resourceId、editable、focused、bounds 全部保留
        val searchObj = byRef["@e1"]!!
        assertEquals("EditText", searchObj["role"]!!.jsonPrimitive.content)
        assertEquals("et_search_input", searchObj["resourceId"]!!.jsonPrimitive.content)
        assertEquals("true", searchObj["editable"]!!.jsonPrimitive.content)
        assertEquals("true", searchObj["focused"]!!.jsonPrimitive.content)
        assertEquals(4, searchObj["bounds"]!!.jsonArray.size)

        // 第 1/2/3 个加购按钮状态(selected / checked / enabled=false) 100% 保留
        val buy1 = byRef["@e5"]!!
        assertEquals("Button", buy1["role"]!!.jsonPrimitive.content)
        assertEquals("true", buy1["selected"]!!.jsonPrimitive.content)
        val buy2 = byRef["@e9"]!!
        assertEquals("true", buy2["checked"]!!.jsonPrimitive.content)
        val buy3 = byRef["@e13"]!!
        assertEquals("false", buy3["enabled"]!!.jsonPrimitive.content)

        // 重复 description == text 已去除，但文本本身保留
        val title1 = byRef["@e3"]!!
        assertEquals("第1款 精选咖啡豆 500g 中度烘焙", title1["text"]!!.jsonPrimitive.content)
        assertFalse("duplicate description should be omitted", title1.containsKey("description"))
    }

    @Test fun emissionTimeCompactionIsImmutableAndNeverMutatesEarlierResults() = runTest {
        val snap1 = verboseShopSnapshot()
        val snap2 = snap1.copy(snapshotId = "snap-2", readOnlyTexts = listOf("第二屏只读文字"))
        var calls = 0
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = if (calls++ == 0) snap1 else snap2
            override suspend fun peek() = snap2
        }
        val d = toolDispatcher(port, stableRefs = false)
        val r1 = d.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val r1SerializedBefore = r1.content.toString()
        d.execute(Part.ToolCall("o2", "phone_observe", "{}"))
        assertEquals("earlier emitted screen JSON must remain 100% immutable for KV prefix cache", r1SerializedBefore, r1.content.toString())
    }
}
