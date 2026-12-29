package ai.xianhuang.agent.safety

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSummary
import ai.xianhuang.agent.core.safety.SafetyMoments
import ai.xianhuang.agent.safety.SafetyCenter.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安全中心「只说真的」:六条各自的开 / 关跟着真实状态走(0.7.2.1 去掉运行记录一行、加删除前也先问我),本页直接开关或管理的(付款保护两个开关、副屏隔离、密码箱)不跳转,
 * 端到端加密未开通时给「去开启」,证据没有数就不写;证据只从真实运行事件里数。
 * 付款保护、本地去隐私的锁在 core 的 `SafetyMomentsTest`;密码箱不经过模型见 core 的 `VaultToolsTest`。
 */
class SafetyCenterTest {
    private fun row(rows: List<SafetyCenter.Row>, item: Item) = rows.single { it.item == item }

    @Test fun sixItemsInTheAgreedOrderWithoutRunRecords() {
        assertEquals(
            listOf(Item.Payment, Item.Isolation, Item.AskDelete, Item.Privacy, Item.E2e, Item.Vault),
            SafetyCenter.rows(SafetyCenter.Facts()).map { it.item },
        )
        assertTrue(Item.entries.none { it.name == "Log" })
    }

    /** 0.7.2.1 四个模块顺序固定;应用安全只放「应用权限」入口,不计入页头。 */
    @Test fun itemsGroupIntoFourModules() {
        assertEquals(listOf(SafetyCenter.Module.Pay, SafetyCenter.Module.Operation, SafetyCenter.Module.Data, SafetyCenter.Module.App),
            SafetyCenter.Module.entries.toList())
        assertEquals(
            mapOf(
                SafetyCenter.Module.Pay to listOf(Item.Payment),
                SafetyCenter.Module.Operation to listOf(Item.Isolation, Item.AskDelete),
                SafetyCenter.Module.Data to listOf(Item.Privacy, Item.E2e, Item.Vault),
            ),
            Item.entries.groupBy { it.module },
        )
    }

    @Test fun rowsReportWhatIsActuallyOn() {
        // 页头计数 0.7.2.3 已删;每一行的开/关仍按实际情况
        fun on(f: SafetyCenter.Facts) = SafetyCenter.rows(f).count { it.on }
        assertEquals(6, SafetyCenter.rows(SafetyCenter.Facts()).size)
        // 默认:仅端到端加密未开通
        assertEquals(5, on(SafetyCenter.Facts()))
        assertEquals(6, on(SafetyCenter.Facts(e2eReady = true)))
        assertEquals(5, on(SafetyCenter.Facts(e2eReady = true, askBeforeDelete = false)))
        assertEquals(3, on(SafetyCenter.Facts(placeOrder = false, advanceToPay = false, foregroundPhone = true, vaultUsable = false)))
    }

    @Test fun askDeleteRowFollowsTheSwitch() {
        val on = SafetyCenter.rows(SafetyCenter.Facts()).single { it.item == Item.AskDelete }
        assertTrue(on.on)
        assertEquals(R.string.settings_ask_delete_on, on.line)
        assertEquals(R.string.safety_askdel_explain, on.explain)
        val off = SafetyCenter.rows(SafetyCenter.Facts(askBeforeDelete = false)).single { it.item == Item.AskDelete }
        assertEquals(false, off.on)
        assertEquals(R.string.settings_ask_delete_off, off.line)
        assertNull(off.fix)
    }

    /**
     * 0.7.1.2 13R 回归问「标题不跟付款开关变」:按 docs/dev/safety-center.md 与 ADR 0057,付款保护这一行一直算开启
     * (永远不替你付款由 PaymentAuth 程序拦截;两个开关关掉是更严,不算灰)。设计稿「6 项保护全部开启」就是两个开关都开的默认状态。
     * 锁住:四种开关组合下这一行都是开,其余几行随副屏隔离、端到端加密、密码箱变。
     */
    @Test fun paymentRowIsOnWhateverTheTwoSwitchesAre() {
        for (order in listOf(true, false)) for (pay in listOf(true, false)) {
            val f = SafetyCenter.Facts(placeOrder = order, advanceToPay = pay, e2eReady = true)
            val rows = SafetyCenter.rows(f)
            assertTrue(row(rows, Item.Payment).on)
            assertEquals(6, rows.count { it.on })
        }
        // 13R 初始截图的少一项是端到端加密没开,不是付款开关(0.7.2.1 起共六项)
        assertEquals(5, SafetyCenter.rows(SafetyCenter.Facts(advanceToPay = false, e2eReady = false)).count { it.on })
    }

    @Test fun offItemsHaveNotesAndAppropriateFix() {
        val rows = SafetyCenter.rows(SafetyCenter.Facts(foregroundPhone = true, e2eReady = false, vaultUsable = false))
        assertTrue(row(rows, Item.Payment).on)
        assertNull(row(rows, Item.Isolation).fix)
        assertEquals(R.string.safety_iso_off, row(rows, Item.Isolation).offNote)
        assertEquals(SafetyCenter.Fix.Account, row(rows, Item.E2e).fix)
        assertEquals(R.string.safety_e2e_off, row(rows, Item.E2e).offNote)
        assertNull(row(rows, Item.Vault).fix)
        assertEquals(R.string.safety_vault_off, row(rows, Item.Vault).offNote)
        val on = SafetyCenter.rows(SafetyCenter.Facts(e2eReady = true))
        assertTrue(on.all { it.on && it.fix == null && it.offNote == null })
    }

    @Test fun evidenceOnlyWhenThereIsANumber() {
        val none = SafetyCenter.rows(SafetyCenter.Facts())
        assertTrue(none.all { it.evidence.isEmpty() })
        assertNull(SafetyCenter.orderEvidence(SafetyCenter.Facts()))
        assertNull(SafetyCenter.payEvidence(SafetyCenter.Facts()))
        val f = SafetyCenter.Facts(payments30d = 3, spend30d = 0, vaultCount = 2, runCount = 7)
        val some = SafetyCenter.rows(f)
        // 30 天统计按两层归属:停在付款验证这一步的归「推进到付款」,花钱前停下等同意的归「帮你下单」
        assertTrue(row(some, Item.Payment).evidence.isEmpty())
        assertEquals(SafetyCenter.Evidence(R.string.safety_pay_evidence, 3), SafetyCenter.payEvidence(f))
        assertNull(SafetyCenter.orderEvidence(f))
        assertEquals(SafetyCenter.Evidence(R.string.safety_block_evidence, 4), SafetyCenter.orderEvidence(f.copy(spend30d = 4)))
        assertEquals(listOf(SafetyCenter.Evidence(R.string.safety_vault_evidence, 2)), row(some, Item.Vault).evidence)
    }

    @Test fun recentCountsComeFromRealRunEvents() {
        val now = 100L * 24 * 60 * 60 * 1000
        val old = RunSummary(id = "old", goal = "g", startedAtMs = now - SafetyCenter.WINDOW_MS - 10, endedAtMs = now - SafetyCenter.WINDOW_MS - 5)
        val fresh = RunSummary(id = "new", goal = "g", startedAtMs = now - 1000, endedAtMs = now - 500)
        val pay = RunEvent.ToolResult(now - 900, 1, "phone_tap", "{\"error\":\"payment_auth_required\"}", null, null)
        val block = RunEvent.Confirmation(now - 800, "delete", "删除", null, null, "required")
        val events = mapOf("old" to sequenceOf<RunEvent>(pay.copy(atMs = now - SafetyCenter.WINDOW_MS - 6)), "new" to sequenceOf(pay, block))
        val counts = SafetyFacts.recent(listOf(old, fresh), now) { events.getValue(it) }
        assertEquals(mapOf(SafetyMoments.Kind.Payment to 1, SafetyMoments.Kind.Irreversible to 1), counts)
    }

    /**
     * 0.7.3.5 红米回归 R16:全新安装后只出过一张删除确认卡,「帮你下单」下面却多了「最近 30 天花钱前先停下等你同意：1 次」。
     * 这一行只数花钱(下单、付款)前拦下的;删除、发送、取消订单等别的确认不算进来。数的仍是拦下的次数(一张卡前后拦几下就数几下)。
     */
    @Test fun deleteConfirmationsAreNotCountedAsSpending() {
        val now = 100L * 24 * 60 * 60 * 1000
        val run = RunSummary(id = "r", goal = "g", startedAtMs = now - 1000, endedAtMs = now - 500)
        fun block(action: String, target: String, decision: String = "required", at: Long = now - 800) =
            RunEvent.Confirmation(at, action, target, null, null, decision)
        // 报告里的那一次:清空计算器历史,只有删除
        val onlyDelete = SafetyFacts.recentMoments(listOf(run), now) { sequenceOf(block("delete", "清空历史记录")) }
        assertEquals(0, SafetyFacts.spend(onlyDelete))
        assertNull(SafetyCenter.orderEvidence(SafetyCenter.Facts(spend30d = SafetyFacts.spend(onlyDelete))))
        // 合计(不分类型)照旧数到这一次
        assertEquals(mapOf(SafetyMoments.Kind.Irreversible to 1), SafetyFacts.byKind(onlyDelete))
        // 混着来:下单拦了两下(required、mismatch 各一)、付款一下算花钱;删除、发送、取消订单、窗口外的不算
        val mixed = SafetyFacts.recentMoments(listOf(run), now) {
            sequenceOf(
                block("order", "提交订单"), block("order", "提交订单", decision = "mismatch"), block("pay", "立即支付"),
                block("delete", "删除"), block("send", "发送"), block("order", "取消订单"),
                block("pay", "立即支付", at = now - SafetyCenter.WINDOW_MS - 1), block("pay", "立即支付", decision = "allowed"),
            )
        }
        assertEquals(3, SafetyFacts.spend(mixed))
        assertEquals(SafetyCenter.Evidence(R.string.safety_block_evidence, 3), SafetyCenter.orderEvidence(SafetyCenter.Facts(spend30d = SafetyFacts.spend(mixed))))
        assertEquals(mapOf(SafetyMoments.Kind.Irreversible to 6), SafetyFacts.byKind(mixed))
    }
}
