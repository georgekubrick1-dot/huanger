package ai.xianhuang.agent.setup

import ai.xianhuang.agent.cap.phone.setup.BootRestoreHandler
import ai.xianhuang.agent.task.TriggerRuntime
import android.content.Context
import android.content.Intent
import android.app.AlarmManager

/** 开机广播的入口:清单里登记的是这个全名;实现在手机能力里。 */
class BootRestoreReceiver : BootRestoreHandler() {
    override fun onReceive(context: Context, intent: Intent) {
        // 启动时个人数据(定时任务、设置)还在后台解开:后台等它做完(最多 9 秒)再回主线程处理,不读到解了一半的文件
        if (!ai.xianhuang.agent.account.AccountData.ready) {
            val pending = goAsync()
            val app = context.applicationContext
            Thread({
                val ok = ai.xianhuang.agent.account.AccountData.await(9_000)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    try { if (ok) handle(app, intent) else android.util.Log.w("BootRestore", "account data not ready; ${intent.action} skipped") }
                    finally { pending.finish() }
                }
            }, "boot-restore-wait").start()
            return
        }
        handle(context, intent)
    }

    private fun handle(context: Context, intent: Intent) {
        // 还没同意隐私政策(全新安装、或覆盖安装后还没点同意):开机、更新后什么都不自动恢复,同意后打开 App 时按原设置起(见 PrivacyGate)
        if (!ai.xianhuang.agent.account.PrivacyGate.granted(context)) {
            android.util.Log.i("BootRestore", "privacy policy not agreed yet; ${intent.action} skipped")
            return
        }
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_TIME_CHANGED ||
            intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ||
            intent.action == Intent.ACTION_TIMEZONE_CHANGED) TriggerRuntime.rearm(context)
        // 换了时区:跟随设备时区的当地时间计划立刻按新时区重算(内部会重新布置闹钟),显式钉了其他时区的不动
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) TriggerRuntime.syncTimeZone(context)
        // 开机时局域网那种电脑连接开着就重新监听(USB 那种不跨重启:换了开机编号,这里已按关着算,上次的连接信息也清掉)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) (context.applicationContext as ai.xianhuang.agent.HuangerApp).mcp.ensureRunning()
    }
}
