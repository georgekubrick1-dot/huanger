package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.access.AppAccessDenied
import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.PayStep
import ai.xianhuang.agent.core.action.PaySwitches
import ai.xianhuang.agent.core.action.PurchaseBudget
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.action.RefusedRoutes
import ai.xianhuang.agent.core.action.stop
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.record.RunEvent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P8:回放的一步被执行入口拒了,不论什么拒绝码都不让任务崩,而且执行入口能给出的每个拒绝码都登记了处理办法。
 * 执行入口新加一个拒绝码不在 [ReplayRefusals] 里登记,[everyCodeTheExecutorCanReturnIsRegistered] 就不过。
 */
class ReplayRefusalsTest {
    private val executorSource = File("src/main/kotlin/ai/xianhuang/agent/core/action/ActionExecutor.kt").readText()

    /** 拒绝码的写法:字面量,或某个类里的常量(`Refusals.X`、`CallRefusals.X`、`HandbackScreen.CODE`)。 */
    private fun resolve(expr: String): String? {
        val e = expr.trim()
        Regex("^\"([a-z0-9_]+)\"$").find(e)?.let { return it.groupValues[1] }
        val m = Regex("^([A-Z][A-Za-z]+)\\.([A-Z][A-Z0-9_]+)$").find(e) ?: return null
        val cls = Class.forName("ai.xianhuang.agent.core.action.${m.groupValues[1]}")
        return cls.getField(m.groupValues[2]).get(null) as String
    }

    /** 拒绝出口(`ActionOutcome.Refused(`、`refuse(`、`askFirstRefused(`、电话守卫的 `refused(`)第一个参数的写法。 */
    private fun refusalArgs(): List<String> {
        val site = Regex("(?:ActionOutcome\\.Refused|(?<![.\\w])(?:refuse|refused|askFirstRefused))\\(\\s*([^,)]+)")
        return site.findAll(executorSource).map { it.groupValues[1].trim() }.filterNot { it.startsWith("code:") }.toList()
    }

    /** 赋给 `val code` 的字面量和常量(验证码、付款验密、数量上限、开关、审批、确认这几处拒绝码按条件取)。 */
    private fun assignedCodes(): Set<String> {
        val out = mutableSetOf<String>()
        for (m in Regex("val code = ([^\\n]+)").findAll(executorSource)) {
            // 取下标(`content["error"]`)里的字不是拒绝码
            Regex("(?<!\\[)\"([a-z0-9_]+)\"").findAll(m.groupValues[1]).forEach { out += it.groupValues[1] }
            Regex("\\b((?:Refusals|CallRefusals)\\.[A-Z][A-Z0-9_]+)").findAll(m.groupValues[1]).forEach { out += resolve(it.groupValues[1])!! }
        }
        return out
    }

    /** 按变量 `code` 交出的拒绝出口有几处;每处的取值来源都在 [dynamicSources] 里核对过。 */
    private val dynamicSites = 14

    /** 按变量交出的那几处,拒绝码从哪来(App 访问、预算、付款保护、被拒后换路、上面 val code 的那几处)。 */
    private fun dynamicSources(): Set<String> =
        ReplayRefusals.APP_ACCESS_CODES + PurchaseBudget.CODES + RefusedRoutes.RECORDED +
            PayStep.entries.flatMap { s -> listOf(PaySwitches(placeOrder = false), PaySwitches(advanceToPay = false), PaySwitches(false, false)).mapNotNull { it.stop(s) } } +
            assignedCodes()

    @Test fun everyCodeTheExecutorCanReturnIsRegistered() {
        val args = refusalArgs()
        val dynamic = args.count { it == "code" }
        assertEquals("ActionExecutor 新增了按变量交出的拒绝出口:把它可能给出的拒绝码在 ReplayRefusals 登记,并更新这里的计数和 dynamicSources",
            dynamicSites, dynamic)
        val fixed = args.filter { it != "code" }.map { e -> resolve(e) ?: error("拒绝出口的写法认不出:$e(用字面量或常量)") }
        val all = fixed.toSet() + dynamicSources()
        val missing = all.filterNot(ReplayRefusals::registered)
        assertTrue("这些拒绝码执行入口会给出,ReplayRefusals 没登记:$missing", missing.isEmpty())
    }

    @Test fun appAccessCodesTheCoreThrowsAreAllRegistered() {
        // 内核里抛 AppAccessDenied 的地方写的码都在应用访问那一组里
        val thrown = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> Regex("AppAccessDenied\\(\"([a-z_]+)\"").findAll(f.readText()).map { it.groupValues[1] } }.toSet() + AppAccessDenied.NOT_ALLOWED
        assertTrue(thrown.isNotEmpty())
        assertTrue("应用访问的码没登记:${thrown - ReplayRefusals.APP_ACCESS_CODES}", ReplayRefusals.APP_ACCESS_CODES.containsAll(thrown))
    }

    @Test fun groupedCodesKeepTheirHandling() {
        // 0.7.3.6 已有的几组照旧:开关已是目标算做到,确认类停在这步之前,其余交还(带不带码和以前一样)
        assertEquals(ReplayRefusals.Handling.AlreadyDone, ReplayRefusals.of(Refusals.SETTING_ALREADY))
        listOf("confirmation_required", "confirmation_mismatch").forEach { assertEquals(ReplayRefusals.Handling.Confirm, ReplayRefusals.of(it)) }
        listOf("guard_stopped", "guard_warning", "target_unresolved", Refusals.OWN_APP).forEach {
            assertEquals(false, (ReplayRefusals.of(it) as ReplayRefusals.Handling.HandBack).withCode)
        }
        (Refusals.SETTING_CODES + Refusals.ASK_FIRST_CODES + Refusals.HANDED_TO_MODEL + Refusals.TARGET_COVERED + "approval_unavailable").forEach {
            assertEquals(true, (ReplayRefusals.of(it) as ReplayRefusals.Handling.HandBack).withCode)
        }
    }

    @Test fun unregisteredCodeHandsBackWithItsCode() {
        val h = ReplayRefusals.of("some_future_refusal")
        assertEquals(ReplayRefusals.UNREGISTERED, h)
        assertTrue((h as ReplayRefusals.Handling.HandBack).withCode)
    }

    /** 以前没登记、会让回放抛 `unexpected refusal` 把任务弄崩的码(应用访问挡下):现在交还模型,带上码。 */
    @Test fun appAccessRefusalDuringReplayHandsBackInsteadOfCrashing() = runTest {
        val s = BlockAfterRead(Notes.screen())
        val sink = Events()
        val d = toolDispatcher(s).also { it.captureTargets = true }
        val executor = ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink))
        val out = Replayer(d, executor, gate = {}, sink = sink).run(RouteChoice(Notes.route(), listOf("今天天气不错")))
        assertTrue("$out", out is ReplayOutcome.Diverged)
        out as ReplayOutcome.Diverged
        assertEquals("app_blocked", out.error)
        assertTrue(out.expected, "App access" in out.expected)
        assertTrue(s.inner.taps.isEmpty())
        assertTrue(sink.all.filterIsInstance<RunEvent.Replay>().any { !it.matched })
    }

    /** 读屏照常,第一次读过之后再做的动作都被应用访问挡下(模拟回放途中 App 被禁用)。 */
    private class BlockAfterRead(val inner: PagedScreen) : ai.xianhuang.agent.core.uistate.ScreenPort by inner {
        private var armed = false
        override suspend fun snapshot(): ai.xianhuang.agent.core.uistate.ScreenSnapshot = inner.snapshot().also { armed = true }
        override suspend fun checkAppAccess() { if (armed) throw AppAccessDenied("app_blocked", "com.notes") }
    }
}
