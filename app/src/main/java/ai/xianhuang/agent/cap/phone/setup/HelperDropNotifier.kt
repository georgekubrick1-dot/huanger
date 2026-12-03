package ai.xianhuang.agent.cap.phone.setup

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.shell.BuiltinShellControl
import ai.xianhuang.agent.core.shell.HelperDropWatch
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.ui.MainActivity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 手机助手掉线后的系统通知(规则见 [HelperDropWatch])。闲晃在前台时界面横幅已经在说,不发;
 * 在别的 App 或锁屏时发一条「需要你处理」频道的通知,点开回闲晃;助手回来就撤掉。
 * 由 [BuiltinShellManager.start] 开始看,跟着进程走。
 */
class HelperDropNotifier(context: Context, private val control: BuiltinShellControl) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch {
            HelperDropWatch.run(
                status = control.status,
                foreground = { (app as? HuangerApp)?.foreground?.visible?.value == true },
                post = ::show,
                cancel = ::cancel,
            )
        }
    }

    private fun show(kind: HelperDropWatch.Kind) = runCatching {
        TaskService.ensureChannels(app)
        val text = tr(if (kind == HelperDropWatch.Kind.RunUsbCommand) R.string.helper_drop_usb_text else R.string.helper_drop_reconnect_text)
        val open = PendingIntent.getActivity(
            app, REQUEST_OPEN, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(app, TaskService.CHANNEL_ATTENTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.helper_drop_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        app.getSystemService(NotificationManager::class.java)?.notify(TAG, ID, n)
    }.onFailure { Log.w(TAG, "cannot post helper-drop notice", it) }

    private fun cancel() {
        app.getSystemService(NotificationManager::class.java)?.cancel(TAG, ID)
    }

    private companion object {
        const val TAG = "HuangerHelperDrop"
        const val ID = 4402
        const val REQUEST_OPEN = 0x4402
    }
}
