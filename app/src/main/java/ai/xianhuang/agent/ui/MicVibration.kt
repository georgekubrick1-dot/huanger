package ai.xianhuang.agent.ui

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 录音按钮的独立震动：不走 View 触感通道（haptic_feedback_enabled 关了也会震），也不修改全局设置。
 * 声明为「无障碍」用途：「触摸反馈」用途在系统触感开关关掉时会被压掉（小米实测 ignored_for_settings），
 * 未声明用途的震动又会被小米 HyperOS 等系统当成可屏蔽震动；无障碍用途两样都不受影响。
 * 时长从 35ms 加到 [TAP_MS]，线性马达较弱的机型也能感觉到。
 */
internal object MicVibration {
    /** 单点开始/停止、长按开始。 */
    const val TAP_MS = 45L
    /** 滑动进出取消/编辑区域，比开始轻一些。 */
    const val REGION_MS = 25L

    fun click(context: Context) = pulse(context, TAP_MS)

    fun region(context: Context) = pulse(context, REGION_MS)

    @Suppress("DEPRECATION")
    private fun vibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    @Suppress("DEPRECATION")
    private fun pulse(context: Context, ms: Long) {
        val vibrator = vibrator(context) ?: return
        if (!vibrator.hasVibrator()) return
        val effect = VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ACCESSIBILITY))
            } else {
                vibrator.vibrate(effect, AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
            }
        } catch (_: SecurityException) {
            // 无震动权限的受限设备不影响录音。
        }
    }
}
