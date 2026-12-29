package ai.xianhuang.agent.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationTargetException

/**
 * 按键注入的路由:解析到 Huanger 屏顶部任务的 uid 时走定向注入(直接投给那个窗口,不受全局输入焦点影响,
 * 否则返回键会被投到主屏焦点、副屏上的 App 收不到);解析不到时退回非定向注入。
 *
 * 修的是「返回键在副屏上不生效」:injectKey 之前从不解析目标 uid,一直走非定向注入(移植上游 Mika 1ec65f270)。
 */
class KeyInjectionRouteTest {
    @Test fun resolvesUidOnAndroid13Plus() {
        assertEquals(10086, ShellService.resolveTargetUid(sdkInt = 33, packageName = "com.foo", userId = 0) { _, _ -> 10086 })
        assertEquals(1010086, ShellService.resolveTargetUid(sdkInt = 35, packageName = "com.foo", userId = 10) { _, u -> u * 100_000 + 10086 })
    }

    @Test fun belowAndroid13HasNoTargetedRoute() {
        assertNull(ShellService.resolveTargetUid(sdkInt = 32, packageName = "com.foo", userId = 0) { _, _ -> 10086 })
    }

    @Test fun nullPackageHasNoTargetedRoute() {
        assertNull(ShellService.resolveTargetUid(sdkInt = 33, packageName = null, userId = 0) { _, _ -> 10086 })
    }

    @Test fun missingPackageHasNoTargetedRoute() {
        assertNull(ShellService.resolveTargetUid(sdkInt = 33, packageName = "com.foo", userId = 0) { _, _ -> -1 })
    }

    // 回退链:定向 → 非定向 → shell。按下没投出去才换通道;按下已送达只补抬起,不多按一次

    @Test fun targetedDownFailureFallsBackToUntargeted() {
        val log = mutableListOf<String>()
        val ok = ShellService.sendPair(
            down = { log += "to-down"; false },
            up = { log += "to-up"; true },
            fallback = {
                ShellService.sendPair({ log += "plain-down"; true }, { log += "plain-up"; true }) { log += "shell"; true }
            },
        )
        assertTrue(ok)
        assertEquals(listOf("to-down", "plain-down", "plain-up"), log)
    }

    @Test fun targetedDownDeliveredNeverReplaysThroughAnotherRoute() {
        val log = mutableListOf<String>()
        var ups = 0
        val ok = ShellService.sendPair(
            down = { log += "to-down"; true },
            up = { log += "to-up"; ++ups >= 2 },
            fallback = { log += "fallback"; true },
        )
        assertTrue(ok)
        assertEquals(listOf("to-down", "to-up", "to-up"), log)
        // 抬起两次都失败:报失败,也不重放
        val log2 = mutableListOf<String>()
        assertFalse(ShellService.sendPair({ log2 += "d"; true }, { log2 += "u"; false }) { log2 += "fallback"; true })
        assertEquals(listOf("d", "u", "u"), log2)
    }

    // 诊断日志:只记屏号、uid、通道、结果(移植上游 Mika cd578ebc1)
    @Test fun backDiagnosticNamesChannel() {
        assertEquals("injectKey BACK display=7 uid=10086 channel=targeted ok=true", KeyChannel.describe(7, 10086, KeyChannel.TARGETED, true))
        assertEquals("injectKey BACK display=7 uid=- channel=shell ok=false", KeyChannel.describe(7, null, KeyChannel.SHELL, false))
    }

    /** 缺 INJECT_EVENTS 时系统抛 SecurityException,反射调用会包一层(移植 Mika #1213);别的失败不算被拒。 */
    @Test fun permissionDenialIsRecognisedThroughReflectionWrapping() {
        val denied = SecurityException("Injecting input events requires the caller to have the INJECT_EVENTS permission.")
        assertTrue(ShellService.deniedByPermission(InvocationTargetException(denied)))
        assertTrue(ShellService.deniedByPermission(denied))
        assertFalse(ShellService.deniedByPermission(InvocationTargetException(IllegalArgumentException())))
        assertFalse(ShellService.deniedByPermission(NoSuchMethodException("injectInputEvent")))
    }
}
