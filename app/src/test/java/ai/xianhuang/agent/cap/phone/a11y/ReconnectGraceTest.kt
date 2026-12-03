package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.action.DispatchCodes
import ai.xianhuang.agent.core.action.DispatchStopped
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * 无障碍服务断着时的动作。场景取自 0.7.2.1 Redmi 23124RN87C(Android 15,MIUI)11-22 07:23–07:25「看一遍设置各页」:
 * 回归脚本每隔两三秒跑一次 `uiautomator dump`,页面有动画时每次占满 10 秒,这 10 秒里闲晃的无障碍服务被系统停掉
 * (system_server 日志 07:23:30.607 注册、07:23:40.684 恢复,连着三次)。那段时间里「返回」「点击按钮·返回」「返回」
 * 三步全在投递前被拦成 dispatch_target_changed,第三段一结束(07:24:06.0)返回就成了(07:24:06.9)。
 */
class ReconnectGraceTest {
    private val target = DispatchTarget(55, 2640, "com.android.settings", 0, 7, null)

    /** 断着就等;等到了,动作照常绑目标、发出去。 */
    @Test fun aDisconnectedServiceIsAwaitedBeforeTheTargetIsBound() = runBlocking {
        var service: String? = null
        var waits = 0
        val grace = ReconnectGrace({ 0L })
        val got = grace.await({ service }) { waits++; service = "reconnected"; service }
        assertEquals("reconnected", got)
        assertEquals(1, waits)
        // 连着的时候不等
        assertEquals("reconnected", grace.await({ service }) { waits++; null })
        assertEquals(1, waits)
    }

    /** 一直连不回(用户真关了):只等一次,冷却期内的动作不再各等一遍;过了冷却期、或连回后再断,才再等。 */
    @Test fun aServiceThatStaysOffIsAwaitedOncePerCooldown() = runBlocking {
        var now = 1_000L
        var waits = 0
        var service: String? = null
        val grace = ReconnectGrace({ now }, cooldownMs = 60_000)
        repeat(3) { assertNull(grace.await({ service }) { waits++; null }); now += 5_000 }
        assertEquals(1, waits)
        now += 60_000
        assertNull(grace.await({ service }) { waits++; null })
        assertEquals(2, waits)
        service = "back"; assertEquals("back", grace.await({ service }) { waits++; null })
        service = null
        assertNull(grace.await({ service }) { waits++; null })
        assertEquals("连回过就清掉冷却,再断还会等", 3, waits)
    }

    /** 等了也没连回:照旧不投递,原因是无障碍断了,不是目标变了。 */
    @Test fun stillDisconnectedIsRefusedAsAccessibilityOffNotTargetChanged() = runBlocking {
        var sent = 0
        withContext(AndroidDispatchBoundary(null, offline = { true }) { null }) {
            assertEquals(DispatchCodes.ACCESSIBILITY_OFF, stopped { AndroidDispatchBoundary.check(); sent++ })
        }
        assertEquals(0, sent)
    }

    /** 绑好目标之后服务才断:下一次投递前认不出目标,同样拦下并说是无障碍断了。 */
    @Test fun aDisconnectAfterBindingStopsTheNextDispatchAsAccessibilityOff() = runBlocking {
        var observed: DispatchTarget? = target
        var off = false
        var sent = 0
        withContext(AndroidDispatchBoundary(target, offline = { off }) { observed }) {
            AndroidDispatchBoundary.check(); sent++
            observed = null; off = true
            assertEquals("dispatch_accessibility_off", stopped { AndroidDispatchBoundary.check(); sent++ })
        }
        assertEquals(1, sent)
    }

    /** 服务连着时的拦截一条不变:认不出目标、目标换了,都还是 dispatch_target_changed;服务断着但认得出别的目标也是。 */
    @Test fun everyOtherRefusalIsUnchanged() = runBlocking {
        withContext(AndroidDispatchBoundary(null, offline = { false }) { null }) {
            assertEquals("dispatch_target_changed", stopped { AndroidDispatchBoundary.check() })
        }
        withContext(AndroidDispatchBoundary(target, offline = { false }) { target.copy(window = 8) }) {
            assertEquals("dispatch_target_changed", stopped { AndroidDispatchBoundary.check() })
        }
        withContext(AndroidDispatchBoundary(target, offline = { true }) { target.copy(task = 9) }) {
            assertEquals("dispatch_target_changed", stopped { AndroidDispatchBoundary.check() })
        }
        // 没传「服务是否断着」的老调用方(启动时的选择器、双开返回)照旧
        withContext(AndroidDispatchBoundary(null) { null }) {
            assertEquals("dispatch_target_changed", stopped { AndroidDispatchBoundary.check() })
        }
    }

    private inline fun stopped(block: () -> Unit): String = try {
        block()
        fail("dispatch should stop")
        error("unreachable")
    } catch (e: DispatchStopped) { e.reason }
}
