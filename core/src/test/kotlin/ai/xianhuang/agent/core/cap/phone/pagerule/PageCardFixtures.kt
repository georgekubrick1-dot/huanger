package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree

/**
 * 页面卡片测试用的规则文件和读屏。包名、资源名、文字都是为测试编的(一个虚构的购物 App),不取自任何真实 App 或第三方规则。
 */
object PageCardFixtures {
    const val PKG = "com.example.shop"

    val RULES = """
    {"version":1,"revision":7,"updated":"2026-11-18","cards":{"mode":"hint"},"apps":[
      {"package":"$PKG","rules":[],"pages":[
        {"id":"shop.home","type":"home","name":"示例商城·首页",
         "verified":true,"match":{"all":[{"vid":"home_tabs"},{"desc":"搜索栏"}]},
         "controls":{
           "search_box":{"label":"搜索框","sel":{"desc":"搜索栏"},"risk":"reversible","to":"search"}
         }},
        {"id":"shop.search","type":"search","name":"示例商城·搜索",
         "verified":true,"match":{"all":[{"vid":"search_edit"},{"text":"历史搜索"}],"none":[{"desc":"筛选"}]},
         "controls":{
           "search_button":{"label":"搜索键","sel":{"vid":"search_btn"},"risk":"reversible","to":"search_results"},
           "back":{"label":"返回","sel":{"vid":"btn_back"},"risk":"reversible"}
         }},
        {"id":"shop.results","type":"search_results","name":"示例商城·搜索结果",
         "verified":true,"match":{"all":[{"vid":"search_edit"},{"desc":"筛选"}],"none":[{"text":"历史搜索"}]},
         "controls":{
           "filter":{"label":"筛选","sel":{"desc":"筛选"},"risk":"reversible"},
           "back":{"label":"返回","sel":{"vid":"btn_back"},"risk":"reversible","to":"search"},
           "add_to_cart":{"label":"加入购物车","sel":{"desc":"加入购物车"},"risk":"commit"},
           "tab":{"label":"排序","sel":{"className":"Tab"},"risk":"reversible"},
           "quick_buy":{"label":"快捷入口","sel":{"vid":"quick_entry"},"risk":"reversible"},
           "unmarked":{"label":"没写风险","sel":{"vid":"open_cart"}}
         }}
      ]}
    ]}
    """.trimIndent()

    fun set(mode: String? = null): PageRuleSet =
        PageRuleSet.parse(if (mode == null) RULES else RULES.replace("\"cards\":{\"mode\":\"hint\"}", "\"cards\":{\"mode\":\"$mode\"}"))!!

    /** [x] 给并排的元素各占一段横向位置(默认整行宽);同一行的两个标签不能外框完全重合,否则会被当成同一按钮的嵌套外框。 */
    private fun el(ref: String, name: String, vid: String?, y: Int, role: String = "Button", click: Boolean = true, x: IntRange = 0..999) =
        UiElement(ref, role, name, (x.first + x.last) / 2, y + 20, listOf(x.first, y, x.last, y + 40), vid?.let { "$PKG:id/$it" }, click, false, false)

    /** 元素表之外只在窗口树里的不可点文字(认页面要用)。 */
    private fun windows(vararg texts: String) = listOf(UiWindowTree(1, "application", 0, null, PKG, true, true, texts.mapIndexed { i, t ->
        UiTreeNode("TextView", listOf(0, 900 + i * 50, 999, 940 + i * 50), text = t)
    }))

    fun home(id: String = "h1") = ScreenSnapshot(id, PKG, listOf(
        el("@e1", "搜索栏", "search_bar", 100),
        el("@e2", "", "home_tabs", 2000, role = "TabWidget", click = false),
    ), 1080, 2400)

    fun search(id: String = "s1") = ScreenSnapshot(id, PKG, listOf(
        el("@e1", "", "btn_back", 40),
        el("@e2", "", "search_edit", 100, role = "EditText"),
        el("@e3", "搜索", "search_btn", 100),
    ), 1080, 2400, windows = windows("历史搜索"))

    fun results(id: String = "r1", quickEntryName: String = "看看") = ScreenSnapshot(id, PKG, listOf(
        el("@e1", "", "btn_back", 40),
        el("@e2", "", "search_edit", 100, role = "EditText"),
        el("@e3", "筛选", null, 200),
        el("@e4", "综合", null, 200, role = "Tab", x = 0..499),
        el("@e5", "销量", null, 200, role = "Tab", x = 500..999),
        el("@e6", "加入购物车", null, 600),
        el("@e7", quickEntryName, "quick_entry", 700),
        el("@e8", "", "open_cart", 800),
    ), 1080, 2400)

    /** 同一个 App 里卡片没覆盖的页面。 */
    fun other(id: String = "o1") = ScreenSnapshot(id, PKG, listOf(el("@e1", "我的订单", "orders", 100)), 1080, 2400)
}
