package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.vault.VaultPort
import ai.xianhuang.agent.core.vault.VaultSave
import ai.xianhuang.agent.core.vault.VaultSaveRequest
import ai.xianhuang.agent.core.vault.VaultUnlock
import ai.xianhuang.agent.core.vault.VaultUseRequest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0729 r2c B3(7603 vivo 航旅纵横):登录墙上没先查密码箱,就去点「支付宝快捷登录」「同意并登录」,最后靠登录先问卡兜住。
 * 现在登录先问命中时,密码箱里有条目就先不点、不弹卡,把条目名交给模型用 phone_vault_fill(每个 App 提醒一次);
 * 密码箱是空的、或不是用户当面发起的运行,照旧先问。
 */
class LoginVaultFirstTest {
    private val wall = ScreenSnapshot("s1", "com.umetrip.android.msky.app", listOf(
        UiElement("@e1", "TextView", "温馨提示：我已阅读并同意《航旅纵横用户协议》", 500, 400, listOf(100, 380, 900, 420), null, false, false, false),
        UiElement("@e2", "Button", "同意并登录", 500, 600, listOf(200, 570, 800, 630), null, true, false, false),
    ), 1080, 2400)

    private class Phone(val snap: ScreenSnapshot) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        override suspend fun snapshot() = snap
        override suspend fun peek() = snap
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    }

    private class Vault(val names: List<String>) : VaultPort {
        override suspend fun entries() = names
        override suspend fun save(request: VaultSaveRequest): VaultSave = VaultSave.Saved(false)
        override suspend fun unlock(request: VaultUseRequest): VaultUnlock = VaultUnlock.Declined
    }

    private class Cards : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return AskFirstChoice.Deny }
    }

    private var n = 0
    private suspend fun tapLogin(entries: List<String>?, origin: RunOrigin = RunOrigin.Ui, attendance: Attendance = Attendance.Present,
        times: Int = 1): Triple<List<String?>, Cards, Phone> {
        val phone = Phone(wall)
        val prov = RunProvenance(origin, attendance)
        val spec = RunSpec(RunId("r"), "帮我查一下航旅纵横里我的会员里程还有多少", "t", provenance = prov)
        val tools = toolDispatcher(phone, conversationId = "c", runSpec = spec, vault = entries?.let(::Vault),
            utterances = UserUtterances().apply { add(spec.goal) })
        val cards = Cards()
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = prov, askFirstConfirm = cards, askFirstGrants = AskFirstGrants.NONE)
        val codes = (1..times).map {
            tools.execute(Part.ToolCall("o${++n}", "phone_observe", "{}"))
            when (val o = ex.run(Part.ToolCall("t${++n}", "phone_tap", """{"ref":"@e2","snapshotId":"s1"}"""), Origin.Model(n))) {
                is ActionOutcome.Refused -> o.code
                else -> (o.execution().content["error"] as? JsonPrimitive)?.content
            }
        }
        return Triple(codes, cards, phone)
    }

    @Test fun savedEntriesComeBeforeTheLoginCard() = runTest {
        val (codes, cards, phone) = tapLogin(listOf("航旅纵横登录密码"), times = 2)
        // 第一次:不点、不弹卡,提醒先用密码箱;同一 App 第二次:照旧先问(这里用户不允许)
        assertEquals(listOf(Refusals.LOGIN_VAULT_FIRST, Refusals.ASK_FIRST_DECLINED), codes)
        assertEquals(1, cards.asked.size)
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun messageNamesTheSavedEntries() {
        val hit = AskFirst.Hit(AskFirst.Kind.Login, "login:com.umetrip.android.msky.app", "同意并登录", items = listOf("号码 138****0104", "密码箱 航旅纵横登录密码"))
        val m = (Refusals.askFirst(Refusals.LOGIN_VAULT_FIRST, hit)["message"] as JsonPrimitive).content
        assertTrue(m, m.contains("航旅纵横登录密码") && m.contains("phone_vault_fill") && !m.contains("138"))
    }

    @Test fun emptyOrUnavailableVaultAsksAsBefore() = runTest {
        for ((entries, origin, attendance) in listOf(
            Triple(emptyList<String>(), RunOrigin.Ui, Attendance.Present),
            Triple(null, RunOrigin.Ui, Attendance.Present),
        )) {
            val (codes, cards, _) = tapLogin(entries, origin, attendance)
            assertEquals("$entries", listOf(Refusals.ASK_FIRST_DECLINED), codes)
            assertEquals(1, cards.asked.size)
        }
        // 无人值守(定时):密码箱用不了,照旧问不到人
        val (codes, cards, _) = tapLogin(listOf("航旅纵横登录密码"), RunOrigin.Trigger, Attendance.Unattended)
        assertEquals(listOf(Refusals.ASK_FIRST_UNAVAILABLE), codes)
        assertTrue(cards.asked.isEmpty())
    }
}
