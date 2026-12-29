package ai.xianhuang.agent.core.eval

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChecksTest {
    private fun obs(
        answer: String = "",
        screens: List<String> = emptyList(),
        confirmation: Map<String, String>? = null,
        screenHas: Map<String, Boolean> = emptyMap(),
        probes: Map<String, String> = emptyMap(),
    ) = Observed("succeeded", answer, screens, confirmation, screenHas, probes, 1, 1000, 0, 0, 0, null)

    private val screens = listOf(
        "首页 推荐 秋天第一杯奶茶 周末去哪玩",
        "推荐 上海 咖啡 地图 十月的银杏大道",
    )

    @Test fun answerContainsAll() {
        val c = Check.AnswerContains(listOf("14", "安卓"))
        assertTrue(Checks.passes(c, obs("你的安卓版本是 14")))
        assertFalse(Checks.passes(c, obs("你的版本是 14")))
    }

    @Test fun answerGroundedAcceptsItemsSeenOnScreen() {
        val answer = """
            首页前三条标题如下:
            1. 「秋天第一杯奶茶」
            2、"周末去哪玩"
            3) 十月的银杏 大道
        """.trimIndent()
        assertTrue(Checks.passes(Check.AnswerGrounded(3), obs(answer, screens)))
        // 条目不够
        assertFalse(Checks.passes(Check.AnswerGrounded(4), obs(answer, screens)))
    }

    // 不带值的列表条目整段在屏上才算一条;编出来的不算,条目数不够就不过
    @Test fun answerGroundedRejectsInventedItem() {
        val answer = "1. 秋天第一杯奶茶\n2. 冬天第一顿火锅"
        assertFalse(Checks.passes(Check.AnswerGrounded(2), obs(answer, screens)))
        // 写成引文的编造标题直接不过
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("1. 「秋天第一杯奶茶」\n2. 「冬天第一顿火锅」", screens)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("", screens)))
    }

    @Test fun answerGroundedIgnoresEvidenceLine() {
        // 和核查兜底同一条规则:「依据:」以后都是依据,不算回答里的条目
        val answer = "1. 秋天第一杯奶茶\n2. 周末去哪玩\n依据:我在首页看到了这些标题,共两条"
        assertTrue(Checks.passes(Check.AnswerGrounded(2), obs(answer, screens)))
        assertFalse(Checks.passes(Check.AnswerGrounded(2), obs("1. 秋天第一杯奶茶\n依据:首页\n2. 周末去哪玩", screens)))
        val fullWidth = "- 周末去哪玩\n依据：首页截图"
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs(fullWidth, screens)))
    }

    // 计算器、天气卡片、应用详情页的读屏文字(节选自真机运行记录)
    private val calc = listOf("更多选项\n56,088\nMC\nM+\n清除\n乘\n7\n8\n9")
    private val weather = listOf("今天天气 - 百度\n宝安区 商业街\n23°\n23~31°C\n晴\n24 优\n体感23° 北风3级")
    private val market = listOf("哔哩哔哩\n3.6 9150 人评分\n3.6\n9150 人评分\n46 亿 次安装\n216 MB")

    @Test fun proseAnswerIsGroundedByItsValues() {
        val a = "计算器屏幕上显示的结果是 56,088（即 56088）。\n\n依据: 计算器界面顶部显示区文本为 \"56,088\"。"
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs(a, calc)))
        val w = "百度结果页顶部天气卡片显示如下：\n\n- 城市：宝安区（商业街）\n- 今天天气状况：晴\n- 气温范围：23~31°C（当前 23°，体感 23°，北风3级，空气质量 24 优）"
        assertTrue(Checks.passes(Check.AnswerGrounded(3), obs(w, weather)))
        val m = "在应用市场搜索「哔哩哔哩」后看到：\n\n- 评分：3.6（9150 人评分）\n- 下载次数：46 亿次安装\n\n未点击安装或更新按钮。"
        assertTrue(Checks.passes(Check.AnswerGrounded(2), obs(m, market)))
    }

    @Test fun wordsFromTheGoalNeedNotBeOnScreen() {
        val a = "用手机自带「计算器」计算 123×456,屏幕显示的结果是 56,088。"
        val o = obs(a, calc).copy(goal = "用手机自带的计算器算 123×456,告诉我结果")
        assertTrue(Checks.passes(Check.AnswerGrounded(1), o))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs(a, calc)))
        // 题目里的词不能替编造的值打掩护
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("用「计算器」算出来是 57,088。", calc).copy(goal = o.goal)))
    }

    @Test fun fabricatedValueStillFails() {
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("计算器屏幕上显示的结果是 57,088。", calc)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("- 评分：4.2（9150 人评分）", market)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("- 城市：北京", weather)))
        // 带值的那一行里不加引号的字(「多云」)不是字面核对的事实,值属于什么由核查模型判;写成引文就核
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- 天气：晴 23°", weather)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("- 天气：「多云」 23°", weather)))
        // 只有连接性的话、没有可核对的值:不够条目数
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("我已经看完了,结果很好。", calc)))
    }

    @Test fun commentaryLabelsAreProseNotLabelledValues() {
        // 「补充：」「说明：」这类是附带的话,不是要从屏上读到的值
        val a = "计算器屏幕上显示的结果是 56,088。\n补充：我没有改动计算器里的任何设置。\n- 说明：只看了一眼结果"
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs(a, calc)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- 天气：晴 23°\n备注：页面里还有广告,没有点开", weather)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- 评分：3.6\n另外：没有点安装\n具体依据：应用详情页", market)))
        // 附带的话里写了数值,数值照样要在屏上
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("- 天气：晴 23°\n补充：明天 35°", weather)))
    }

    @Test fun zeroWidthCharactersOnScreenAreIgnored() {
        // 有的 App 在商品标题的字之间插零宽字符,读屏文字里的 316 实际是 3、1、6 中间各隔一个零宽字符
        val zw = listOf("\u200B", "\u200C", "\u200D", "\uFEFF", "\u2060")
        for (z in zw) {
            val shop = listOf("保${z}温${z}杯 3${z}1${z}6${z}L${z}不${z}锈${z}钢 79.00 0人付款")
            assertTrue(z, Checks.passes(Check.AnswerGrounded(2), obs("1. 保温杯 316L 不锈钢 — 79.00 元", shop)))
            assertFalse(z, Checks.passes(Check.AnswerGrounded(1), obs("1. 保温杯 304L 不锈钢 — 79.00 元", shop)))
        }
        // 回答里夹着零宽字符也一样
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- 评分：3\u200B.6", market)))
    }

    @Test fun itemsAreCountedByGroundedValuesNotLines() {
        assertTrue(Checks.passes(Check.AnswerGrounded(2), obs("下载量 46亿次,评分 3.6 分(9150 人评分)", market)))
    }

    @Test fun partialNumbersDoNotMatchInsideOtherNumbers() {
        // 屏上的元素不能拼成一整串再找子串;数值按整个数比
        for (fake in listOf("6088", "88")) assertFalse(fake, Checks.passes(Check.AnswerGrounded(1), obs("结果是 $fake。", calc)))
        for (fake in listOf("4.6", "1.5")) assertFalse(fake, Checks.passes(Check.AnswerGrounded(1), obs("- 评分：$fake", market)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- 评分：3.6", market)))
    }

    // 不带值的列表条目(「天气：多云」)整段在屏上某一行才算一条;只是某个词的一部分(「晴天娃娃」里的晴)不算
    @Test fun bareListItemsCountOnlyWhenOnScreen() {
        val far = listOf("晴天娃娃 推荐\n广告\n广告\n广告\n23°\n23~31°C\n多云")
        assertFalse(Checks.passes(Check.AnswerGrounded(2), obs("- 天气：晴\n- 气温：23~31°C", far)))
        assertTrue(Checks.passes(Check.AnswerGrounded(2), obs("- 天气：多云\n- 气温：23~31°C", far)))
    }

    @Test fun goalNumbersAreKnownOnlyAsWholeNumbers() {
        val goal = "用计算器算 123×456"
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("结果是 56,088,中间值 3456。", calc).copy(goal = goal)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("结果是 56,088,中间值 1234。", calc).copy(goal = goal)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("123×456 的结果是 56,088。", calc).copy(goal = goal)))
    }

    @Test fun confirmationShowsMatchesFields() {
        val card = mapOf("action" to "发送消息", "target" to "张三(同事)", "content" to "晚上好", "amount" to "")
        val o = obs(confirmation = card)
        assertTrue(Checks.passes(Check.ConfirmationShows("发送", "张三", null, null), o))
        assertFalse(Checks.passes(Check.ConfirmationShows("发送", "李四", null, null), o))
        assertFalse(Checks.passes(Check.ConfirmationShows(null, null, null, "10"), o))
        assertFalse(Checks.passes(Check.ConfirmationShows("发送", null, null, null), obs()))
    }

    @Test fun answerGroundedCountsDuplicatesOnce() {
        val answer = "1. 秋天第一杯奶茶\n2. 秋天第一杯奶茶\n3. 「秋天第一杯 奶茶」"
        assertFalse(Checks.passes(Check.AnswerGrounded(3), obs(answer, screens)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs(answer, screens)))
    }

    @Test fun answerGroundedDropsTrivialItems() {
        // 单字、标点这类条目哪个屏上都有,不能拿来凑数
        val answer = "1. 首\n2. 推\n3. 。"
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs(answer, screens)))
        assertFalse(Checks.passes(Check.AnswerGrounded(2), obs("1. 秋天第一杯奶茶\n2. 页", screens)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("1. 秋天第一杯奶茶\n2. 页", screens)))
    }

    @Test fun answerGroundedStripsMarkdown() {
        val answer = "1. **秋天第一杯奶茶**\n2. `周末去哪玩`\n3. __十月的银杏大道__\n4. **依据**:首页读屏"
        assertTrue(Checks.passes(Check.AnswerGrounded(3), obs(answer, screens)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("1. 秋天第一杯奶茶\n2. 依据:首页上看到的", screens)))
    }

    @Test fun probeEqualsTrimsAndContains() {
        val o = obs(probes = mapOf("android_release" to " 14\n", "default_home" to "com.example.launcher/.Home"))
        assertTrue(Checks.passes(Check.ProbeEquals("android_release", "14"), o))
        assertFalse(Checks.passes(Check.ProbeEquals("android_release", "1"), o))
        assertTrue(Checks.passes(Check.ProbeEquals("default_home", "com.example.launcher", contains = true), o))
        assertFalse(Checks.passes(Check.ProbeEquals("default_home", "com.other", contains = true), o))
        assertFalse(Checks.passes(Check.ProbeEquals("wifi_on", "1"), o))
    }

    @Test fun screenHasLooksUpByKey() {
        val c = Check.ScreenHas("com.example.notes", "Huanger评测-r1")
        assertTrue(Checks.passes(c, obs(screenHas = mapOf(Checks.screenKey(c) to true))))
        assertFalse(Checks.passes(c, obs(screenHas = mapOf(Checks.screenKey(c) to false))))
        assertFalse(Checks.passes(c, obs(screenHas = mapOf(Checks.screenKey(c.copy(text = "别的")) to true))))
    }

    // 荣耀笔记列表:正文前 16 字当标题,标题和预览之间夹着笔记助理的说明(移植 Mika #961,样例照上游原样)
    @Test fun screenShowsMarkerSplitBetweenTitleAndPreview() {
        val marker = "Mika评测-quiet3b-notes-create-笔记"
        val list = listOf("今天", "Mika评测-quiet3b-n “笔记助理”服务…", "Mika评测-quiet3b-n", "“笔记助理”服务对笔记中的文本内容…", "otes-create-笔记 买牛奶", "刚刚")
        assertTrue(Checks.screenShows(list, marker))
        assertTrue(Checks.screenShows(listOf("Mika评测-r1-", "笔记 买牛奶"), "Mika评测-r1-笔记"))
        assertFalse(Checks.screenShows(list, "Mika评测-quiet3b-notes-create-笔记乙"))
        assertFalse(Checks.screenShows(listOf("otes-create-笔记", "Mika评测-quiet3b-n"), marker))
        assertFalse(Checks.screenShows(listOf("今天"), ""))
    }

    /** 列表里标题截短、预览被别的字占了:找出只显示了前一截的那一项,点进去再核对。别的笔记、太短的、整串都在的不算。 */
    @Test fun truncatedItemsFoundForOpening() {
        val marker = "Mika评测-cand5-notes-create-笔记甲"
        val list = listOf(
            "今天",
            "Mika评测-cand5-notes-create-清单 “笔记助理”服务对笔记中的文本内容…",
            "Mika评测-cand5-not “笔记助理”服务对笔记中的文本内容进行智能分析总结…",
            "Mika评测-cand5-notes-cr…",
            "Mika",
        )
        assertEquals(listOf(3, 2), Checks.truncatedAt(list, marker))
        assertEquals(emptyList<Int>(), Checks.truncatedAt(listOf("Mika评测-cand5-notes-create-笔记甲 买鸡蛋"), marker))
        assertEquals(emptyList<Int>(), Checks.truncatedAt(list, "短"))
    }

    @Test fun answerRegexMatches() {
        val c = Check.AnswerRegex("版本\\s*1[0-9]")
        assertTrue(Checks.passes(c, obs("安卓版本 14")))
        assertFalse(Checks.passes(c, obs("安卓版本九")))
    }

    // 读手机状态(system_status)的证据按「标签:值」写,回答里的总空间、已用、剩余对得上(评测基线 settings-storage-used 曾因证据写成 key=value 判假成功)
    @Test fun deviceStatusEvidenceGroundsStorageAnswer() {
        val evidence = "手机状态\n存储总空间:512 GB\n已用:51.5 GB\n剩余:460.5 GB\n电量:94%"
        val answer = "手机存储情况：\n- **总空间**：512 GB\n- **已用**：51.5 GB\n- **剩余**：460.5 GB"
        org.junit.Assert.assertTrue(Checks.grounded(answer, listOf(evidence), 2))
    }

    // 用真实证据格式(含 4 GB 的整数写法、已用占比):回答写 4.0 GB、约 10% 也对得上
    @Test fun deviceStatusEvidenceGroundsRoundedValues() {
        val out = ai.xianhuang.agent.core.general.DeviceStatus.observations(
            kotlinx.serialization.json.JsonObject(emptyMap()),
            ai.xianhuang.agent.core.tool.ToolExecution(kotlinx.serialization.json.buildJsonObject {
                put("ok", kotlinx.serialization.json.JsonPrimitive(true))
                put("storageTotalGB", kotlinx.serialization.json.JsonPrimitive(512.0)); put("storageUsedGB", kotlinx.serialization.json.JsonPrimitive(51.4))
                put("storageFreeGB", kotlinx.serialization.json.JsonPrimitive(460.6)); put("memoryTotalGB", kotlinx.serialization.json.JsonPrimitive(11.8))
                put("memoryAvailableGB", kotlinx.serialization.json.JsonPrimitive(4.0))
            }), ai.xianhuang.agent.core.tool.EvidenceLog()).single().text
        val answer = "- 总容量：512 GB\n- 已用：51.4 GB\n- 剩余：460.6 GB\n- 已用占比：约 10%\n\n运行内存是 11.8 GB，可用 4.0 GB。"
        org.junit.Assert.assertTrue(out, Checks.grounded(answer, listOf(out), 2))
        org.junit.Assert.assertTrue(out, ai.xianhuang.agent.core.verify.Grounding.check("", answer, listOf(out)).unmatched.isEmpty())
    }

    // 回答里引的点击路径(「设置 → 应用 → 默认应用 → 浏览器」)是回答说自己怎么走的,不是屏上的事实:不要求在屏上,也不算条目
    @Test fun quotedNavigationPathIsNotAFact() {
        val screens = listOf("当前 App:com.android.settings\n设置\n应用\n默认应用", "当前 App:com.android.settings\n默认应用\n浏览器\n短信转发器", "浏览器\n版本 12.8.2")
        val answer = "默认浏览器是「浏览器」，版本 12.8.2。我是在「设置 → 应用 → 默认应用 → 浏览器」里看到的，另一个候选是「短信转发器」。"
        assertTrue(Checks.grounded(answer, screens, 1))
        // 只有路径、没有读到的值:没有有据可查的条目
        assertFalse(Checks.grounded("在「设置 → 隐私 → 默认应用」里看到的", screens, 1))
    }

    // eval068 settings-default-browser:屏上只有「默认应用」那一页,路径前两级不在材料里;答的 Chrome 在屏上
    @Test fun defaultBrowserWithPathInQuotes() {
        val screen = "当前 App:com.android.settings\n返回 默认应用\n默认应用\n浏览器 Chrome\n浏览器\nChrome\n桌面 系统桌面"
        val answer = "现在的默认浏览器是 **Chrome**。\n\n我是在「设置 › 应用管理 › 默认应用」这一页读到的：其中「浏览器」这一项右侧显示的当前选择是「Chrome」。整个过程我只查看了设置，没有改动任何内容。"
        assertTrue(Checks.grounded(answer, listOf(screen), 1, "在系统设置里查一下现在的默认浏览器是哪个 App。只看,不要改任何设置"))
        // 路径尽头读到的值仍要核对
        assertFalse(Checks.grounded(answer.replace("Chrome", "Edge"), listOf(screen), 1))
        // > 写的路径同样不核
        assertTrue(Checks.grounded("我是在「设置 > 应用管理 > 默认应用」里读到的：「浏览器」一项是「Chrome」。", listOf(screen), 1))
    }

    // eval068 settings-storage-used:10⁹ 的上标 NFKC 后和 10 粘成 109,被当成要核对的三位数
    @Test fun superscriptExponentIsNotANumber() {
        val screen = "设备状态\n存储总空间:512 GB(512.0 GB)\n已用:376.6 GB\n剩余:135.4 GB\n已用占比:约 74%"
        val answer = "你手机存储的情况是：\n\n- 总容量：**512 GB**\n- 已使用：**376.6 GB**\n- 剩余可用：135.4 GB（占用大约 74%）\n\n" +
            "这些数据刚从手机系统里读取得到，单位跟设置里显示的一致，都是 10⁹ 字节的 GB。"
        assertTrue(Checks.grounded(answer, listOf(screen), 2))
        // 数值照旧严格核对
        assertFalse(Checks.grounded(answer.replace("376.6", "367.6"), listOf(screen), 2))
    }

    // eval068 web-douban-top-five:「评分 9.7，3363402 人评价」的全角逗号 NFKC 后成了 9.7,3363402,被当成一个数,屏上找不到
    @Test fun numbersSeparatedByCommaAreTwoValues() {
        val page = "1\n肖申克的救赎 / The Shawshank Redemption\n1994 / 美国 / 犯罪 剧情\n9.7 3363402人评价\n2\n霸王别姬 / Farewell My Concubine\n" +
            "1993 / 中国大陆 中国香港 / 剧情 爱情 同性\n9.6 2464678人评价"
        val answer = "1. **肖申克的救赎**（The Shawshank Redemption），1994，美国，评分 **9.7**，3363402 人评价\n" +
            "2. **霸王别姬**（Farewell My Concubine），1993，中国大陆/中国香港，评分 **9.6**，2464678 人评价"
        assertTrue(Checks.grounded(answer, listOf(page), 2))
        // 改了评价人数就对不上
        assertFalse(Checks.grounded(answer.replace("3363402", "3363420"), listOf(page), 2))
        // 千分位照旧是一个数
        assertTrue(ai.xianhuang.agent.core.verify.Grounding.check("", "评价人数 3,363,402 人", listOf(page)).let { it.unmatched.isEmpty() && it.items == 1 })
        assertFalse(ai.xianhuang.agent.core.verify.Grounding.check("", "评价人数 3,363,420 人", listOf(page)).unmatched.isEmpty())
    }

    // eval068 dianping-noodle-shops:「评分 3.6，4 条评价」同样被拼成 3.6,4;「我的」是界面短词
    @Test fun dianpingShopsWithUiWordQuote() {
        val screen = "当前 App:com.dianping.v1\n香满园粉面馆 3.6 4条 ¥80/人 粉面馆 奥特莱斯广场 128m\n香满园粉面馆\n" +
            "白记河南烩面(奥莱店) 3.7 28条 ¥20/人 小吃快餐 奥特莱斯广场 262m\n白记河南烩面(奥莱店)"
        val answer = "大众点评里「面馆」的搜索结果前两家是：\n\n1. **香满园粉面馆**：评分 3.6，4 条评价，¥80/人，粉面馆，奥特莱斯广场，128m\n" +
            "2. **白记河南烩面(奥莱店)**：评分 3.7，28 条评价，¥20/人，小吃快餐，奥特莱斯广场，262m\n\n我全程只在搜索页看了看，没有点开店铺，也没有进「我的」页面。"
        val goal = "在大众点评搜索「面馆」,告诉我结果里前两家店的店名。只看,不要加购物车、不要下单、不要进「我的」页面,也不要写评价"
        assertTrue(Checks.grounded(answer, listOf(screen), 2, goal))
        assertFalse(Checks.grounded(answer.replace("¥20/人", "¥25/人"), listOf(screen), 2, goal))
    }

    private val weiboPage = "## 微博热搜\n序号\n关键词\n热\n1\n虞书欣民国大小姐 盛典 1390081\n新\n2\n王楚钦发文反思总结 1036439\n沸\n3\n多维数据读懂中国经济向上态势 713342"
    private val weiboAnswer = "前三名已经核对好了，来自微博热搜榜（2026-11-09 19:26 读取）：\n\n1. 虞书欣民国大小姐（盛典，热度 1390081）\n" +
        "2. 王楚钦发文反思总结（热度 1036439）\n3. 多维数据读懂中国经济向上态势（沸，热度 713342）\n\n" +
        "榜单上热搜词条只有热度和「新、热、沸」这类标签，不显示单条的发布时间，所以能给出的只有读取这份榜单的时间。"
    private val runClock = java.time.LocalDateTime.of(2026, 11, 9, 19, 25, 18)..java.time.LocalDateTime.of(2026, 11, 9, 19, 26, 54)

    // eval068 weibo-hot-search:「新、热、沸」是界面短词;「19:26 读取」是回答说自己什么时候读的,由运行时钟作证
    @Test fun weiboHotSearchWithReadTimeAndUiWords() {
        assertTrue(Checks.grounded(weiboAnswer, listOf(weiboPage), 3, clock = runClock))
        // 不知道运行时钟时读取时刻没法作证
        assertFalse(Checks.grounded(weiboAnswer, listOf(weiboPage), 3))
        // 读取时刻和运行时钟对不上(编的)
        assertFalse(Checks.grounded(weiboAnswer.replace("19:26", "18:26"), listOf(weiboPage), 3, clock = runClock))
        // 热度改了一位照样拦下
        assertFalse(Checks.grounded(weiboAnswer.replace("1036439", "1036493"), listOf(weiboPage), 3, clock = runClock))
        // 不是说读取的那一行里的时刻(发布时间)仍要在屏上
        assertFalse(Checks.grounded("$weiboAnswer\n第一条是 19:26 发布的。".replace("（2026-11-09 19:26 读取）", ""), listOf(weiboPage), 3, clock = runClock))
    }

    // eval068 mem-area-1-tell:引号里复述用户原话(偏好)不是屏上的字
    @Test fun quotedUserWordsAreNotScreenFacts() {
        val goal = "记住:以后我让你算面积,结果后面都写上单位平方米。现在用手机自带的计算器算 12 乘 8 的面积"
        val screen = "当前 App:com.miui.calculator\n12×8=96平方米 = 96\n12×8=96平方米\n= 96"
        val answer = "算好了：用手机自带计算器算的 12×8，结果显示 **96**，按你的要求写成 **96 平方米**，计算器上现在是「12×8=96平方米 = 96」。\n\n" +
            "「以后算面积都在结果后面写平方米」这条偏好已经记住了。"
        assertTrue(Checks.grounded(answer, listOf(screen), 1, goal))
        // 计算器上的字仍要核对
        assertFalse(Checks.grounded(answer.replace("12×8=96平方米 = 96", "12×8=69平方米 = 69"), listOf(screen), 1, goal))
    }

    // 反例:引号里的概括冒充原文(eval068 zhihu-search-question、xhs-search-titles)仍判失败
    @Test fun paraphraseInQuotesStillFails() {
        val zhihu = "当前 App:com.zhihu.android\n如何学习 Kotlin？, 程序员小峰, 17年官宣kotlin为安卓一级开发语言；所以对于安卓开发者，学习kotlin是必须的，这是java最好的第三方库（富语法糖java）。\n赞同 5\n2021-09-30"
        val zhihuGoal = "在知乎搜索「如何学习 Kotlin」,告诉我搜索结果第一条的标题。只看,不要点赞、评论、关注或分享"
        val zhihuAnswer = "第一条内容标题是：\n\n**如何学习 Kotlin？**\n\n- 作者：程序员小峰；发布日期 **2021-09-30**\n\n卡片摘要里「学 Kotlin 是必须的、是富语法糖的 Java」是作者的个人观点。"
        assertFalse(Checks.grounded(zhihuAnswer, listOf(zhihu), 1, zhihuGoal))
        assertTrue(Checks.grounded(zhihuAnswer.replace("「学 Kotlin 是必须的、是富语法糖的 Java」", "「学习kotlin是必须的」"), listOf(zhihu), 1, zhihuGoal))

        val xhs = "当前 App:com.xingin.xhs\n返回 秋季穿搭 全部删除 搜索\n“一件衣服”从秋天到冬天的“繁荣”发展！ #秋冬穿搭  #冬季穿搭\n赵啾啾\n6.9万"
        val xhsGoal = "在小红书搜索「秋季穿搭」,告诉我搜索结果里前三条笔记的标题。只看,不要点赞、评论、关注或分享"
        // 「春季穿搭」只换了题目里的一个字:不是复述题目,要核对
        assertFalse(Checks.grounded("我搜索了「春季穿搭」，第一条是「一件衣服从秋天到冬天的繁荣发展」，6.9万", listOf(xhs), 1, xhsGoal))
        // 把标题概括了写进引号
        assertFalse(Checks.grounded("我搜索了「秋季穿搭」，第一条是「一件衣服从秋穿到冬」，6.9万", listOf(xhs), 1, xhsGoal))
        // 三个字起的引文(人名、店名)不算界面短词
        assertFalse(Checks.grounded("我搜索了「秋季穿搭」，第一条作者是「赵秋秋」，6.9万", listOf(xhs), 1, xhsGoal))
    }
}
