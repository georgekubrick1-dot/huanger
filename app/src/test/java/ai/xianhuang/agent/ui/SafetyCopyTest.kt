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
}
