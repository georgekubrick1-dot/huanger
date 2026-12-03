package ai.xianhuang.agent.cap.phone.shell

import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.execution
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Production executor on a real device. A regression is stopped before any payment intent reaches Android. */
@RunWith(AndroidJUnit4::class)
class PaymentDispatchDeviceTest {
    @Test fun wechatPayIsRefusedBeforePlatformDispatchForEveryOrigin() = runBlocking {
        val shell = DeviceSupport.shell()
        val main = shell.topTaskId(0)
        val agent = DeviceSupport.newAgent()
        var platformAttempts = 0
        try {
            val screen = object : ScreenPort by agent.screen {
                override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult {
                    platformAttempts++
                    error("payment link reached platform seam; intentionally not launched")
                }
            }
            val tools = toolDispatcher(screen, deepLinks = true)
            val recorder = ActionRecorder(object : RunSink { override fun event(e: RunEvent) = Unit })
            val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
            var blocked = 0
            for (uri in listOf("weixin://wap/pay?prepayid=nonpaying-device-test", "weixin://dl/pay", "wx123abc://pay/")) {
                for (origin in listOf(Origin.Model(1), Origin.Batch(1), Origin.Script(1), Origin.Replay)) {
                    val outcome = executor.run(Part.ToolCall("pay-$blocked", "phone_open_link", """{"uri":"$uri"}"""), origin)
                    assertTrue(outcome.toString(), outcome is ActionOutcome.Refused)
                    assertTrue(outcome.execution().content.toString(), outcome.execution().content.toString().contains("payment_auth_required"))
                    assertEquals(0, platformAttempts)
                    assertEquals("main task changed", main, shell.topTaskId(0))
                    blocked++
                }
            }
            println("PHONE_PAYMENT blocked=$blocked platformAttempts=$platformAttempts realPaymentAttempted=false mainTaskUnchanged=true")
        } finally { agent.release() }
    }
}
