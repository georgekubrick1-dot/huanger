package ai.xianhuang.agent.cap.phone.setup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import ai.xianhuang.agent.cap.phone.PhoneServices
import kotlinx.coroutines.launch

/**
 * 开机广播:只有用户打开了「重启后自动恢复」、并且 Huanger 还拿着修改系统设置的授权时才动手,
 * 其余情况什么都不做(判断在 [BuiltinShellRecovery.restoreAfterBoot])。
 * 覆盖安装(更新)后的 MY_PACKAGE_REPLACED:马上重起手机助手(见 [BuiltinShellRecovery.restoreAfterUpdate]),
 * 不用等用户打开闲晃再重新设置。收到广播时进程已经起来,无障碍的自动修复也随进程启动开始看着。
 */
open class BootRestoreHandler : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val update = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && !update) return
        // 子类推迟处理时(BootRestoreReceiver 等个人数据就绪)广播句柄已被它拿走、由它结束,这里再拿是 null
        val pending: PendingResult? = goAsync()
        val phone = PhoneServices.of(context)
        phone.pairing.scope.launch {
            try {
                runCatching {
                    val outcome = if (update) phone.recovery.restoreAfterUpdate() else phone.recovery.restoreAfterBoot()
                    Log.i(TAG, "${intent.action}: restore outcome $outcome")
                }
            } finally {
                pending?.finish()
            }
        }
    }
}

private const val TAG = "BootRestore"
