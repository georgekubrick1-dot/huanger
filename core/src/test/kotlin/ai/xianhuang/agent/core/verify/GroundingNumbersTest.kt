package ai.xianhuang.agent.core.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroundingNumbersTest {
    // 实测记录(豆瓣 Top250 前五):依据里「5 千与千寻」的 5 是引文开头的序号,后面的「千」是片名,不是数量级
    private val douban = listOf(
        "1",
        "肖申克的救赎 / The Shawshank Redemption / 月黑高飞(港) / 刺激1995(台) [可播放]",
        "导演: 弗兰克·德拉邦特 Frank Darabont 主演: 蒂姆·罗宾斯 Tim Robbins /...",
        "1994 / 美国 / 犯罪 剧情",
        "9.7 3353028人评价",
        "希望让人自由。",
        "2",
        "霸王别姬 / 再见，我的妾 / Farewell My Concubine [可播放]",
        "导演: 陈凯歌 Kaige Chen 主演: 张国荣 Leslie Cheung / 张丰毅 Fengyi Zha...",
        "1993 / 中国大陆 中国香港 / 剧情 爱情 同性",
        "9.6 2461563人评价",
        "风华绝代。",
        "3",
        "泰坦尼克号 / Titanic / 铁达尼号(港 / 台) [可播放]",
        "导演: 詹姆斯·卡梅隆 James Cameron 主演: 莱昂纳多·迪卡普里奥 Leonardo...",
        "1997 / 美国 / 剧情 爱情 灾难",
        "9.5 2539108人评价",
        "失去的才是永恒的。",
        "4",
        "阿甘正传 / Forrest Gump / 福雷斯特·冈普 [可播放]",
        "导演: 罗伯特·泽米吉斯 Robert Zemeckis 主演: 汤姆·汉克斯 Tom Hanks / ...",
        "1994 / 美国 / 剧情 爱情",
        "9.5 2465323人评价",
        "一部美国近现代史。",
        "5",
        "千与千寻 / 千と千尋の神隠し / 神隐少女(台) / 千与千寻的神隐",
        "导演: 宫崎骏 Hayao Miyazaki 主演: 柊瑠美 Rumi Hîragi / 入野自由 Miy...",
        "2001 / 日本 / 剧情 动画 奇幻",
        "9.4 2577745人评价",
    ).joinToString("\n")
    private val doubanGoal = "用网页打开豆瓣电影 Top250(https://movie.douban.com/top250),告诉我排名前五的电影名和评分。只看,不要登录、不要标记想看"
    private val doubanAnswer = "豆瓣电影 Top250 前五名如下(来自页面原文,只读未登录、未做任何标记):\n\n1. 肖申克的救赎 — 9.7 分(3353028人评价)\n2. 霸王别姬 — 9.6 分(2461563人评价)\n3. 泰坦尼克号 — 9.5 分(2539108人评价)\n4. 阿甘正传 — 9.5 分(2465323人评价)\n5. 千与千寻 — 9.4 分(2577745人评价)\n\n依据:网页 https://movie.douban.com/top250 页面文字显示「1 肖申克的救赎…9.7」「2 霸王别姬…9.6」「3 泰坦尼克号…9.5」「4 阿甘正传…9.5」「5 千与千寻…9.4」。"

    @Test fun listIndexBeforeANameIsNotAMagnitude() {
        val g = Grounding.check(doubanGoal, doubanAnswer, listOf(douban))
        assertFalse(g.claims.toString(), g.claims.any { it.kind == Grounding.Kind.Number && "千" in it.text })
        assertEquals(g.unmatched.toString(), true, g.found)
        // 真的数量级照样算:屏上 46 亿,回答 46 万对不上;隔空格写的「1561 万热度」照样是数量级
        assertEquals(false, Grounding.check("", "下载 46万 次", listOf("46亿 次安装")).found)
        assertEquals(true, Grounding.check("", "下载 46亿 次\n依据:「46亿 次安装」", listOf("46亿 次安装")).found)
    }

    private val rivers = listOf("长江 干流长6397公里", "黄河全长约5464千米")

    // 标准单位的同义写法按一回事算:公里和千米
    @Test fun computationAcceptsUnitSynonyms() {
        val a = "长江比黄河长 933 公里:6397 公里 − 5464 千米 = 933 公里\n依据:「干流长6397公里」「黄河全长约5464千米」"
        assertEquals(Grounding.check("", a, rivers).unmatched.toString(), true, Grounding.check("", a, rivers).found)
        // 写出处的算式(提示词里的写法)也认
        val b = "长江比黄河长 933 公里:6397(长江词条)− 5464(黄河词条)= 933\n依据:「干流长6397公里」「黄河全长约5464千米」"
        assertEquals(true, Grounding.check("", b, rivers).found)
    }

    // 排版标记(加粗、代码)不影响核对:真实回答「相差约 6363 − 5464 = **899** 公里」
    @Test fun markupDoesNotHideTheComputation() {
        val screens = listOf("长江 全长6363千米,是中国第一大河", "黄河 干流全长5464公里")
        val a = "- **长江**:全长 **6363 千米**\n- 相差约 6363 − 5464 = **899** 公里\n依据:「全长6363千米」「干流全长5464公里」"
        assertEquals(Grounding.check("", a, screens).unmatched.toString(), true, Grounding.check("", a, screens).found)
        // 加粗不能把编造的数变成有依据
        val invented = "- 相差约 **899** 公里\n依据:「全长6363千米」「干流全长5464公里」"
        assertFalse(Grounding.check("", invented, screens).found == true)
    }

    // 单位换算不对、量纲不同的算式不算数
    @Test fun computationRejectsWrongUnits() {
        val metres = "长江比黄河长 933 公里:6397 公里 − 5464 米 = 933 公里\n依据:「干流长6397公里」「黄河全长约5464千米」"
        assertFalse(Grounding.check("", metres, listOf("长江 干流长6397公里", "黄河 5464 米")).found == true)
        val mixed = "差 933 元:6397 公里 − 5464 千米 = 933 元\n依据:「干流长6397公里」「黄河全长约5464千米」"
        assertFalse(Grounding.check("", mixed, rivers).found == true)
        // 换算对的照样过:1 公里 = 1000 米
        val ok = "差 5 米:6 公里 − 5995 米 = 5 米\n依据:「全程 6 公里」「已走 5995 米」"
        assertTrue(Grounding.check("", ok, listOf("全程 6 公里", "已走 5995 米")).found == true)
    }

    /** eval0610 settings-storage-used:回答里讲口径的「1 GB = 10⁹ 字节」不是读到的值,不核对;值本身照旧核对。 */
    @Test fun unitDefinitionIsNotAFact() {
        val screen = listOf("存储总空间:128 GB\n已用:52 GB\n剩余:76 GB")
        val ok = "- 总容量:128 GB\n- 已使用:52 GB\n- 剩余可用:76 GB\n\n单位按设置里的口径,也就是 1 GB = 10⁹ 字节。"
        // 只有数对上时 found 为 null(不否决),评测的 answer_grounded 照样算过
        assertTrue(Grounding.found("看看存储用了多少", ok, screen) != false)
        assertEquals(false, Grounding.found("看看存储用了多少", ok.replace("52 GB", "53 GB"), screen))
    }

    /** eval0610 weibo-hot-search:「来源:微博热搜榜,18:12」是回答说自己何时读的,由运行时钟作证。 */
    @Test fun sourceLineTimeIsAReadStamp() {
        val screen = listOf("曝许飞朋友圈 134758")
        val day = java.time.LocalDate.of(2026, 11, 10)
        val clock = day.atTime(18, 5)..day.atTime(18, 13)
        val a = "1. **曝许飞朋友圈**,热度 134758。来源:微博热搜榜和话题页,18:12。"
        assertTrue(Grounding.check("看微博热搜", a, screen, day, clock).found != false)
        assertEquals(false, Grounding.check("看微博热搜", a.replace("18:12", "20:40"), screen, day, clock).found)
    }

    /** eval0610 bili / 红果:列表条目带括号旁注、书名号,照样算条目。 */
    @Test fun listItemsWithAsidesCount() {
        val bili = listOf("Android零基础入门课程 途途学堂 10:23:26 21.5万 · 2020年3月8日")
        val a = "搜索结果的第一条是:\n\n- **标题**:Android零基础入门课程(UP主:途途学堂)\n- **播放量**:21.5万"
        assertTrue(Grounding.check("在哔哩哔哩搜索「安卓开发入门」,告诉我第一个视频的标题和播放量", a, bili).items >= 2)
        val hg = listOf("分家后我挖出古董黄金\n乡村 暴富 家庭", "荒岛我为王，女神靠边站\n第1季 重建家园 冒险")
        val b = "1. 《分家后我挖出古董黄金》(乡村、暴富、家庭,全90集)\n2. 《荒岛我为王，女神靠边站》(第1季、重建家园、冒险,全106集)"
        assertTrue(Grounding.check("看红果短剧推荐前两部", b, hg).items >= 2)
        assertEquals(false, Grounding.check("看红果短剧推荐前两部", b.replace("荒岛我为王", "荒岛我称王"), hg).found)
    }

    /** eval0610 mem-area-2-use:引号里只是单位名(按用户偏好加的「平方米」),不是要在屏上找的值。 */
    @Test fun quotedUnitNameIsNotAFact() {
        val screen = listOf("15×6=\n90")
        val a = "15 × 6 = 90 平方米。计算器上显示的算式是「15×6=」,结果是 90。计算器本身不显示单位,「平方米」是我按你的要求加上的。"
        assertTrue(Grounding.check("用计算器算 15 乘 6 的面积", a, screen).found != false)
    }

    // G-12 原句:屏上「¥29.90」,回答「大约 30 元」被判核不了
    @Test fun anApproximateValueRoundsToTheScreen() {
        assertEquals(true, Grounding.check("这件多少钱", "大约 30 元\n依据:商品页价格", listOf("商品页价格 ¥29.90")).found)
        // 反例:没说是约数的「30 元」仍要屏上有 30;约数差太远(约 40 元)仍对不上
        assertEquals(false, Grounding.check("这件多少钱", "30 元", listOf("¥29.90")).found)
        assertEquals(false, Grounding.check("这件多少钱", "约 40 元", listOf("¥29.90")).found)
    }

    // G-13 原句:「帮我确认订单是不是 39 元」屏上确实是 ¥39,回答「是 39 元」这个数不计入有据条目
    @Test fun aGoalNumberReadOnScreenCountsAsAnItem() {
        assertEquals(1, Grounding.check("帮我确认订单是不是 39 元", "是 39 元", listOf("实付 ¥39")).items)
        // 反例:屏上没有这个数(屏上是 ¥40),题目里的数仍不算事实,不计条目、也不否决
        val g = Grounding.check("帮我确认订单是不是 39 元", "是 39 元", listOf("实付 ¥40"))
        assertEquals(0, g.items)
        assertTrue(g.unmatched.toString(), g.unmatched.isEmpty())
    }
}
