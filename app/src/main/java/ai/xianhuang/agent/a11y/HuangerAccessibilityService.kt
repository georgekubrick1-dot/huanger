package ai.xianhuang.agent.a11y

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.cap.phone.a11y.ScreenAccessibility
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import android.util.Log

/** 系统按这个全名找 Huanger 的无障碍服务(清单、系统设置里存的就是它);实现在手机能力里。 */
class HuangerAccessibilityService : ScreenAccessibility() {
    /**
     * 用户在系统设置里关掉了闲晃的无障碍(0.7.0.1 引导里那句「晃儿会立刻停止」):正在跑的任务全部停下,
     * 走和通知栏「停止」、退出闲晃同一条 [ai.xianhuang.agent.task.TaskService.cancel]。
     * 只在设置里确实关掉时停;系统临时解绑、重启服务时设置里仍开着,不停。
     */
    override fun onUnbind(intent: Intent?): Boolean {
        val app = application as? HuangerApp
        val me = ComponentName(this, HuangerAccessibilityService::class.java)
        // 闲晃自己为修假连接把服务去掉再加回时(见 ScreenAccessibility.expectSelfRestart)不是用户关的,不停
        if (app != null && !selfRestarting() && A11yOffStop.turnedOff(enabledList(), me.packageName, me.className)) {
            Log.i(TAG, "accessibility turned off in settings: stopping running tasks")
            runCatching { A11yOffStop.stopAll(app) }
        }
        return super.onUnbind(intent)
    }

    private fun enabledList(): String? = runCatching { Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) }.getOrNull()

    private companion object { const val TAG = "HuangerA11y" }
}

/** 无障碍被关掉时停任务:判断是纯函数,单测直接测。 */
internal object A11yOffStop {
    /** 设置里已开的服务列表(`包名/类名`,类名可写成 `.短名`,冒号隔开)里没有 [pkg]/[cls] 了。 */
    fun turnedOff(enabled: String?, pkg: String, cls: String): Boolean = enabled.orEmpty().split(':').none { entry ->
        val (p, c) = entry.trim().split('/', limit = 2).takeIf { it.size == 2 } ?: return@none false
        p == pkg && (if (c.startsWith(".")) pkg + c else c) == cls
    }

    fun stopAll(app: HuangerApp) {
        app.taskState.runs.value.forEach { ai.xianhuang.agent.task.TaskService.cancel(app, it.key) }
    }
}
