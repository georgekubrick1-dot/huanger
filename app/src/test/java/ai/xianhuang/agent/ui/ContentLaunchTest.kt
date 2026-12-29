package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.record.ContentCard
import ai.xianhuang.agent.ui.ContentLaunch.Step
import org.junit.Assert.assertEquals
import org.junit.Test

/** 点开内容卡按什么先后试:App 链接 → 来源 App 开网页链接 → 打开来源 App(回到留着的那页或首页) → 浏览器。 */
class ContentLaunchTest {
    @Test
    fun bilibiliVideoTriesDeepLinkFirstThenAppThenBrowser() {
        val card = ContentCard("教程", null, "tv.danmaku.bili", null, "bilibili://video/BV1REx46NEc4", "https://www.bilibili.com/video/BV1REx46NEc4")
        assertEquals(
            listOf(
                Step.View("bilibili://video/BV1REx46NEc4", "tv.danmaku.bili"),
                Step.View("https://www.bilibili.com/video/BV1REx46NEc4", "tv.danmaku.bili"),
                Step.Launch("tv.danmaku.bili"),
                Step.View("https://www.bilibili.com/video/BV1REx46NEc4", null),
            ),
            ContentLaunch.steps(card),
        )
    }

    @Test
    fun noLinkJustBringsTheAppBack() {
        assertEquals(listOf(Step.Launch("com.xingin.xhs")), ContentLaunch.steps(ContentCard("笔记", "开卷读书", "com.xingin.xhs", null, null, null)))
    }

    @Test
    fun webPageOpensInBrowser() {
        val url = "https://book.douban.com/subject/36518892/"
        assertEquals(listOf(Step.View(url, null)), ContentLaunch.steps(ContentCard("埃隆·马斯克传", null, null, "book.douban.com", null, url)))
    }
}
