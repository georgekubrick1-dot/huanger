package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.MyShare
import ai.xianhuang.agent.account.PioneerLevel
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.lushu.PendingShare
import ai.xianhuang.agent.lushu.LushuShareFlow
import ai.xianhuang.agent.ui.biz.MedalArt
import ai.xianhuang.agent.ui.biz.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LushuCopyTest {
    @get:Rule val texts = ChineseTexts()

    private fun share(id: String, at: Long, status: String = "pending", task: String = "", pkg: String = "", role: String? = null) =
        MyShare(id = id, at = at, status = status, task = task, packageName = pkg, role = role)

    private val items = listOf(
        share("a", 1, status = "shared", task = "点外卖", pkg = "com.meituan", role = "pioneer"),
        share("b", 3, status = "withdrawn", task = "打车回家", pkg = "com.didi"),
        share("c", 2, task = "打车去公司", pkg = "com.didi", role = "contributor"),
        share("d", 4, task = "订酒店", pkg = "com.ctrip", role = "contributor"),
    )

    @Test fun allSkipsWithdrawnNewestFirst() {
        assertEquals(listOf("d", "c", "a"), LushuCopy.mineRows(items, MineFilter.All, null).map { it.id })
    }

    @Test fun pendingAndShared() {
        assertEquals(listOf("d", "c"), LushuCopy.mineRows(items, MineFilter.Pending, null).map { it.id })
        assertEquals(listOf("a"), LushuCopy.mineRows(items, MineFilter.Published, null).map { it.id })
    }

    @Test fun appFilter() {
        assertEquals(listOf("a"), LushuCopy.mineRows(items, MineFilter.All, "com.meituan").map { it.id })
    }

    @Test fun validAndBadgeA11y() {
        // 徽章卡读屏:名字 + 「查看勋章详情」,名字里的换行并成空格
        assertEquals("开路人 L3，查看勋章详情", LushuCopy.badgeA11y("开路人 L3"))
        assertEquals("开路人 · 分享办成 2 次，查看勋章详情", LushuCopy.badgeA11y("开路人 · 分享办成\n2 次"))
        assertEquals("LUSHU_PIONEER", MedalArt.LUSHU_PIONEER)
        assertEquals(3, LushuCopy.valid(items))
    }

    @Test fun appsDedupByPackage() {
        assertEquals(listOf("com.meituan", "com.didi", "com.ctrip"), LushuCopy.apps(items).map { it.first })
    }

    @Test fun pendingHiddenByApp() {
        val p = listOf(PendingShare("c1", "r1", null, "打车去机场", 1), PendingShare("c2", "r2", null, "查天气", 2))
        assertEquals(listOf("r1", "r2"), LushuCopy.pendingRows(p, MineFilter.All, null).map { it.runId })
        assertEquals(emptyList<String>(), LushuCopy.pendingRows(p, MineFilter.All, "com.didi").map { it.runId })
    }

    /** 开路人勋章图复用设计稿 L1–L10(feat/0712-medal-l8-10):0 级是 1 级灰图,超过 10 级按 10 级,每一级亮图灰图都在包里。 */
    @Test fun medalArtUsesDesignLevelsOnly() {
        val assets = java.io.File("src/main/assets")
        (0..11).forEach { n ->
            val m = LushuCardCopy.lineMedal(MedalArt.LUSHU_PIONEER, "开路人", null, PioneerLevel(level = n), "")
            assertEquals(MedalArt.artLevel(n), m.artLevel)
            assertEquals(n >= 1, m.lit)
            assertTrue(java.io.File(assets, MedalArt.path(MedalArt.LUSHU_PIONEER, m.artLevel, m.lit)!!).isFile)
        }
        assertEquals(10, MedalArt.artLevel(12))
    }

    /**
     * 0.7.2 新门槛(契约 I-3):开路人 1,4,10,25,60,120,220,380,620,1000。
     * 等级、进度读会员成长线;下面一行是分享办成的次数,不再写「开路 N 本」。
     */
    @Test fun lineMedalUsesNewThresholds() {
        val pTh = listOf(1, 4, 10, 25, 60, 120, 220, 380, 620, 1000)
        val p = LushuCardCopy.lineMedal(MedalArt.LUSHU_PIONEER, "开路人", TrackInfo("LUSHU_PIONEER", "开路人", 6, 2, "L2", 4, thresholds = pTh), null, "分享办成 6 次")
        assertEquals(listOf("开路人 L2", "分享办成 6 次", null, "距 L3 还差 4 分"), listOf(p.title, p.count, p.progress, p.gap))
        assertEquals(2f / 6f, p.fraction!!, 0.001f)
        assertEquals(2 to true, p.artLevel to p.lit)
        // 清零后的老用户:0 级、未解锁、灰图,距 L1 还差 1 分
        val zero = LushuCardCopy.lineMedal(MedalArt.LUSHU_PIONEER, "开路人", TrackInfo("LUSHU_PIONEER", "开路人", 0, 0, "L0", 1, thresholds = pTh), null, "分享办成 0 次")
        assertEquals(listOf("开路人 · 未解锁", "距 L1 还差 1 分"), listOf(zero.title, zero.gap))
        assertEquals(0f, zero.fraction!!, 0f)
        assertEquals(1 to false, zero.artLevel to zero.lit)
        // 到顶
        val top = LushuCardCopy.lineMedal(MedalArt.LUSHU_PIONEER, "开路人", TrackInfo("LUSHU_PIONEER", "开路人", 1100, 10, "L10", null, thresholds = pTh), null, "")
        assertEquals(listOf("开路人 L10", "已达到最高等级"), listOf(top.title, top.gap))
        assertEquals(1f, top.fraction!!, 0f)
        assertEquals(10 to true, top.artLevel to top.lit)
        // 成长线没取到:用 me/cards 的 lines
        val line = LushuCardCopy.lineMedal(MedalArt.LUSHU_PIONEER, "开路人", null,
            PioneerLevel(level = 1, points = 2.0, next = kotlinx.serialization.json.JsonPrimitive(4)), "分享办成 2 次")
        assertEquals(listOf("开路人 L1", "距 L2 还差 2 分"), listOf(line.title, line.gap))
        assertEquals(0.5f, line.fraction!!, 0.001f)
        // 都没有:未解锁,不编进度
        val none = LushuCardCopy.lineMedal(MedalArt.LUSHU_PIONEER, "开路人", null, null, "分享办成 0 次")
        assertEquals(listOf("开路人 · 未解锁", null), listOf(none.title, none.gap))
        listOf(p, zero, top, line, none).forEach { c ->
            listOfNotNull(c.title, c.count, c.progress, c.gap).forEach { assertTrue(it, !Regex("本|返点|贡献").containsMatchIn(it)) }
        }
    }

    @Test fun slotPlaceholdersHidden() {
        assertEquals("给 ___ 发消息", LushuShareFlow.slotted("给 {1} 发消息"))
        assertEquals("关广告", LushuShareFlow.slotted("关广告"))
    }

    /** 0.7.0.2 路书组回归:服务端已遮好的 ▢(U+25A2)在多数系统字体里没有字形,真机上画成孤零零的方块,界面一律换成 ___。 */
    @Test fun maskCharIsNeverShownToTheUser() {
        assertEquals("用天气App添加城市___,加好后看看明天会不会下雨", LushuShareFlow.slotted("用天气App添加城市▢,加好后看看明天会不会下雨"))
        assertEquals("输入___", LushuShareFlow.slotted("输入▢"))
        assertEquals("______", LushuShareFlow.slotted("{2}▢"))
        // 数据里的遮盖符不变:服务端、草稿、上传都还是 ▢,界面只在显示时换
        assertEquals("\u25A2", LushuShareFlow.MASK_DATA)
    }

    /**
     * 0.7.3.4 荣耀、小米回归:广场卡片、卡片详情、「用这个」后对话里的卡片气泡、我的路书两组列表直接画了卡片的标题,
     * 「闲鱼搜二手 ▢ 看三个报价」里的 ▢ 成了方块。卡片这一套界面的字一律经 [LushuCardCopy.shown]。
     */
    @Test fun cardTextsShowTheMaskAsUnderscores() {
        assertEquals("闲鱼搜二手 ___ 看三个报价", LushuCardCopy.shown("闲鱼搜二手 ▢ 看三个报价"))
        assertEquals("搜 ___ 的报价", LushuCardCopy.shown("搜 {1} 的报价"))
        assertEquals("查看手机内核版本号", LushuCardCopy.shown("查看手机内核版本号"))
        val asks = listOf(
            ai.xianhuang.agent.core.lushu.CardAsk(key = "item", label = "商品名称 ▢"),
            ai.xianhuang.agent.core.lushu.CardAsk(key = "addr", label = "送到 ▢", source = "context"),
        )
        assertEquals(listOf("商品名称 ___"), LushuCardCopy.asked(asks))
        assertEquals(listOf("送到 ___"), LushuCardCopy.fromPhone(asks))
        // 只改显示:卡片数据里的字原样留着(交给晃儿的目标、上传的内容都读数据)
        assertEquals("商品名称 ▢", asks[0].label)
    }

    /** 卡片界面里不许再直接画标题、步骤目标:漏一处,真机上就又是一个方块。 */
    @Test fun cardUiNeverDrawsRawCardText() {
        val src = java.io.File("src/main/java/ai/xianhuang/agent/ui/LushuCardsUi.kt").readText()
        assertEquals("标题都经 shown()", emptyList<String>(), Regex("""Text\(card\.title""").findAll(src).map { it.value }.toList())
        assertEquals("步骤目标都经 shown()", emptyList<String>(), Regex("""append\(s\.goal\)""").findAll(src).map { it.value }.toList())
        // 广场卡、详情、对话气泡、我的路书两组:五处标题
        assertEquals(5, Regex("""Text\(LushuCardCopy\.shown\(card\.title\)""").findAll(src).count())
        assertTrue("append(LushuCardCopy.shown(s.goal))" in src)
    }

    /** 所有语言的路书文案里都不再写 ▢:自动分享确认框、预览里的「___ 是你输入的内容」说明跟界面显示一致。 */
    @Test fun lushuStringsDoNotUseTheMaskGlyph() {
        val res = java.io.File("src/main/res")
        val files = res.listFiles { f -> f.name.startsWith("values") }.orEmpty().map { java.io.File(it, "strings_lushu.xml") }.filter { it.exists() }
        assertTrue("没找到路书文案文件", files.size >= 10)
        for (f in files) assertTrue("${f.path} 还含有 ▢", !f.readText().contains(LushuShareFlow.MASK_DATA))
        val zh = java.io.File(res, "values-zh/strings_lushu.xml").readText()
        assertTrue(zh.contains("你输入的内容用 ___ 代替"))
    }

    /** 0.6.15:详情「录制手机」一行;未知品牌写「未知品牌」;老服务端没品牌不显示。品牌选项带本数。 */
    @Test fun deviceLineAndBrandChip() {
        assertEquals("荣耀 · AGI-AN00 · Android 14", PlazaCopy.device("honor", "AGI-AN00", "14 (SDK 34)"))
        assertEquals("未知品牌", PlazaCopy.device("unknown", null, null))
        assertEquals(null, PlazaCopy.device(null, "X", "14"))
        assertEquals("荣耀 3", PlazaCopy.brandChip(ai.xianhuang.agent.account.PlazaBrand("honor", "荣耀", 3)))
        assertEquals("魅族", PlazaCopy.brandChip(ai.xianhuang.agent.account.PlazaBrand("meizu", "", 0)))
    }

    @Test fun contributionPioneerCopyHasNoRebateWording() {
        val data = ai.xianhuang.agent.account.MyLushu(items, ai.xianhuang.agent.account.MyLushuSummary(pioneer = 3, helped = 10))
        assertEquals("开路", LushuCopy.label(Contribution.Pioneer))
        assertEquals("我开路的路书 · 共 3 本", LushuCopy.listTitle(Contribution.Pioneer, data))
        assertEquals("还没有开路的路书。第一个走通、分享成路书，你就是开路人", LushuCopy.empty(Contribution.Pioneer))
        assertEquals("你第一个走通的路书，计开路人积分。", LushuCopy.note(Contribution.Pioneer))
    }

    // 0.7.1:冷启动后第一次进路书页 —— 缓存没读到之前画骨架,不画会被换掉的「开路人勋章」
    @Test fun badgesWaitForBothSourcesBeforeDrawingText() {
        val t = listOf(TrackInfo("LUSHU_PIONEER", "开路人", 0, 0, "L0", 1))
        val mine = ai.xianhuang.agent.account.MyLushu(emptyList())
        // 冷启动:我的路书还在读取 → 骨架
        assertTrue(LushuCopy.badgesPending(ai.xianhuang.agent.lushu.Load.Loading, LushuCopy.TrackLoad(t, true)))
        // 我的路书摆上了缓存,但成长线还没着落 → 仍是骨架(以前这里先画占位再跳成「· 未解锁」)
        assertTrue(LushuCopy.badgesPending(ai.xianhuang.agent.lushu.Load.Ready(mine), LushuCopy.TrackLoad(null, false)))
        // 两样都有 → 直接画最终文字
        assertFalse(LushuCopy.badgesPending(ai.xianhuang.agent.lushu.Load.Ready(mine), LushuCopy.TrackLoad(t, true)))
        assertEquals("开路人 · 未解锁", LushuCardCopy.lineMedal(MedalArt.LUSHU_PIONEER, "开路人", t.first(), null, "").title)
        // 成长线取失败也算有着落(退回路书接口的数据),不一直转骨架
        assertFalse(LushuCopy.badgesPending(ai.xianhuang.agent.lushu.Load.Ready(mine), LushuCopy.TrackLoad(null, true)))
        // 没登录 / 出错:不等成长线
        assertFalse(LushuCopy.badgesPending(ai.xianhuang.agent.lushu.Load.Error(null, signedOut = true), LushuCopy.TrackLoad(null, false)))
    }
}
