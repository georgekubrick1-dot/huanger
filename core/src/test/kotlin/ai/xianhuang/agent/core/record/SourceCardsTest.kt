package ai.xianhuang.agent.core.record

import ai.xianhuang.agent.core.observation.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 信源卡:结果页没有合适的卡片时,用一张富文本卡说明信息来自哪个 App。 */
class SourceCardsTest {
    private fun app(id: Int, pkg: String, text: String, title: String? = null) =
        RunEvent.Observed(id.toLong(), id, text, id, place = Place.app(pkg), title = title)
    private fun page(id: Int, url: String, text: String) = RunEvent.Observed(id.toLong(), id, text, id, place = Place.page(url))
    private fun ended(answer: String = "明天北京晴，最高 3 度。", outcome: String = "succeeded") = RunEvent.TaskEnded(100, outcome, answer)

    private val weather = "com.example.weather"
    private val maps = "com.autonavi.minimap"
    private val notes = "com.example.notes"
    private val mail = "com.example.mail"

    @Test
    fun appsReadAreListedInFirstUseOrderOncePerPackage() {
        val cards = SourceCards.of(listOf(
            app(1, maps, "当前 App:$maps\n返回\n北京到天津的驾车路线 约 2 小时"),
            app(2, weather, "当前 App:$weather\n北京 明天 晴 最高 3 度"),
            app(3, maps, "当前 App:$maps\n路线详情页 高速优先 120 公里"),
            ended(),
        ))
        assertEquals(listOf(maps, weather), cards.map { it.pkg })
        // 同一个 App 取最后看的那一页;「当前 App」那一行、「返回」这类按钮名不算
        assertEquals("路线详情页 高速优先 120 公里", cards[0].seen)
        assertEquals("北京 明天 晴 最高 3 度", cards[1].seen)
    }

    @Test
    fun titleWinsOverFirstLineAndLongTextIsClipped() {
        val long = "这是一段非常非常长的界面文字，".repeat(5)
        val cards = SourceCards.of(listOf(app(1, weather, "当前 App:$weather\n$long", title = "七日天气预报"), app(2, notes, "当前 App:$notes\n$long"), ended()))
        assertEquals("七日天气预报", cards[0].seen)
        assertTrue(cards[1].seen!!.endsWith("…"))
        assertEquals(41, cards[1].seen!!.length)
    }

    @Test
    fun lineTheAnswerTalksAboutWinsAndViewIdsAreSkipped() {
        // 取自正式服一题(大众点评找火锅 + 百度地图看路线),截短改写
        val dianping = "com.dianping.v1"
        val baidu = "com.baidu.BaiduMap"
        val cards = SourceCards.of(listOf(
            app(1, dianping, "当前 App:$dianping\n返回\n收藏\n56\ngridView_item_wrapper\n九牛一锅·活牛火锅(武汉天地店) \uFFFC\n¥100/人"),
            app(2, baidu, "当前 App:$baidu\n地图图区\n返回\n九牛一锅活牛火锅 武汉天地店\n语音搜索"),
            app(3, baidu, "当前 App:$baidu\n地图图区\n返回\n停车场\n语音搜索\nquality,q_100"),
            ended("大众点评选的是九牛一锅·活牛火锅（武汉天地店），百度地图上开车 24 分钟，附近有停车场。"),
        ))
        assertEquals(listOf(dianping, baidu), cards.map { it.pkg })
        assertEquals("九牛一锅·活牛火锅(武汉天地店)", cards[0].seen)
        assertEquals("九牛一锅活牛火锅 武汉天地店", cards[1].seen)
        // 回答里没说到的:退回第一行像样的字,控件编号不算
        val plain = SourceCards.of(listOf(app(1, dianping, "当前 App:$dianping\nrootView\ngridView_item_wrapper\n武汉天地火锅排行榜"), ended()))
        assertEquals("武汉天地火锅排行榜", plain[0].seen)
    }

    @Test
    fun atMostThreeApps() {
        val cards = SourceCards.of(listOf(
            app(1, maps, "地图上的一行字"), app(2, weather, "天气上的一行字"), app(3, notes, "笔记上的一行字"), app(4, mail, "邮件上的一行字"), ended(),
        ))
        assertEquals(listOf(maps, weather, notes), cards.map { it.pkg })
    }

    @Test
    fun systemLauncherSelfAndSkippedPackagesAreNotSources() {
        val cards = SourceCards.of(listOf(
            app(1, "com.android.settings", "设置里的一行字"),
            app(2, "com.android.systemui", "通知栏里的一行字"),
            app(3, "com.miui.home.launcher", "桌面上的一行字"),
            app(4, "ai.xianhuang.agent", "闲晃自己的一行字"),
            app(5, "com.huawei.android.launcher", "桌面上的一行字"),
            app(6, "com.oppo.home", "被调用方排除的桌面"),
            app(7, weather, "天气上的一行字"),
            ended(),
        )) { it == "com.oppo.home" }
        assertEquals(listOf(weather), cards.map { it.pkg })
    }

    @Test
    fun noSeenLineWhenNothingReadable() {
        val cards = SourceCards.of(listOf(app(1, weather, "当前 App:$weather\n返回\n12\n更多"), ended()))
        assertEquals(1, cards.size)
        assertNull(cards[0].seen)
    }

    /**
     * 0.7.3.5 真机回归(红米):计算器的信源卡第二行写着「看了：计算 换算 更多」「看了：返回 历史记录 删除」,
     * 列的是屏上并排的按钮名,不是看到的内容。这样的一行不算;一行都挑不出时卡照出、没有第二行。
     */
    @Test
    fun rowOfButtonNamesIsNotWhatWasSeen() {
        val calc = "com.miui.calculator"
        val tabs = SourceCards.of(listOf(app(1, calc, "当前 App:$calc\n计算 换算 更多\n7\n8\n9\n÷"), ended("12×34+56=464。")))
        assertEquals(listOf(calc), tabs.map { it.pkg })
        assertNull(tabs[0].seen)
        val history = SourceCards.of(listOf(app(1, calc, "当前 App:$calc\n返回 历史记录 删除\n464\n975"), ended("历史记录里还有 9 条。")))
        assertEquals(listOf(calc), history.map { it.pkg })
        assertNull(history[0].seen)
        // 按钮条后面有像样的字:取那一行;这一页没有就往前一页找
        val below = SourceCards.of(listOf(app(1, calc, "当前 App:$calc\n返回 历史记录 删除\n最近的十条计算记录"), ended()))
        assertEquals("最近的十条计算记录", below[0].seen)
        val earlier = SourceCards.of(listOf(
            app(1, calc, "当前 App:$calc\n房贷计算器 等额本息 30 年"),
            app(2, calc, "当前 App:$calc\n计算 换算 更多"),
            ended(),
        ))
        assertEquals("房贷计算器 等额本息 30 年", earlier[0].seen)
    }

    @Test
    fun buttonBarIsSeveralShortWordsWithNoDigits() {
        assertTrue(SourceCards.buttonBar("计算 换算 更多"))
        assertTrue(SourceCards.buttonBar("返回 历史记录 删除"))
        assertTrue(SourceCards.buttonBar("首页\t发现  消息 我的"))
        assertTrue(SourceCards.buttonBar("取消 确定"))
        assertTrue(SourceCards.buttonBar("清除 | 退格 | 百分号 | 除"))
        assertTrue(SourceCards.buttonBar("首页｜发现｜我的"))
        // 一个词不是「条」(单个按钮名另按字数挡);有一段长的、带数字或标点的是内容
        assertFalse(SourceCards.buttonBar("历史记录"))
        assertFalse(SourceCards.buttonBar("武汉天地火锅排行榜"))
        assertFalse(SourceCards.buttonBar("北京 明天 晴 最高 3 度"))
        assertFalse(SourceCards.buttonBar("路线详情页 高速优先 120 公里"))
        assertFalse(SourceCards.buttonBar("九牛一锅活牛火锅 武汉天地店"))
        assertFalse(SourceCards.buttonBar("7 | 8 | 9 | ×"))
        assertFalse(SourceCards.buttonBar("武汉天地火锅排行榜 | 第 1 名"))
        assertFalse(SourceCards.buttonBar("人均 ¥85"))
        assertFalse(SourceCards.buttonBar("周一 晴，北风"))
        // 英文里全是短词的句子不算
        assertFalse(SourceCards.buttonBar("How to get to the zoo"))
        assertFalse(SourceCards.buttonBar("Back Home More"))
    }

    /** 回答里原样说到的那一行照旧算数,哪怕它是几个短词:那正是从这个 App 来的信息。 */
    @Test
    fun shortWordsTheAnswerQuotesStillCount() {
        val cards = SourceCards.of(listOf(
            app(1, maps, "当前 App:$maps\n返回 搜索 更多\n星巴克 光谷店"),
            ended("最近的一家是星巴克光谷店，步行 5 分钟。"),
        ))
        assertEquals("星巴克 光谷店", cards[0].seen)
    }

    @Test
    fun onlyFinishedQuietRunsGetACard() {
        val seen = app(1, weather, "北京 明天 晴 最高 3 度")
        assertTrue(SourceCards.of(listOf(seen)).isEmpty())
        assertTrue(SourceCards.of(listOf(seen, ended(outcome = "failed"))).isEmpty())
        assertTrue(SourceCards.of(listOf(seen, ended(outcome = "cancelled"))).isEmpty())
        assertEquals(1, SourceCards.of(listOf(seen, ended(outcome = "unverified"))).size)
        val sent = RunEvent.Activity(50, 4, "act", "phone_tap", weather, outward = true)
        assertTrue(SourceCards.of(listOf(seen, sent, ended())).isEmpty())
        val paid = RunEvent.Approval(60, 5, "model", "phone_tap", "pay", "付款", "high", payment = true, decision = "allowed")
        assertTrue(SourceCards.of(listOf(seen, paid, ended())).isEmpty())
    }

    @Test
    fun chatAndWebOnlyRunsGetNoCard() {
        assertTrue(SourceCards.of(listOf(ended("你好，我是晃儿。"))).isEmpty())
        assertTrue(SourceCards.of(listOf(page(1, "https://weather.example.com/beijing", "北京 明天 晴"), ended())).isEmpty())
    }

    @Test
    fun runsWithContentCardsGetNoSourceCard() {
        val bili = ContentCards.BILIBILI
        val events = listOf(
            app(1, bili, "视频，【全网最全】DeepSeek Harness超详细教程！50分钟吃透DSH，370.4万次播放"),
            ended("- **【全网最全】DeepSeek Harness超详细教程！50分钟吃透DSH** —— 370.4万播放"),
        )
        assertEquals(1, ContentCards.of(events).size)
        assertTrue(SourceCards.of(events).isEmpty())
    }
}
