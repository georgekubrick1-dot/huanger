package ai.xianhuang.agent.core.record

import ai.xianhuang.agent.core.observation.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回答末尾的内容卡:取自正式服两题(小红书 + B 站学习资料、豆瓣 + 小红书读书笔记)的回答和读屏,截短改写。 */
class ContentCardsTest {
    private fun app(id: Int, pkg: String, text: String) = RunEvent.Observed(id.toLong(), id, text, id, place = Place.app(pkg))
    private fun page(id: Int, url: String, text: String, title: String? = null) =
        RunEvent.Observed(id.toLong(), id, text, id, place = Place.page(url), title = title)
    private fun ended(answer: String, outcome: String = "succeeded") = RunEvent.TaskEnded(100, outcome, answer)

    private val bili = "tv.danmaku.bili"
    private val xhs = "com.xingin.xhs"

    private val biliAnswer = """
        ## B 站：同主题播放最高的讲解视频

        - **它是什么**：harness 是把大模型接上工具的外壳。
        - **【全网最全】DeepSeek Harness超详细教程！50分钟吃透DSH** —— up主 Git源宝，370.4万播放，合集《AI教程》第 1/49 集
        - **配套短补充**：《【拒绝废话】用DSH必须下载的八个插件》107.8万播放
    """.trimIndent()

    private val biliRun = listOf(
        app(1, xhs, "当前 App:com.xingin.xhs\nDSH 看懂这篇就够了"),
        app(2, bili, "视频，【全网最全】DeepSeek Harness超详细教程！50分钟吃透DSH，up主Git源宝，370.4万次播放\n视频，【拒绝废话】用DSH必须下载的八个插件，107.8万次播放"),
        app(3, bili, "【全网最全】DeepSeek Harness超详细教程！50分钟吃透DSH，让SuperAgent给你干活！\n370.4万\nBV1REx46NEc4  rDeepSeek Harness超详细教程"),
    )

    @Test
    fun videoPickedInBilibiliOpensTheVideo() {
        val cards = ContentCards.of(biliRun + ended(biliAnswer))
        assertEquals(listOf("【全网最全】DeepSeek Harness超详细教程！50分钟吃透DSH", "【拒绝废话】用DSH必须下载的八个插件"), cards.map { it.title })
        val top = cards[0]
        assertEquals(bili, top.pkg)
        assertEquals("bilibili://video/BV1REx46NEc4", top.appUrl)
        assertEquals("https://www.bilibili.com/video/BV1REx46NEc4", top.webUrl)
        assertTrue(top.meta!!.startsWith("up主 Git源宝，370.4万播放"))
        // 只在搜索列表里见过、没进详情页的那条没有视频号:只拉起 B 站
        assertNull(cards[1].appUrl)
        assertEquals(bili, cards[1].pkg)
    }

    @Test
    fun headingsAndNumbersAreNotContent() {
        val names = ContentCards.candidates("**小结**：8.6 分\n- 评分：**8.6 分**\n- 评价人数：**18186 人评价**").map { it.name }
        val cards = ContentCards.of(listOf(app(1, xhs, "小结 8.6 分 18186 人评价"), ended("- 评分：**8.6 分**\n- **18186 人评价**")))
        assertEquals(listOf("8.6 分", "18186 人评价"), names)
        assertTrue(cards.isEmpty())
    }

    @Test
    fun notesPickedInXiaohongshuPreferTheAppOverTheWebPage() {
        val answer = """
            《埃隆·马斯克传》（沃尔特·艾萨克森著）
            1. **《读〈马斯克传〉｜他天生就看不懂人情世故》**— 开卷读书，10-17，赞 23 / 藏 13
            2. **《📖读马斯克传：看一套自洽的行动逻辑》**— 开卷读书，10-13，赞 5
        """.trimIndent()
        val run = listOf(
            page(1, "https://book.douban.com/subject/36518892/", "埃隆·马斯克传 8.6", title = "埃隆·马斯克传 (豆瓣)"),
            page(2, "https://www.xiaohongshu.com/search_result?keyword=x", "读《马斯克传》｜他天生就看不懂人情世故"),
            app(3, xhs, "读《马斯克传》｜他天生就看不懂人情世故 读完书中童年这段\n📖读马斯克传：看一套自洽的行动逻辑 很多人读"),
            ended(answer),
        )
        val cards = ContentCards.of(run)
        assertEquals(listOf("埃隆·马斯克传", "读〈马斯克传〉｜他天生就看不懂人情世故", "📖读马斯克传：看一套自洽的行动逻辑"), cards.map { it.title })
        assertEquals("埃隆·马斯克传", cards[0].title)
        assertNull(cards[0].pkg)
        assertEquals("book.douban.com", cards[0].host)
        assertEquals("https://book.douban.com/subject/36518892/", cards[0].webUrl)
        assertEquals(xhs, cards[1].pkg)
        assertNull(cards[1].webUrl)
        assertEquals("开卷读书，10-17，赞 23 / 藏 13", cards[1].meta)
    }

    @Test
    fun onlyNamesActuallySeenBecomeCards() {
        val cards = ContentCards.of(listOf(app(1, xhs, "别的笔记标题"), ended("推荐 **一本没在屏幕上出现过的好书名字**")))
        assertTrue(cards.isEmpty())
    }

    @Test
    fun noCardsForUnfinishedOrOutwardRuns() {
        val base = biliRun
        for (outcome in listOf("failed", "cancelled", "error")) assertTrue(outcome, ContentCards.of(base + ended(biliAnswer, outcome = outcome)).isEmpty())
        // 回答交出去了、只是有几处没核实上(界面上也是办完了):照出
        assertEquals(2, ContentCards.of(base + ended(biliAnswer, outcome = "unverified")).size)
        val sent = RunEvent.Activity(50, 4, "act", "phone_tap", bili, outward = true)
        assertTrue(ContentCards.of(base + sent + ended(biliAnswer)).isEmpty())
        val paid = RunEvent.Approval(60, 5, "model", "phone_tap", "pay", "付款", "high", payment = true, decision = "allowed")
        assertTrue(ContentCards.of(base + paid + ended(biliAnswer)).isEmpty())
        assertTrue(ContentCards.of(base).isEmpty())
    }

    @Test
    fun atMostThreeCards() {
        val names = (1..5).map { "第${it}条很长的笔记标题内容" }
        val run = listOf(app(1, xhs, names.joinToString("\n")), ended(names.joinToString("\n") { "- **$it**" }))
        assertEquals(ContentCards.MAX, ContentCards.of(run).size)
    }

    // ── 出处选择:它自己的详情页优先(取最后一个)、搜索结果页不算、再认 App、最后别的网页 ──

    private val bookAnswer = "《埃隆·马斯克传》（中信版）8.6 分"
    private val searchPage = page(1, "https://search.douban.com/book/subject_search?search_text=x", "埃隆·马斯克传 中信出版社", title = "埃隆·马斯克传 - 读书 - 豆瓣搜索")
    private val otherEdition = page(2, "https://book.douban.com/subject/36536462/", "埃隆·马斯克传 台版", title = "埃隆·马斯克传 (豆瓣)")
    private val detailPage = page(3, "https://book.douban.com/subject/36518892/", "埃隆·马斯克传 8.6", title = "埃隆·马斯克传 (豆瓣)")
    private val noteInApp = app(4, xhs, "读书笔记｜埃隆·马斯克传 值得一读")

    private fun only(run: List<RunEvent>): ContentCard = ContentCards.of(run).single()

    @Test
    fun ownDetailPageWinsOverSearchPageAndApp() {
        // 先搜、点进台版、再点进简体版,App 里也见过这个名字:落在最后读的那个详情页
        val card = only(listOf(searchPage, otherEdition, detailPage, noteInApp, ended(bookAnswer)))
        assertNull(card.pkg)
        assertEquals("book.douban.com", card.host)
        assertEquals("https://book.douban.com/subject/36518892/", card.webUrl)
        assertNull(card.appUrl)
    }

    @Test
    fun searchPageReadAfterTheDetailPageStillLoses() {
        val later = searchPage.copy(atMs = 9, step = 9, id = 9)
        assertEquals("https://book.douban.com/subject/36518892/", only(listOf(detailPage, later, ended(bookAnswer))).webUrl)
    }

    @Test
    fun searchPageIsNotTheContentsOwnPage() {
        // 标题里有名字的只有搜索结果页:不当详情页,App 里见过就认 App
        val card = only(listOf(searchPage, noteInApp, ended(bookAnswer)))
        assertEquals(xhs, card.pkg)
        assertNull(card.webUrl)
        // 标题没写「搜索」的搜索页按网址认(/search?q=…)
        val google = page(1, "https://www.google.com/search?q=x", "埃隆·马斯克传", title = "埃隆·马斯克传 - Google Search")
        assertEquals(xhs, only(listOf(google, noteInApp, ended(bookAnswer))).pkg)
        // 没有别处可认时,搜索结果页也算读到它的地方
        assertEquals("search.douban.com", only(listOf(searchPage, ended(bookAnswer))).host)
    }

    @Test
    fun searchInsideAWordIsNotASearchPage() {
        val page = page(1, "https://www.elastic.co/guide/elasticsearch/intro.html", "Elasticsearch 权威指南", title = "Elasticsearch 权威指南")
        val card = only(listOf(page, app(2, xhs, "Elasticsearch 权威指南 读后感"), ended("推荐《Elasticsearch 权威指南》")))
        assertEquals("www.elastic.co", card.host)
    }

    @Test
    fun sameSourceTakesTheLastRead() {
        val name = "一条很长很长的笔记标题"
        // App:先在小红书列表里见到、又在 B 站见到、最后回小红书点进去 → 认先见到的小红书,取它最后读的那一屏
        val apps = listOf(app(1, xhs, "$name 列表"), app(2, bili, "$name\nBV1REx46NEc4"), app(3, xhs, "$name 正文"), ended("**$name**"))
        val inApp = only(apps)
        assertEquals(xhs, inApp.pkg)
        assertNull(inApp.appUrl)
        // 网页(标题都没写这个名字):同一个域名里取最后读的那一页
        val pages = listOf(
            page(1, "https://a.example.com/list", name), page(2, "https://b.example.com/x", name), page(3, "https://a.example.com/detail/1", name),
            ended("**$name**"),
        )
        assertEquals("https://a.example.com/detail/1", only(pages).webUrl)
    }

    @Test
    fun onlyHttpPagesCount() {
        val name = "一条很长很长的笔记标题"
        val local = page(1, "file:///sdcard/Download/x.html", name, title = name)
        assertTrue(ContentCards.of(listOf(local, ended("**$name**"))).isEmpty())
        assertEquals(xhs, only(listOf(local, app(2, xhs, name), ended("**$name**"))).pkg)
    }

    // ── B 站视频号:只认详情页上紧跟在名字后面的那个 ──

    @Test
    fun videoIdBelongsToTheTitleAboveIt() {
        val main = "主视频的标题足够长"
        val related = "相关推荐里的另一条视频"
        // 详情页:标题、几行数字、以视频号开头的简介,再往下是相关推荐
        val detail = app(2, bili, "$main\n370.4万\n6502\n2026年11月1日\nBV1REx46NEc4 简介\n点赞\n视频，$related，88.8万次播放")
        // 回答里先说相关推荐那条:它不能拿走主视频的视频号
        val cards = ContentCards.of(listOf(detail, ended("- **$related** 88.8万播放\n- **$main** 370.4万播放")))
        assertEquals(listOf(related, main), cards.map { it.title })
        assertNull(cards[0].appUrl)
        assertNull(cards[0].webUrl)
        assertEquals("bilibili://video/BV1REx46NEc4", cards[1].appUrl)
    }

    @Test
    fun strayVideoIdFarFromTheNameIsNotUsed() {
        val name = "热搜里的一条视频标题"
        // 搜索页:热搜列表里有这个名字,隔了很多行的搜索历史里碰巧有个视频号
        val searchScreen = app(1, bili, (listOf(name) + (1..20).map { "热搜第 $it 条" } + "BV0000000000").joinToString("\n"))
        val card = only(listOf(searchScreen, ended("**$name**")))
        assertEquals(bili, card.pkg)
        assertNull(card.appUrl)
    }

    // ── 说明(meta):名字后面那段,到下一个书名为止,最长 60 字 ──

    @Test
    fun metaStopsAtTheNextTitleOnTheSameLine() {
        val run = listOf(app(1, xhs, "甲书的名字\n乙书的名字"), ended("配套：《甲书的名字》107.8万播放、《乙书的名字》88.8万播放，都值得看"))
        val cards = ContentCards.of(run)
        assertEquals(listOf("107.8万播放", "88.8万播放，都值得看"), cards.map { it.meta })
    }

    @Test
    fun longMetaIsCutAndMissingMetaIsNull() {
        val name = "一条很长很长的笔记标题"
        fun meta(rest: String) = only(listOf(app(1, xhs, name), ended("- **$name**$rest"))).meta
        assertNull(meta(""))
        assertNull(meta(" —— "))
        val sixty = "说".repeat(60)
        assertEquals(sixty, meta(" —— $sixty"))
        assertEquals(sixty + "…", meta(" —— $sixty，后面还有很多字"))
        // 截断处正好是一个表情:整个去掉,不留半个
        assertEquals("说".repeat(59) + "…", meta(" —— ${"说".repeat(59)}📖后面还有很多字"))
        // Markdown 记号不带进说明
        assertEquals("作者甲，赞 23", meta(" — **作者甲**，赞 23"))
        // 整段只是一对括号的去掉括号;括号只是其中一段的原样留着
        assertEquals("作者甲著，简体版", meta("（作者甲著，简体版）"))
        assertEquals("（简体版）8.6 分", meta("（简体版）8.6 分"))
        assertEquals("（上）和（下）", meta("（上）和（下）"))
    }

    // ── 0.7.3.5 真机回归 F-02(荣耀):路线类回答「从武汉站到黄鹤楼的公交地铁路线…」下面的地点卡,
    //    一张第二行只有一个「；」,一张是半句话「下车，左侧车门下车比较方便，再步行约…」。不是说明的不当说明,卡片只留名字 ──

    private val baiduMap = "com.baidu.BaiduMap"
    private val start = "武汉站东广场站 A 口"
    private val stop = "司门口黄鹤楼站 A 口"
    private val routeScreen = app(1, baiduMap, "武汉站东广场站A口\n地铁4号线 柏林方向 6站\n司门口黄鹤楼站A口\n步行650米")

    @Test
    fun routeAnswerPlacesGetNoPunctuationOrHalfSentenceSubtitle() {
        val answer = """
            最快的一条大约 52 分钟，换乘 1 次：
            - 出武汉站后步行到 **$start**；
            - 坐地铁 4 号线到复兴路站换 5 号线，在 **$stop** 下车，左侧车门下车比较方便，再步行约 650 米到黄鹤楼。
            - 我只看了路线，没有点导航，也没有叫车。
        """.trimIndent()
        val cards = ContentCards.of(listOf(routeScreen, ended(answer)))
        // 卡还出(名字是在百度地图里原样读到的),只是没有第二行
        assertEquals(listOf(start, stop), cards.map { it.title })
        assertEquals(listOf(baiduMap, baiduMap), cards.map { it.pkg })
        assertEquals(listOf<String?>(null, null), cards.map { it.meta })
    }

    private fun placeMeta(line: String) = only(listOf(routeScreen, ended(line))).meta

    @Test
    fun punctuationOnlySubtitleIsDropped() {
        // 报告里的原样:名字后面只有一个分号
        assertNull(placeMeta("- 起点：**$start**；"))
        assertNull(placeMeta("- **$start**；"))
        assertNull(placeMeta("- **$start**。"))
        assertNull(placeMeta("- **$start** ——"))
        // 句读后面是另一句,不是这个地点的说明
        assertNull(placeMeta("- **$start**；再坐 4 号线到复兴路站"))
        assertNull(placeMeta("- **$start**、**$stop** 都在 4 号线上"))
        // 说明末尾的分号不带进去
        assertEquals("地铁 4 号线", placeMeta("- **$start** —— 地铁 4 号线；"))
    }

    @Test
    fun restOfTheSentenceIsNotASubtitle() {
        // 报告里的原样:「下车，左侧车门下车比较方便，再步行约…」
        assertNull(placeMeta("- 在 **$stop** 下车，左侧车门下车比较方便，再步行约 650 米到黄鹤楼。"))
        // 名字在行首、在逗号后面也一样:加粗的名字后面直接一句接一句
        assertNull(placeMeta("- **$stop** 下车，左侧车门下车比较方便，再步行约 650 米到黄鹤楼。"))
        assertNull(placeMeta("- 坐 5 号线 3 站，**$stop** 下车，左侧车门下车比较方便"))
        // 名字前面紧挨着正文:后面用逗号接着说的也是这句话
        assertNull(placeMeta("- 步行到 **$start**，再坐 4 号线"))
        assertNull(placeMeta("我读了《$stop》，感觉不错"))
    }

    @Test
    fun realDescriptionsAfterAPlaceStillShow() {
        // 上一轮搜地点的卡第二行「5号线」这类照旧
        assertEquals("5号线", placeMeta("- **$stop** 5号线"))
        assertEquals("地铁 5 号线", placeMeta("- **$stop**（地铁 5 号线）"))
        assertEquals("5 号线，出站步行约 650 米", placeMeta("- **$stop** —— 5 号线，出站步行约 650 米"))
        assertEquals("5 号线，A 口出", placeMeta("1. **$stop**，5 号线，A 口出"))
        assertEquals("终点｜5 号线", placeMeta("- **$stop**｜终点｜5 号线"))
        // 嵌在句子里、后面明说了的:破折号后面整段,括号只取括号里
        assertEquals("5 号线", placeMeta("- 在 **$stop**（5 号线）下车，左侧车门下车比较方便"))
        assertEquals("5 号线换乘站", placeMeta("- 终点是 **$stop** —— 5 号线换乘站"))
    }
}
