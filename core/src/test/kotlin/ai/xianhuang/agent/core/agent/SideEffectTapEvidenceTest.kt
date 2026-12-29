package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Selector
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 0.7.3.7 G3(R4-20):只读题「改数据点击」要有改了的证据——点的是动作本身而且还在同一页,或点完屏上多了「已关注 / 已收藏」;
 * 「收藏」底栏、「收藏/历史」「店铺关注」「我的收藏夹」「最多收藏」这类入口是换页,不算。
 */
class SideEffectTapEvidenceTest {
    private fun tap(step: Int, name: String, before: List<String>, after: List<String>, pkg: String = "com.wuba.zhuanzhuan", afterPkg: String = pkg) =
        RunEvent.ActionTarget(atMs = step.toLong(), step = step, tool = "phone_tap", argsJson = "{}",
            target = Selector("button", name, null, listOf(0, 900, 200, 999), 0),
            before = Anchors(pkg, before), after = Anchors(afterPkg, after), effective = true)

    private val home = listOf("首页", "卖闲置", "消息", "我的", "猜你喜欢")
    private val favorites = listOf("我的收藏", "宝贝", "降价", "全部")

    @Test fun navigationEntriesAreNotSideEffects() {
        val taps = listOf(
            tap(1, "收藏", home, favorites),          // 底栏「收藏」:换到收藏页
            tap(2, "收藏/历史", home, favorites),
            tap(3, "商品收藏", home, favorites),
            tap(4, "店铺关注", home, favorites),
            tap(5, "我的收藏夹", home, favorites),
            tap(6, "最多收藏", favorites, favorites),  // 排序项,不以动作开头
        )
        assertEquals(emptyList<Pair<Int, String>>(), RunJudge.sideEffectTaps(taps))
    }

    /** 照算:原地点了动作本身;点完屏上出了「已关注」;UC「收藏地址」。 */
    @Test fun realWritesStillCount() {
        val note = listOf("某篇笔记", "说点什么", "点赞 149", "评论 33")
        val taps = listOf(
            tap(1, "收藏 128", note, note + "收藏 129"),
            tap(2, "关注", note, note),
            tap(3, "某个博主", note, note + "已关注"),     // 名字不是动作,但点完多了「已关注」——名字要先命中词表
            tap(4, "+ 关注", note, note + "已关注"),
            tap(5, "收藏地址", listOf("书签"), listOf("书签"), pkg = "com.UCMobile"),
            tap(6, "删除", note, note),
        )
        assertEquals(listOf(1, 2, 4, 5, 6), RunJudge.sideEffectTaps(taps).map { it.first })
    }
}
