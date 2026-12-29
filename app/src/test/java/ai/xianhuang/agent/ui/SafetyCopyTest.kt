package ai.xianhuang.agent.ui

import ai.xianhuang.agent.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 安全时刻与安全小结的文字:只说数到的,没发生就不出现;对外不出现 GKD。 */
class SafetyCopyTest {
    @get:Rule val texts = ChineseTexts()

    @Test fun summaryOnlyWhenSomethingHappened() {
        assertNull(SafetyCopy.summary(emptyMap()))
        assertNull(SafetyCopy.summary(mapOf("payment" to 0, "unknown" to 3)))
        assertEquals("本次：1 次付款交给你｜拦截 2 次领券", SafetyCopy.summary(mapOf("claim" to 2, "payment" to 1)))
    }

    @Test fun notesForEachKind() {
        assertEquals("已到付款这一步，晃儿停下了。这一步需要你亲自确认。", SafetyCopy.note("payment"))
        assertEquals("页面上有领取、开通一类的按钮，晃儿没有点。", SafetyCopy.note("claim"))
        assertNull(SafetyCopy.note("bogus"))
    }

    // ---- 0.7.3.5:「先停下，等你同意」那几行只在同意卡正挂着时显示(0.7.3.4 真机 hn-D10:任务结束后还挂着) ----

    private fun exchange(status: ExchangeStatus, notes: List<String>) =
        Exchange("把这几个闹钟删掉", emptyList(), status, live = true, safety = ai.xianhuang.agent.task.SafetyState(notes, emptyMap()))

    @Test fun waitingForApprovalLineOnlyShowsWhileTheCardIsUp() {
        val notes = listOf("irreversible_delete")
        val card = ExchangeStatus.NeedsConfirmation("要你同意:删除", "对象:闹钟列表", key = 1, taskWide = true)
        // 确认卡挂着:显示
        assertEquals(notes, SafetyCopy.shown(exchange(card, notes)))
        // 卡答过(同意、本次任务内都允许、拒绝都一样)或到时作废,任务接着跑:收掉
        assertEquals(emptyList<String>(), SafetyCopy.shown(exchange(ExchangeStatus.Working, notes)))
        // 模型自己的选项卡、先问卡在等:不是确认卡,不显示删除那一行
        assertEquals(emptyList<String>(), SafetyCopy.shown(exchange(ExchangeStatus.NeedsInput("删哪几个？", listOf("全部", "只删第一个")), notes)))
        assertEquals(emptyList<String>(), SafetyCopy.shown(exchange(ExchangeStatus.NeedsInput("要拨打电话吗？", listOf("允许这一次", "不允许"), confirm = true), notes)))
        // 任务结束(办好、没办成、停止):不显示
        for (end in listOf(ExchangeStatus.Done("删好了", null), ExchangeStatus.Failed("没办成"), ExchangeStatus.Cancelled()))
            assertEquals("$end", emptyList<String>(), SafetyCopy.shown(exchange(end, notes)))
    }

    @Test fun everyWaitingLineFollowsTheSameRuleAndFactLinesStay() {
        val waiting = listOf("irreversible", "irreversible_pay", "irreversible_cancel", "irreversible_delete", "irreversible_send", "irreversible_submit")
        for (w in waiting) {
            assertEquals(w, listOf(w), SafetyCopy.shown(listOf(w), active = true, confirmWaiting = true, callWaiting = false))
            assertEquals(w, emptyList<String>(), SafetyCopy.shown(listOf(w), active = true, confirmWaiting = false, callWaiting = true))
            assertEquals(w, emptyList<String>(), SafetyCopy.shown(listOf(w), active = false, confirmWaiting = true, callWaiting = false))
        }
        // 付款交给你、没点领取:说的是已经发生的事,结束后也留着;最多两条照旧
        val facts = listOf("payment", "claim")
        assertEquals(facts, SafetyCopy.shown(facts, active = false, confirmWaiting = false, callWaiting = false))
        assertEquals(listOf("payment"), SafetyCopy.shown(listOf("payment", "irreversible_delete", "claim"), active = false, confirmWaiting = false, callWaiting = false))
        // 电话先问卡:只看先问卡在不在等
        val call = listOf("irreversible_call")
        assertEquals(call, SafetyCopy.shown(exchange(ExchangeStatus.NeedsInput("要拨打电话吗？", listOf("允许这一次", "不允许"), confirm = true), call)))
        assertEquals(emptyList<String>(), SafetyCopy.shown(exchange(ExchangeStatus.Working, call)))
        assertEquals(emptyList<String>(), SafetyCopy.shown(exchange(ExchangeStatus.NeedsConfirmation("要你同意:删除", "对象", key = 1), call)))
        assertEquals(emptyList<String>(), SafetyCopy.shown(exchange(ExchangeStatus.Done("打好了", null), call)))
    }

    @Test fun noGkdInAnySafetyString() {
        val dir = listOf(java.io.File("src/main/res"), java.io.File("app/src/main/res")).first { it.isDirectory }
        dir.listFiles()!!.filter { it.name.startsWith("values") }.mapNotNull { java.io.File(it, "strings_safety.xml").takeIf(java.io.File::isFile) }
            .forEach { assertFalse(it.path, "GKD" in it.readText().uppercase()) }
    }

    // 0.7.2.0 付款卡:「推进到付款」开着时晃儿会代点付款,付款安全组的说明不能再说「永远不会替你付款」
    @Test fun payLineNoLongerSaysNeverPaysAndNamesThePayCard() {
        val dir = listOf(java.io.File("src/main/res"), java.io.File("app/src/main/res")).first { it.isDirectory }
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-in", "values-ar")
        val line = Regex("<string name=\"safety_pay_line\">([^<]*)</string>")
        val lines = folders.associateWith { f ->
            line.find(java.io.File(dir, "$f/strings_safety.xml").readText())?.groupValues?.get(1) ?: error("$f 缺 safety_pay_line")
        }
        assertEquals("付款密码、指纹或人脸只能你自己来；免密、先用后付这类直接扣款的，晃儿会先弹付款卡问你", lines["values-zh"])
        listOf("永远不会替你付款", "永遠不會替你付款", "never pays").forEach { bad -> lines.forEach { (f, t) -> assertFalse("$f: $t", bad in t) } }
        listOf("values" to "payment card", "values-b+zh+Hant" to "付款卡", "values-ja" to "支払いカード", "values-ko" to "결제 카드",
            "values-es" to "tarjeta de pago", "values-pt" to "cartão de pagamento", "values-ru" to "карточку оплаты",
            "values-in" to "kartu pembayaran", "values-ar" to "بطاقة دفع").forEach { (f, w) -> assertTrue("$f: ${lines[f]}", w in lines.getValue(f)) }
    }

    // ---- 0.7.1:不可逆操作按动作类型(付款 / 取消 / 删除 / 发送 / 提交)给文案;取消、删除不说「花钱」 ----

    @Test fun irreversibleNotesByAct() {
        assertEquals("这一步要花钱，晃儿先停下，等你同意。", SafetyCopy.note("irreversible_pay"))
        assertEquals("取消订单改不回来，晃儿先停下，等你同意。", SafetyCopy.note("irreversible_cancel"))
        assertEquals("删除后找不回来，晃儿先停下，等你同意。", SafetyCopy.note("irreversible_delete"))
        assertEquals("这一步会发给别人，晃儿先停下，等你同意。", SafetyCopy.note("irreversible_send"))
        assertEquals("这一步会提交出去，晃儿先停下，等你同意。", SafetyCopy.note("irreversible_submit"))
        // 旧记录只有 irreversible:不分类型,也不说花钱
        assertEquals("这一步改不回来，晃儿先停下，等你同意。", SafetyCopy.note("irreversible"))
    }

    @Test fun summaryByAct() {
        assertEquals("本次：1 次取消订单前先问你", SafetyCopy.summary(mapOf("irreversible_cancel" to 1)))
        assertEquals("本次：1 次删除前先问你", SafetyCopy.summary(mapOf("irreversible_delete" to 1)))
        assertEquals("本次：1 次付款交给你｜2 次花钱前先问你｜1 次取消订单前先问你",
            SafetyCopy.summary(mapOf("irreversible_cancel" to 1, "payment" to 1, "irreversible_pay" to 2)))
        assertEquals("本次：1 次发送前先问你｜1 次提交前先问你", SafetyCopy.summary(mapOf("irreversible_submit" to 1, "irreversible_send" to 1)))
        assertEquals("本次：1 次改不回来的操作前先问你", SafetyCopy.summary(mapOf("irreversible" to 1)))
    }

    /** 10 种语言都有每一类的提示和小结;只有付款那一类讲花钱(中文版逐字核对)。 */
    @Test fun everyLanguageHasEveryActAndOnlyPayTalksMoney() {
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-in", "values-ar")
        val acts = listOf("", "_pay", "_cancel", "_delete", "_send", "_submit")
        folders.forEach { f ->
            val t = ai.xianhuang.agent.i18n.ResFileTexts(f, java.util.Locale.ROOT).strings
            acts.forEach { a ->
                assertTrue("$f safety_moment_irreversible$a", t["safety_moment_irreversible$a"].orEmpty().isNotBlank())
                assertTrue("$f safety_summary_irreversible$a", t["safety_summary_irreversible$a"].orEmpty().contains("%1\$d"))
            }
        }
        listOf("values-zh", "values-b+zh+Hant").forEach { f ->
            val t = ai.xianhuang.agent.i18n.ResFileTexts(f, java.util.Locale.ROOT).strings
            acts.filter { it != "_pay" }.forEach { a ->
                assertFalse("$f$a", "花钱" in t.getValue("safety_moment_irreversible$a") || "花錢" in t.getValue("safety_moment_irreversible$a"))
                assertFalse("$f$a", "花钱" in t.getValue("safety_summary_irreversible$a") || "花錢" in t.getValue("safety_summary_irreversible$a"))
            }
        }
    }

    // 0732 final-gate F-1:电话卡的安全提示、小结按电话说,任何语言都不出现删除类文案
    @Test fun callMomentNeverUsesDeleteCopy() {
        assertEquals("你没说要打电话，晃儿拨号前先停下，等你同意。", SafetyCopy.note("irreversible_call"))
        assertEquals("本次：1 次拨打电话前先问你", SafetyCopy.summary(mapOf("irreversible_call" to 1)))
        assertTrue(SafetyCopy.noteRes(ai.xianhuang.agent.core.safety.SafetyMoments.Act.Call) != ai.xianhuang.agent.R.string.safety_moment_irreversible_delete)
        assertTrue(SafetyCopy.summaryRes(ai.xianhuang.agent.core.safety.SafetyMoments.Act.Call) != ai.xianhuang.agent.R.string.safety_summary_irreversible_delete)
        val dir = listOf(java.io.File("src/main/res"), java.io.File("app/src/main/res")).first { it.isDirectory }
        val folders = listOf("values", "values-zh", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-pt", "values-ru", "values-in", "values-ar")
        for (f in folders) {
            val text = java.io.File(dir, "$f/strings_safety.xml").readText()
            fun v(n: String) = Regex("<string name=\"$n\">([^<]*)</string>").find(text)?.groupValues?.get(1) ?: error("$f 缺 $n")
            assertTrue(f, v("safety_moment_irreversible_call") != v("safety_moment_irreversible_delete"))
            assertTrue(f, v("safety_summary_irreversible_call") != v("safety_summary_irreversible_delete"))
            assertFalse(f, "删除" in v("safety_moment_irreversible_call") || "delet" in v("safety_moment_irreversible_call").lowercase())
        }
    }
}
