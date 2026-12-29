package ai.xianhuang.agent

import ai.xianhuang.agent.capsule.CapsuleMode
import ai.xianhuang.agent.settings.FeatureFlags
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Compose 界面测试期间把悬浮胶囊关掉,结束后恢复原设置。
 *
 * 测试进程就是 App 进程:无障碍服务开着时,`HuangerApp` 启动的胶囊会在测试 Activity 停下(收尾、换下一项)时
 * 加上自己的浮层窗口(`OverlayHost`,几个 `ComposeView`)。这些根是在 compose 测试环境里挂上窗口的,
 * 会被测试注册表收进去;框架收尾时在**仪器线程**推进挂着的那一帧(`TestMonotonicFrameClock.performFrame`
 * → `measureAndLayoutForTest`),与主线程对同一个浮层窗口的 `ViewRootImpl.performTraversals` 并发,偶发抛
 * `performMeasureAndLayout called during measure layout` / `updateRootConstraints called while measuring`。
 * 是否出现取决于胶囊能不能在这台机上加上浮层(无障碍服务在连、胶囊开着),所以只在部分设备上偶发。
 *
 * 这里只改测试环境:不碰断言,不重试。需排在 compose 规则之外:`@get:Rule(order = Int.MIN_VALUE)`。
 */
class NoCapsuleOverlay : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val inst = InstrumentationRegistry.getInstrumentation()
            val app = inst.targetContext.applicationContext as HuangerApp
            val flags = FeatureFlags.get(app)
            val prior = flags.capsuleMode()
            if (prior == CapsuleMode.Off) return base.evaluate()
            flags.setCapsuleMode(CapsuleMode.Off)
            try {
                // 设置变更经主线程监听送到胶囊,胶囊在主线程把窗口拆掉;连着两次主线程空闲时都没在显示才开始
                val deadline = SystemClock.uptimeMillis() + 5_000
                var quiet = 0
                while (quiet < 2) {
                    inst.waitForIdleSync()
                    quiet = if (app.capsule.showing.value) 0 else quiet + 1
                    check(SystemClock.uptimeMillis() < deadline) { "capsule overlay still showing after turning it off" }
                    if (quiet < 2) SystemClock.sleep(50)
                }
                base.evaluate()
            } finally {
                flags.setCapsuleMode(prior)
            }
        }
    }
}
