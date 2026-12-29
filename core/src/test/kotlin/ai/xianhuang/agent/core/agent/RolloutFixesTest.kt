package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.context.StepSummary
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.9 路书铺量与 eval068 的几处确定性修正。 */
class RolloutFixesTest {
    private var seq = 0
    private fun round(name: String, result: String, said: String? = null): List<Message> {
        val id = "k${++seq}"
        return listOf(
            Message(Role.Assistant, listOfNotNull(said?.let { Part.Text(it) }, Part.ToolCall(id, name, "{}")), Author.Huanger),
            Message(Role.Tool, listOf(Part.ToolResult(id, result, isError = false)), Author.Huanger),
        )
    }

    @Test fun internalNoticesNeverReachTheReply() {
        // eval068-b:模型把 goal_check 提醒抄进了回答
        val leaked = "<context kind=\"notice\">Check the goal before answering.</context>\n电量 86%。"
        assertEquals("电量 86%。", InternalMarkup.strip(leaked))
        assertEquals("没有标记的文字原样", InternalMarkup.strip("没有标记的文字原样"))
        assertEquals("a b", InternalMarkup.strip("a <context kind=\"x\">b"))
    }

    @Test fun collectedTextAndNotesSurviveFolding() {
        // 铺量 #38:收集车次压缩后只剩半张表
        val folded = listOf(
            round("phone_collect", """{"ok":true,"text":"${Untrusted.OPEN}\nG1 08:00\nG3 09:00\n${Untrusted.CLOSE}"}""", said = "先读第一屏车次"),
            round("phone_collect", """{"ok":true,"text":"${Untrusted.OPEN}\nG3 09:00\nG5 10:00\n${Untrusted.CLOSE}"}"""),
            round("phone_extract", """{"ok":true,"items":[{"texts":["D7","11:00"]}]}"""),
            round("phone_tap", """{"ok":true,"changed":true}"""),
            round("phone_collect", """{"ok":false,"error":"no_app_open","text":"G9"}"""),
        )
        val kept = CollectLedger.keep(folded, TOOLS, emptyMap())
        assertEquals(Untrusted.wrap("G1 08:00\nG3 09:00\nG5 10:00\nD7 · 11:00"), kept.text)
        assertEquals(listOf("先读第一屏车次"), kept.notes)
        val s = StepSummary("查车次").withCollected(kept.text, kept.notes).render("HEADER")
        assertTrue(s, "Collected so far (already read; use it in the answer, do not read it again):" in s)
        assertTrue(s, "G5 10:00" in s && "Your notes from those steps:\n- 先读第一屏车次" in s)
        // 什么都没读到时不加这两段
        val none = StepSummary("查车次").render("HEADER")
        assertTrue(none, "Collected so far" !in none && "Your notes" !in none)
    }

    @Test fun collectedTextKeepsTheNewestWithinTheLimit() {
        val lines = (1..600).joinToString("\\n") { "第 $it 条 订单 一二三四五" }
        val kept = CollectLedger.keep(listOf(round("phone_collect", """{"ok":true,"text":"$lines"}""")), TOOLS, emptyMap())
        assertTrue(kept.text.length <= CollectLedger.MAX_TEXT + Untrusted.OVERHEAD + 1)
        assertTrue("第 600 条" in kept.text)
    }

    @Test fun systemStatusReportsTheDefaultBrowser() = kotlinx.coroutines.test.runTest {
        // 铺量 #39:改默认浏览器前先看当前是哪个
        val src = ai.xianhuang.agent.core.general.DeviceStatusSource {
            ai.xianhuang.agent.core.general.DeviceStatusInfo(null, null, 80, false, null, null, null, null, "wifi", "TB320FC", "15", defaultBrowser = "Chrome")
        }
        val m = FakeModel(
            ai.xianhuang.agent.core.model.ModelReply(listOf(Part.ToolCall("d1", "system_status", "{}")), ai.xianhuang.agent.core.model.StopReason.ToolUse, null),
            ai.xianhuang.agent.core.testing.answerReply("默认浏览器是 Chrome"),
        )
        val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
        AgentLoop(m, ai.xianhuang.agent.core.assembly.toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen(), deviceStatus = src), "BASE",
            sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } })
            .run("默认浏览器是哪个")
        val result = m.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "\"defaultBrowser\":\"Chrome\"" in result)
        assertTrue(events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.Observed>().any { "默认浏览器:Chrome" in it.text })
    }

    @Test fun systemStatusReportsChargingPower() = kotlinx.coroutines.test.runTest {
        // 12-18 小米 14「我现在的充电功率是多少瓦」:dumpsys battery 只有上限,内核文件 adb 读不了,15 步后答读不到
        fun result(info: ai.xianhuang.agent.core.general.DeviceStatusInfo): Pair<String, String> {
            val m = FakeModel(
                ai.xianhuang.agent.core.model.ModelReply(listOf(Part.ToolCall("d1", "system_status", "{}")), ai.xianhuang.agent.core.model.StopReason.ToolUse, null),
                ai.xianhuang.agent.core.testing.answerReply("好了"),
            )
            val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
            kotlinx.coroutines.runBlocking {
                AgentLoop(m, ai.xianhuang.agent.core.assembly.toolDispatcher(ai.xianhuang.agent.core.tool.FakeScreen(), deviceStatus = { info }), "BASE",
                    sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } })
                    .run("充电功率多少瓦")
            }
            return m.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single().content to
                events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.Observed>().joinToString("\n") { it.text }
        }
        val base = ai.xianhuang.agent.core.general.DeviceStatusInfo(null, null, 86, true, null, null, null, null, "wifi", "X", "15", pluggedIn = true)
        val (charging, seen) = result(base.copy(batteryVoltageMv = 4356, batteryCurrentMa = 2500))
        assertTrue(charging, "\"chargingPowerW\":10.9" in charging && "\"batteryVoltageV\":4.36" in charging && "\"batteryCurrentMa\":2500" in charging)
        assertTrue(seen, "充电功率:约 10.9 W" in seen)
        // 没在充:同一个算法给的是耗电,不叫充电功率
        val (idle, _) = result(base.copy(charging = false, pluggedIn = false, batteryVoltageMv = 4000, batteryCurrentMa = 500))
        assertTrue(idle, "\"dischargingPowerW\":2.0" in idle && "\"chargingPowerW\"" !in idle)
        // 这台手机不报电流:不给功率,别的照常
        val (none, _) = result(base.copy(batteryVoltageMv = 4356))
        assertTrue(none, "PowerW" !in none && "\"batteryPercent\":86" in none)
    }

    @Test fun batteryCurrentIsNormalisedToMilliamps() {
        fun ma(v: Int) = ai.xianhuang.agent.core.general.batteryCurrentMa(v)
        assertEquals(2500, ma(2_500_000))   // 规范:微安
        assertEquals(2500, ma(-2_500_000))  // 有的机型充电报负
        assertEquals(2500, ma(2500))        // 有的机型直接报毫安
        assertEquals(null, ma(0)); assertEquals(null, ma(Int.MIN_VALUE))
    }

    @Test fun correctionsSurviveFolding() {
        // 用户9527 盛辛巴:S43 改口「¥100 是我读错了,抖音实际 ¥142」,压缩后 S56 又说「抖音 ¥100 最便宜」
        val fixed = "¥100 是我读错了,抖音实际 ¥142,美团 ¥139 最低"
        var s = StepSummary("比价")
        s = s.next("Step 1 phone_tap → ok", emptyList(), "抖音券后 ¥100")
        s = s.next("Step 2 phone_observe → ok", emptyList(), fixed)
        repeat(20) { s = s.next("Step ${it + 3} phone_scroll → ok", emptyList(), "接着看高德") }
        val text = s.render("HEADER")
        assertTrue(text, "Corrections you made" in text && fixed in text)
        assertTrue(text, "抖音券后 ¥100" !in text.substringAfter("Corrections you made").substringBefore("Next:"))
        // 没改口的不写这一段
        assertTrue("Corrections" !in StepSummary("比价").next("Step 1 x → ok", emptyList(), "接着看").render("H"))
    }

    @Test fun goalCheckSeesFoldedCorrectionsAndCollected() {
        // 用户9527 #4:被压缩掉的读屏不算证据,真查到的价格被判「没证据」
        val summary = StepSummary("比价").next("Step 1 x → ok", emptyList(), "¥100 是我读错了,抖音实际 ¥142")
            .withCollected("美团 套餐 ¥139", listOf("看完美团")).render(ContextCompressor.HEADER)
        val history = listOf(Message(Role.User, listOf(Part.Text(summary)), Author.Huanger))
        val e = AgentLoop.foldedEvidence(history)
        assertTrue(e, "抖音实际 ¥142" in e && "美团 套餐 ¥139" in e && "看完美团" !in e)
        assertEquals("", AgentLoop.foldedEvidence(listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))))
    }
}
