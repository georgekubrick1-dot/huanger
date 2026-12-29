package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Test

/** 读屏文字一行一个(0.7.3.20 ⑧):整块里的小节点不再各写一遍;同样的字在别处再出现照写。数据取自农场 12-24 落盘的读屏树。 */
class ScreenTextLinesTest {
    private var n = 0
    private fun el(name: String, l: Int, t: Int, r: Int, b: Int, click: Boolean = false, edit: Boolean = false, role: String = "TextView") =
        UiElement("@e${++n}", role, name, (l + r) / 2, (t + b) / 2, listOf(l, t, r, b), null, click, edit, false)

    private fun lines(vararg e: UiElement) = screenText(ScreenSnapshot("p1", "com.example", e.toList(), 1080, 2400)).lines().drop(1)

    /** pld-meiyou-11-s3r30a1 第 1 步:底部按钮也叫「月经来了」,以前整屏去重,时间线上那一条就没了,判分说「11月14日」不是来的日子。 */
    @Test fun aWordOnTheTimelineIsNotLostToAButtonWithTheSameName() {
        assertEquals(listOf("记录月经来了 月经来了 记录症状 症状", "18:17", "月经来了", "11月18日 周三", "18:56", "月经走喽"), lines(
            el("记录月经来了 月经来了 记录症状 症状", 33, 706, 967, 932, click = true),
            el("记录月经来了", 61, 732, 237, 820, click = true), el("月经来了", 61, 782, 237, 805),
            el("记录症状", 237, 732, 413, 820, click = true), el("症状", 237, 782, 413, 805),
            el("18:17", 67, 116, 967, 157, click = true), el("18:17", 100, 131, 193, 157),
            el("月经来了", 67, 157, 967, 228, click = true), el("月经来了", 100, 183, 367, 212),
            el("11月18日 周三", 67, 317, 967, 369, click = true), el("11月18日", 67, 332, 291, 368), el("周三", 302, 332, 374, 368),
            el("18:56", 67, 379, 967, 420, click = true), el("18:56", 100, 394, 203, 420),
            el("月经走喽", 67, 420, 967, 491, click = true), el("月经走喽", 100, 446, 367, 474),
        ))
    }

    /** 13r-mhealth-21-s3r30a1 经期历史:两个「天」只留一个时,「28」后面没了单位,平均周期读不出来。 */
    @Test fun everyNumberKeepsItsOwnUnit() {
        assertEquals(listOf("5", "天", "平均经期", "28", "天", "平均周期"), lines(
            el("5", 31, 156, 115, 189), el("天", 120, 169, 151, 186), el("平均经期", 31, 189, 203, 207),
            el("28", 500, 156, 618, 189), el("天", 624, 169, 655, 186), el("平均周期", 500, 189, 672, 207),
        ))
    }

    /** 截断过的整块名字里没有的那几段照写;字是另一个词的一部分不算写过;输入框自己那一行一直写。 */
    @Test fun onlyWholePiecesAlreadyWrittenAreLeftOut() {
        assertEquals(listOf("记录体重 体重 …", "睡眠", "共15件 ¥19.9", "5", "搜索框 iPhone 13", "iPhone 13"), lines(
            el("记录体重 体重 …", 0, 0, 999, 200, click = true), el("体重", 10, 10, 100, 50), el("睡眠", 110, 10, 200, 50),
            el("共15件 ¥19.9", 0, 300, 999, 400, click = true), el("¥19.9", 10, 310, 100, 350), el("5", 110, 310, 200, 350),
            el("搜索框 iPhone 13", 0, 500, 999, 600, click = true), el("iPhone 13", 10, 510, 600, 590, edit = true, role = "EditText"),
        ))
    }

    /**
     * pld f-meiyou-two 第 6 步(美柚记录页):「11月14日」滚到顶边只剩一条线,不是可操作元素,以前落到屏末,
     * 上面只剩「18:17 月经来了」,判分说这一天没有对应的记录。按控件树的先后插回原位;树里没有的照旧放末尾。
     */
    @Test fun readOnlyTextStaysWhereItIsOnTheScreen() {
        val day = el("11月3日 周二", 67, 317, 967, 369); val came = el("月经来了", 67, 157, 967, 228); val again = el("月经来了", 67, 420, 967, 491)
        fun node(ref: String?, text: String, vararg kids: UiTreeNode) = UiTreeNode("TextView", listOf(67, 105, 293, 105), ref = ref, text = text, children = kids.toList())
        val tree = UiTreeNode("ListView", listOf(0, 0, 999, 999), children = listOf(
            node(null, "11月14日"), node(null, "周六"), node(came.ref, "月经来了"), node(day.ref, "11月3日 周二"), node(again.ref, "月经来了"), node(null, "没有更多了")))
        val s = ScreenSnapshot("p1", "com.example", listOf(came, day, again), 1080, 2400,
            windows = listOf(UiWindowTree(1, "app", 0, null, "com.example", true, true, listOf(tree))), readOnlyTexts = listOf("端口补的一句"))
        assertEquals(listOf("11月14日", "周六", "月经来了", "11月3日 周二", "月经来了", "端口补的一句", "没有更多了"), screenText(s).lines().drop(1))
    }
}
