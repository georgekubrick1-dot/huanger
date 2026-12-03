package ai.xianhuang.agent.cap.phone.display

import ai.xianhuang.agent.BuildConfig
import android.os.SystemClock

/**
 * 只在调试包里:让指定屏号的画面全黑,在模拟器上复现「虚拟屏只出黑帧」(反馈 XH2-005,vivo 上实测过)。
 * `adb shell setprop debug.huanger.black_display <屏号>` 打开,设成 -1 关掉。正式包里永远不生效。
 * 系统属性每秒最多读一次。
 */
internal object DebugBlackFrames {
    private const val PROP = "debug.huanger.black_display"
    @Volatile private var cached = -1
    @Volatile private var readAt = 0L

    fun active(displayId: Int): Boolean {
        if (!BuildConfig.DEBUG) return false
        val now = SystemClock.uptimeMillis()
        if (now - readAt > 1_000) {
            readAt = now
            cached = runCatching {
                Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
                    .invoke(null, PROP, "-1") as String
            }.getOrNull()?.trim()?.toIntOrNull() ?: -1
        }
        return cached >= 0 && cached == displayId
    }
}
