package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.context.StepSummary
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 T1(R1-07):压缩摘要加「已读到的值」。压缩以后读屏原文没了,回答里的数只能凭记忆,
 * 最严重一次屏上 256 GB、答成 512 GB。这里只记,不卡回答(算出来的差价、合计本来就不在屏上)。
 */
class ValueLedgerTest {
    private var seq = 0
    private fun round(name: String, result: String): List<Message> {
        val id = "v${++seq}"
        return listOf(
            Message(Role.Assistant, listOf(Part.ToolCall(id, name, "{}")), Author.Huanger),
            Message(Role.Tool, listOf(Part.ToolResult(id, result, isError = false)), Author.Huanger),
        )
    }
    private fun screen(app: String, vararg texts: String) =
        """{"ok":true,"currentApp":"$app","elements":[""" + texts.mapIndexed { i, t -> """{"ref":"@e${i + 1}","role":"text","name":"$t"}""" }.joinToString(",") + "]}"

    @Test fun valuesOnFoldedScreensAreKeptWithLabelsAndSteps() {
        val folded = listOf(
            round("phone_observe", screen("com.jd.app", "存储容量", "256GB", "到手价", "¥5,999", "com.jd:id/price_tag", "4001e604-29f4-4703-aa39-05d3dddbe853", "加入购物车")),
            round("phone_tap", """{"ok":true,"changed":true}"""),
            round("phone_observe", screen("com.taobao", "已售 3000+", "¥5,899", "5")),
        )
        val text = ValueLedger.keep(folded.mapIndexed { k, r -> (k + 1) to r }, TOOLS, emptyMap())
        assertEquals(Untrusted.wrap("Step 1 (com.jd.app): 存储容量 256GB · 到手价 ¥5,999\nStep 3 (com.taobao): 已售 3000+ · ¥5,899"), text)
        // 控件名、机器编号、光秃秃的角标数不算读到的值
        assertFalse(text, "price_tag" in text || "4001e604" in text || ": 5\n" in text)
    }

    /** 一条带位置的文字节点。 */
    private fun node(text: String, x: Int, y: Int, w: Int = 80, h: Int = 20) = """{"text":"$text","bounds":[$x,$y,${x + w},${y + h}]}"""
    /** 一班车一张卡片,照携程车次列表的树(s23-ctrip-2-s3r30a1):出发时刻、历时、出发站、车次、到达时刻、到达站、票价、余票。 */
    private fun train(y: Int, depart: String, no: String, arrive: String, price: String, vararg more: String) =
        """{"ref":"@e$y","description":"trainlistitem_rootview","bounds":[22,$y,978,${y + 130}],"children":[""" +
            (listOf(depart, "4时37分", "汉口", no, "\uDBC0\uDC01", arrive, "上海虹桥", price) + more).mapIndexed { i, t -> node(t, 50 + i * 90, y + 5) }.joinToString(",") + "]}"
    private fun treeScreen(vararg nodes: String) =
        """{"ok":true,"screen":{"currentApp":"ctrip.android.view","full":true,"tree":[{"id":1,"nodes":[${nodes.joinToString(",")}]}]}}"""
    private fun trainList(vararg cards: String) =
        treeScreen(node("12月25日 明天", 406, 66, 208), """{"role":"ScrollView","scrollable":true,"bounds":[0,90,999,999],"children":[${cards.joinToString(",")}]}""")

    @Test fun listRowsKeepTheirTimesTrainsAndPricesTogether() {
        val folded = listOf(
            round("phone_tap", trainList(
                train(100, "07:38", "G2368", "13:02", "371", "二等", "有票"),
                train(240, "07:55", "G458", "11:31", "354", "二等", "1张"),
                train(380, "08:16", "G1738", "12:53", "336", "二等", "有票"),
                // 屏幕下边缘截掉一半的一班,下一屏有完整的
                """{"description":"trainlistitem_rootview","bounds":[22,520,978,560],"children":[${node("08:31", 50, 525)},${node("349", 700, 525)}]}""")),
            round("phone_scroll", trainList(
                train(100, "08:16", "G1738", "12:53", "336", "二等", "有票"),
                train(240, "08:31", "G3248", "13:04", "349", "二等", "有票"),
                train(380, "08:52", "G3384", "14:56", "371", "二等", "有票"))),
        )
        val text = ValueLedger.keep(folded.mapIndexed { k, r -> (k + 1) to r }, TOOLS, emptyMap())
        assertEquals(Untrusted.wrap("""
            |Step 1 (ctrip.android.view):
            |  07:38 4时37分 汉口 G2368 13:02 上海虹桥 371 二等 有票
            |  07:55 4时37分 汉口 G458 11:31 上海虹桥 354 二等 1张
            |Step 2 (ctrip.android.view): 12月25日 明天
            |  08:16 4时37分 汉口 G1738 12:53 上海虹桥 336 二等 有票
            |  08:31 4时37分 汉口 G3248 13:04 上海虹桥 349 二等 有票
            |  08:52 4时37分 汉口 G3384 14:56 上海虹桥 371 二等 有票
        """.trimMargin().trim()), text)
    }

    @Test fun aLongCardKeepsItsNameAndNumbersAndDropsTheTags() {
        // 携程酒店卡片(s23-ctrip-13-s3r30a1):价格在十来个设施标签后面
        fun hotel(y: Int, name: String, score: String, price: String) = """{"description":"htl_card","bounds":[0,$y,999,${y + 200}],"children":[""" +
            listOf(name, score, "超棒", "684点评 · 2346收藏", "距楚河汉街直线990米", "停车方便，房间安静又舒服，早餐种类很多", "洗衣房", "健身室", "免费停车场", "机器人服务", "亲子主题房", "高空美景",
                "行政酒廊", "楚河汉街舒适型酒店热卖 No.2", "¥", "348", "¥", price, "起", "优惠券", "早鸟优惠").mapIndexed { i, t -> node(t, 40 * i, y + 5) }.joinToString(",") + "]}"
        val screen = treeScreen("""{"role":"ScrollView","bounds":[0,90,999,999],"children":[${hotel(100, "全季酒店", "4.8", "312")},${hotel(310, "栖迟美宿", "4.8", "170")},${hotel(520, "半岛公寓", "4.7", "199")}]}""")
        val rows = ValueLedger.keep(listOf(1 to round("phone_tap", screen)), TOOLS, emptyMap()).lines().filter { it.startsWith("  ") }
        assertEquals(3, rows.size)
        assertTrue("$rows", rows.all { it.length <= ListRows.ROW_CHARS + 2 } && "栖迟美宿 4.8" in rows[1] && "170" in rows[1] && "距楚河汉街直线990米" in rows[1])
    }

    @Test fun rowsReadFromAPoorTreeComeFromTheRecognisedLines() {
        // 航旅纵横的航班列表树是空壳,靠识字(vivo-ume-3-s3r30a1):同一水平线上的几段字是一行
        fun ocr(t: String, x: Int, y: Int) = """{"text":"$t","bounds":[$x,$y,${x + 120},${y + 15}],"source":"ocr"}"""
        val lines = listOf(ocr("东方航空MU2513", 60, 200), ocr("18:30天河T3", 60, 230), ocr("20:10虹桥T2", 450, 232), ocr("计划", 860, 231),
            ocr("13", 60, 300), ocr("14", 200, 300))
        val folded = listOf(round("phone_tap", """{"ok":true,"screen":{"currentApp":"com.umetrip.android.msky.app","treeQuality":"partial","tree":[{"id":1,"nodes":[]}],"visibleText":[${lines.joinToString(",")}]}}"""))
        val text = ValueLedger.keep(folded.mapIndexed { k, r -> (k + 1) to r }, TOOLS, emptyMap())
        assertTrue(text, "\n  18:30天河T3 20:10虹桥T2 计划" in text && "东方航空MU2513" in text)
        assertFalse(text, "13 14" in text)
    }

    @Test fun onlyTheClockInTheStatusBarIsDropped() {
        val s = treeScreen(node("12:30", 40, 10), """{"bounds":[0,100,999,300],"children":[${node("营业时间", 60, 120)},${node("09:00", 200, 120)}]}""", node("18:52", 60, 400),
            // 还没画出来的节点没有大小,位置说明不了什么
            """{"text":"03:27","bounds":[0,0,0,0]}""")
        val text = ValueLedger.keep(listOf(1 to round("phone_observe", s)), TOOLS, emptyMap())
        assertEquals(Untrusted.wrap("Step 1 (ctrip.android.view): 营业时间 09:00 · 18:52 · 03:27"), text)
    }

    @Test fun aLongListKeepsTheLatestRowsAndSaysHowManyAreGone() {
        val folded = (0 until 40).map { s -> round("phone_scroll", trainList(*Array(4) { i ->
            val n = s * 4 + i
            train(100 + i * 140, "%02d:%02d".format(n / 60, n % 60), "G${1000 + n}", "12:53", "${300 + n}", "二等", "有票")
        })) }
        val text = ValueLedger.keep(folded.mapIndexed { k, r -> (k + 1) to r }, TOOLS, emptyMap())
        val rows = text.lines().filter { it.startsWith("  ") }
        assertTrue("${rows.size}", rows.sumOf { it.length + 1 } <= ValueLedger.MAX_ROWS && rows.size > 80)
        assertTrue(text, "G1159" in rows.last() && "(${160 - rows.size} earlier list rows are not kept here)" in text)
        // 目标核对看到的是最近读到的那一头
        val history = listOf(Message(Role.User, listOf(Part.Text(StepSummary("x").withValues(text).render(ContextCompressor.HEADER))), Author.Huanger))
        assertTrue("G1159" in AgentLoop.foldedEvidence(history))
    }

    @Test fun sameValueIsKeptOnceAtItsLatestStepAndTheTotalIsCapped() {
        val folded = (1..200).map { n -> round("phone_observe", screen("com.x", "第 $n 件", "共计 ¥${n * 10}", "运费 ¥0")) }
        val text = ValueLedger.keep(folded.mapIndexed { k, r -> (k + 1) to r }, TOOLS, emptyMap())
        assertTrue(text.length <= ValueLedger.MAX_TEXT + Untrusted.OVERHEAD + 1)
        assertTrue(text, "Step 200 (com.x): 第 200 件 · 共计 ¥2000 · 运费 ¥0" in text)
        assertEquals(1, Regex("运费 ¥0").findAll(text).count())
        assertFalse(text, "第 1 件" in text)
    }

    @Test fun pageTextIsSplitIntoShortClausesAndCollectedReadsAreLeftToCollectLedger() {
        val page = round("web_read", """{"ok":true,"url":"https://example.com/p","content":"这款手机首发价 4999 元。屏幕为 6.7 英寸,续航很长\n没有数字的一句话"}""")
        val collect = round("phone_collect", """{"ok":true,"text":"G1 08:00"}""")
        val text = ValueLedger.keep(listOf(1 to page, 2 to collect), TOOLS, emptyMap())
        assertEquals(Untrusted.wrap("Step 1 (https://example.com/p): 这款手机首发价 4999 元 · 屏幕为 6.7 英寸,续航很长"), text)
        assertEquals("", ValueLedger.keep(listOf(1 to round("phone_tap", """{"ok":false,"error":"x","name":"¥5"}""")), TOOLS, emptyMap()))
    }

    @Test fun theSummaryShowsTheValuesAndGoalCheckSeesThem() {
        val values = Untrusted.wrap("Step 4 (com.jd.app): 存储容量 256GB")
        val s = StepSummary("比价").withValues(values).render(ContextCompressor.HEADER)
        assertTrue(s, "Values read on screens" in s && "存储容量 256GB" in s)
        assertFalse("Values read on screens" in StepSummary("比价").render("H"))
        // 往下 next 不丢
        assertTrue("256GB" in StepSummary("比价").withValues(values).next("Step 5 x → ok", emptyList(), null).render("H"))
        val history = listOf(Message(Role.User, listOf(Part.Text(s)), Author.Huanger))
        assertTrue(AgentLoop.foldedEvidence(history).contains("存储容量 256GB"))
    }
}
