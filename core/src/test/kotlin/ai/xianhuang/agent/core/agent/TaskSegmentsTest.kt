package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.cap.phone.pagerule.FlowIntent
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 路书分段取:按 App 拆段(纯函数,用内置知识库)、段结果块、按段推规则意图。 */
class TaskSegmentsTest {
    private val k by lazy { KnowledgeStore(KnowledgeStore.loadBundled()) }
    private val rules = PageRuleSet.bundled()

    private fun split(goal: String) = TaskSegments.split(goal, k)

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun meituanThenDidi() {
        val s = split("先在美团查人民广场火锅店双人套餐价格，再用滴滴查去那里多少钱")!!
        assertEquals(listOf("meituan", "didi"), s.map { it.app })
        assertEquals(listOf(1, 2), s.map { it.index })
        assertTrue(s[0].clause, s[0].clause.contains("美团") && s[0].clause.contains("火锅"))
        assertFalse(s[0].clause, s[0].clause.contains("滴滴"))
        assertTrue(s[1].clause, s[1].clause.startsWith("用滴滴"))
        assertTrue("com.sdu.didi.psnger" in s[1].packages)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun taobaoAndJdShareTheClause() {
        val s = split("在淘宝和京东比价 AirPods Pro 2，告诉我哪边便宜")!!
        assertEquals(listOf("taobao", "jd"), s.map { it.app })
        // 一个小句点到两个 App:各成一段,共用这个小句;后面没点到 App 的小句并进两段
        assertEquals(s[0].clause, s[1].clause)
        assertTrue(s[0].clause, s[0].clause.endsWith("告诉我哪边便宜"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun amapThenMiWeather() {
        val s = split(
            "先用高德地图查从上海虹桥火车站开车到上海外滩要多久，再打开小米天气看上海明天的天气，" +
                "最后告诉我开车要多久和明天上海的天气",
        )!!
        assertEquals(listOf("amap", "mi-weather"), s.map { it.app })
        assertTrue("com.autonavi.minimap" in s[0].packages)
        assertTrue("com.miui.weather2" in s[1].packages)
        assertFalse(s[0].clause, s[0].clause.contains("天气"))
        // 没点到 App 的「最后告诉我…」并进上一段
        assertTrue(s[1].clause, s[1].clause.endsWith("明天上海的天气"))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun healthThenWechat() {
        val s = split("看小米运动健康里我最近一次经期是哪天，然后微信发给老公")!!
        assertEquals(2, s.size)
        assertTrue(s[0].packages.toString(), "com.mi.health" in s[0].packages)
        assertTrue(s[1].packages.toString(), "com.tencent.mm" in s[1].packages)
        assertTrue(s[1].clause, s[1].clause.startsWith("微信发给老公"))
        // 荣耀运动健康在知识库里没有条目,「运动健康」被小米运动健康的别名认走(知识库现状,见 RESULT 待办);拆段本身照常
        assertEquals(2, split("看荣耀运动健康里我最近一次经期是哪天，然后微信发给老公")!!.size)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun zhuanzhuanThenDingtalk() {
        val s = split("去转转给刚买的手机开发票，然后钉钉发给助理")!!
        assertEquals(2, s.size)
        assertTrue(s[0].clause, s[0].clause.contains("开发票"))
        assertTrue(s[1].clause, s[1].clause.contains("发给助理"))
    }

    @Test fun singleAppOrNoAppIsNotSplit() {
        assertNull(split("用滴滴出行，从当前位置打车到上海虹桥火车站，告诉我快车预估价"))
        assertNull(split("帮我看看今天天气"))
        assertNull(TaskSegments.split("先在美团查火锅再用滴滴打车", null))
        TaskSegments.enabled = false
        try { assertNull(split("先在美团查火锅，再用滴滴查去那里多少钱")) } finally { TaskSegments.enabled = true }
    }

    @Test fun clausesSplitOnSequenceWords() {
        assertEquals(listOf("在美团查火锅", "用滴滴打车去那里"), TaskSegments.clauses("先在美团查火锅再用滴滴打车去那里"))
        // 「再见」「先生」不是先后词
        assertEquals(listOf("跟王先生说再见"), TaskSegments.clauses("跟王先生说再见"))
    }

    @Test fun segmentDoneBlocks() {
        val (b, rest) = SegmentDone.extract("好的<segment_done n=\"1\" ok=\"yes\">海底捞双人套餐 ¥298，人民广场店</segment_done>接着去滴滴")
        assertEquals(listOf(SegmentDone(1, true, "海底捞双人套餐 ¥298，人民广场店")), b)
        assertEquals("好的接着去滴滴", rest)
        assertEquals(SegmentDone(2, false, "没登录"), SegmentDone.extract("<segment_done n=\"2\" ok=\"no\">没登录</segment_done>").first.single())
        assertEquals("看", SegmentDone.visible("看<segment_done n=\"1\" ok=\"ye"))
        assertEquals("纯文字" to "纯文字", SegmentDone.extract("纯文字").let { it.first.size.toString() + it.second }.let { "纯文字" to it.drop(1) })
    }

    /** 2026-11-22 荣耀 1 档:模型把引号写成弯引号,块没被认出来,原样漏进了最终回答。 */
    @Test fun segmentDoneWithCurlyOrMissingQuotes() {
        val (b, rest) = SegmentDone.extract("同城页看过了<segment_done n=“1” ok=“yes”>同城页最上面三篇:A、B、C</segment_done>\n最上面三篇是 A、B、C")
        assertEquals(listOf(SegmentDone(1, true, "同城页最上面三篇:A、B、C")), b)
        assertEquals("同城页看过了最上面三篇是 A、B、C", rest)
        assertEquals(SegmentDone(2, false, "没登录"), SegmentDone.extract("<segment_done n=＂2＂ ok=＂no＂>没登录</segment_done>").first.single())
        assertEquals(SegmentDone(1, true, "好"), SegmentDone.extract("<Segment_Done n=1 ok=yes>好</segment_done >").first.single())
        assertEquals(SegmentDone(3, true, "好"), SegmentDone.extract("<segment_done n = '3' ok = ‘yes’>好</segment_done>").first.single())
        assertEquals("看", SegmentDone.visible("看<segment_done n=“1” ok=“yes”>三篇</segment_done>"))
        assertEquals("看", SegmentDone.visible("看<segment_done n=“1” ok=“ye"))
    }

    /** 认不出来的块(属性写反、缺属性)和落单的标签:结果不取,但也不能给用户看到标记。 */
    @Test fun unreadableSegmentDoneNeverReachesTheUser() {
        val (b, rest) = SegmentDone.extract("好的<segment_done ok=\"yes\" n=\"1\">三篇</segment_done>答案是 A")
        assertTrue(b.isEmpty())
        assertEquals("好的答案是 A", rest)
        assertEquals("答案是 A", SegmentDone.extract("答案是 A</segment_done>").second)
        assertEquals("答案是 A", SegmentDone.extract("<segment_done n=\"1\">答案是 A").second)
        assertEquals("好的答案", SegmentDone.visible("好的<segment_done done>三篇</segment_done>答案"))
        assertEquals("答案", SegmentDone.visible("答案</segment_done>"))
    }

    /** 2026-11-22 荣耀 1 档:「笔记」说的是小红书的帖子,不是系统的笔记 App;只点到小红书一个 App,不拆。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun notesAsACommonNounIsNotTheNotesApp() {
        assertNull(split("小红书上看看同城页，最上面三篇笔记的标题是什么"))
        assertNull(split("在小红书搜上海咖啡，把第一篇笔记收藏了"))
        assertEquals(listOf("xiaohongshu"), k.matchTask("小红书上看看同城页，最上面三篇笔记的标题是什么", Int.MAX_VALUE).map { it.name })
        // 明确点名时照旧认得
        assertTrue(k.matchTask("打开笔记记一条明天买牛奶", Int.MAX_VALUE).any { it.name == "mi-notes" })
        assertTrue(k.matchTask("用小米笔记记一条明天买牛奶", Int.MAX_VALUE).any { it.name == "mi-notes" })
        assertEquals(listOf("xiaohongshu", "mi-notes"), split("先在小红书看同城页第一篇的标题，再打开笔记记下来")!!.map { it.app })
        assertEquals(listOf("xiaohongshu", "mi-notes"), split("在小红书看同城页第一篇的标题，然后记到笔记里")!!.map { it.app })
        // 「便签」「备忘录」不动:说到它们时指的就是那个 App
        assertTrue(k.matchTask("把车次写到便签", Int.MAX_VALUE).any { it.name == "mi-notes" })
    }

    /** 2026-11-22:「淘宝闪购」是一个 App(饿了么),里面的「淘宝」不是另一个 App;不拆成两段。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun longerAppNameWinsOverTheNameInsideIt() {
        assertNull(split("打开淘宝闪购，搜一下附近的瑞幸，告诉我生椰拿铁多少钱"))
        assertEquals(listOf("eleme"), k.matchTask("打开淘宝闪购搜瑞幸", Int.MAX_VALUE).filter { it.packages.isNotEmpty() }.map { it.name })
        // 两个都真点到了才拆:淘宝另有一处自己的命中
        val s = split("在淘宝和淘宝闪购上各搜一下可乐，告诉我哪边便宜")!!
        assertEquals(setOf("taobao", "eleme"), s.map { it.app }.toSet())
        assertEquals(listOf("taobao"), k.matchTask("淘宝上搜一下可乐", Int.MAX_VALUE).filter { it.packages.isNotEmpty() }.map { it.name })
    }

    /** 按段推意图:滴滴那段只看自己的小句,不会把美团的「火锅店」当目的地,也不被「价格」「店」拉去 search。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun intentInferredPerSegmentClause() {
        val goal = "先在美团查人民广场火锅店双人套餐价格，再用滴滴打车去人民广场多少钱"
        val s = split(goal)!!
        val didi = rules.flowsFor("com.sdu.didi.psnger").filter { it.enabled }
        val whole = FlowIntent.infer(goal, didi)
        val seg = FlowIntent.infer(s[1].clause, didi)!!
        assertEquals("ride_to", seg.intent)
        assertEquals("人民广场多少钱".removeSuffix("多少钱"), seg.slots["destination"]?.removeSuffix("多少钱"))
        // 整句推时目的地取到的是第一处「去/到」之后的字,分段后才对
        assertTrue(whole == null || whole.slots["destination"] != null)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun kl1ChromeHeadlinesAndUrlDoNotFalseSplitAndSpacedBiliOrdersCorrectly() {
        // chrome-6:「首页头条新闻」不拆成 chrome + toutiao
        assertNull(split("在 Chrome 打开百度首页，看首页头条新闻第一条是什么"))
        // chrome-2:「www.12306.cn」不拆成 chrome + railway12306
        assertNull(split("在 Chrome 打开 www.12306.cn 查明天武汉到北京的车次"))
        // B 站带空格:双 App 拆段能正确认出并按出现顺序排
        val s = split("先在 B 站看评测，再去京东查价格")!!
        assertEquals(listOf("bilibili", "jd"), s.map { it.app })
    }
}

/** 2026-11-30 14U S3/S5:原话里「X、Y 这次别用」的 App 不成段;「比比」不进搜索词。 */
class SceneFail1130Test {
    private val k by lazy { KnowledgeStore(KnowledgeStore.loadBundled()) }
    private val s3 = "我现在在武汉天地门口，帮我在抖音和高德上比比附近火锅的双人团购哪家最便宜，打开团购详情看清楚包含什么、到手价多少。" +
        "只比价不下单、不领券（美团、大众点评这次别用）。（大众点评、美团、淘宝、京东这次别用，换别的 App。）"

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun excludedAppsAreNotSegments() {
        val s = TaskSegments.split(s3, k)!!
        assertEquals(listOf("douyin", "amap"), s.map { it.app })
        for (seg in s) assertFalse(seg.clause, seg.clause.contains("美团"))
    }

    @Test fun excludedOnlyAppLeavesSingleAppUnsplit() {
        // S5:只点了大麦,其余四个都是「别用」
        assertNull(TaskSegments.split("这个月武汉周末有什么演唱会或展，帮我在大麦挑一场，打开详情看看有哪几档票价、哪些还有票，停在选座前，不下单。" +
            "（大众点评、美团、淘宝、京东这次别用，换别的 App。）", k))
    }

    @Test fun dropExcludedKeepsEverythingElse() {
        assertEquals("在淘宝搜可乐，", TaskSegments.dropExcluded("在淘宝搜可乐，京东别用"))
        // 「不用」后面跟着动词:不是排除 App
        assertEquals("在淘宝搜可乐不用加购", TaskSegments.dropExcluded("在淘宝搜可乐不用加购"))
        assertEquals("先在美团查火锅，再用滴滴查去那里多少钱", TaskSegments.dropExcluded("先在美团查火锅，再用滴滴查去那里多少钱"))
    }

    @Test fun compareVerbIsNotPartOfQuery() {
        assertEquals("火锅", FlowIntent.slot("query", s3))
        assertEquals("火锅", FlowIntent.slot("query", "抖音上比比附近火锅的双人团购"))
        assertEquals("AirPods Pro 2", FlowIntent.slot("query", "看看淘宝上 AirPods Pro 2 的最低到手价"))
    }
}
