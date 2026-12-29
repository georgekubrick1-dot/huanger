package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.model.ModelError
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工具抛的异常按类别给模型的说法:只有系统拒了权限才提系统设置。 */
class ToolErrorsTest {
    private fun msg(e: Throwable) = ToolErrors.failure("phone_back", e).content["message"]!!.jsonPrimitive.content
    private fun category(e: Throwable) = ToolErrors.failure("phone_back", e).content["category"]!!.jsonPrimitive.content

    @Test fun classifies() {
        assertEquals(ToolErrorKind.Retryable, ToolErrors.kind(java.io.IOException("reset")))
        assertEquals(ToolErrorKind.Retryable, ToolErrors.kind(java.net.SocketTimeoutException()))
        assertEquals(ToolErrorKind.Retryable, ToolErrors.kind(ModelError.Server(503)))
        assertEquals(ToolErrorKind.Refused, ToolErrors.kind(ModelError.PolicyRefused("service_paused", "暂停")))
        assertEquals(ToolErrorKind.Permission, ToolErrors.kind(SecurityException("x")))
        assertEquals(ToolErrorKind.Internal, ToolErrors.kind(IllegalStateException("boom")))
        assertEquals(ToolErrorKind.Internal, ToolErrors.kind(NullPointerException()))
    }

    @Test fun internalErrorIsNotBlamedOnSettings() {
        val m = msg(IllegalStateException("boom"))
        assertTrue(m, m.startsWith("phone_back failed: boom."))
        assertTrue(m, "internal error in 晃儿" in m && "not a problem with the phone's settings or permissions" in m && "Do not tell" !in m)
        assertEquals("internal", category(IllegalStateException("boom")))
        assertEquals(JsonPrimitive(true), ToolErrors.failure("t", IllegalStateException()).content["recoverable"])
    }

    @Test fun retryableSaysRetry() {
        val m = msg(java.io.IOException("timeout"))
        assertTrue(m, "one retry often works" in m && "not a phone settings problem" in m)
        assertEquals("retryable", category(java.io.IOException()))
    }

    @Test fun refusalQuotesTheServiceAndIsNotRecoverable() {
        val e = ModelError.PolicyRefused("upgrade_required", "请升级到最新版")
        val r = ToolErrors.failure("t", e).content
        assertTrue(r["message"]!!.jsonPrimitive.content.contains("请升级到最新版"))
        assertEquals(JsonPrimitive(false), r["recoverable"])
        assertEquals("refused", category(e))
    }

    @Test fun permissionNamesThePermission() {
        val e = SecurityException("Permission Denial: requires android.permission.READ_CALENDAR")
        assertEquals("READ_CALENDAR", ToolErrors.permission(e))
        val m = msg(e)
        assertTrue(m, "(READ_CALENDAR)" in m && "system settings" in m)
        assertEquals("permission", category(e))
        assertFalse(msg(IllegalStateException("x")).contains("Only in this case"))
    }

    /**
     * 0.6.14 RC1 K12s s1_fail:无线调试没开、手机助手没起时,比价工具开副屏前接手机抛的异常被当成晃儿内部错误
     * (「internal error in 晃儿, not a problem with the phone's settings」),正好和事实相反。改成 phone_unavailable,带上怎么弄好。
     */
    @Test fun phoneNotReadyIsPhoneUnavailableWithTheFix() {
        val hint = "手机操作还没准备好:请在闲晃里完成「设置手机操作」。网页和文件类的事不受影响。"
        val r = ToolErrors.failure("phone_parallel_compare", PhoneNotReady(hint)).content
        assertEquals(ToolErrorKind.PhoneUnavailable, ToolErrors.kind(PhoneNotReady(hint)))
        assertEquals("phone_unavailable", r["error"]!!.jsonPrimitive.content)
        assertEquals("phone_unavailable", r["category"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(true), r["recoverable"])
        val m = r["message"]!!.jsonPrimitive.content
        assertTrue(m, m.startsWith(FAILURE_MESSAGES.getValue("phone_unavailable")) && m.endsWith(hint))
        assertFalse(m, "internal error" in m)
        // 子类(宿主的 PhoneUnavailable)同样归类
        assertEquals("phone_unavailable", ToolErrors.failure("t", object : PhoneNotReady("x") {}).content["error"]!!.jsonPrimitive.content)
    }

    // 用户在询问卡上点了「这次不用」(0.7.2.7):报 phone_declined,说明里不再让模型追问开没开通
    @Test fun declinedPhoneUseDoesNotAskAgain() {
        val r = ToolErrors.failure("phone_launch_app", PhoneNotReady("用户这次选择不开通手机操作。", declined = true))
        assertEquals("phone_declined", r.content["error"]!!.jsonPrimitive.content)
        val m = msg(PhoneNotReady("x", declined = true))
        // F5 B1:事实句(这次任务不用手机、别的路照常),「别再问」挪进技能 task-rules
        assertTrue(m, "this task does not operate phone apps" in m && "Other routes are unaffected" in m)
        assertFalse(m, "Do not ask again" in m || "do not raise an ask_user" in m)
        assertTrue(java.io.File("src/main/resources/skills/task-rules/SKILL.md").readText().contains("Declined phone control: do not ask about it again."))
        assertFalse(m, "已开启，继续" in m)
        assertEquals("phone_unavailable", ToolErrors.failure("phone_launch_app", PhoneNotReady("x")).content["error"]!!.jsonPrimitive.content)
    }
}
