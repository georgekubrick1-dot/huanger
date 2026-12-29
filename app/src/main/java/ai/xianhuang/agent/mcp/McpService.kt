package ai.xianhuang.agent.mcp

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.task.TaskService

/**
 * 电脑连接打开期间的前台服务:只为让进程在后台活着、端口一直开着;收到的任务照旧交给 [TaskService] 去跑。
 * 任务服务没任务时会自己退出,所以监听不放在它里面。常驻通知上能直接关掉电脑连接(两种都关)。
 * 被系统回收后会重建(START_STICKY);开关都关了就当场退出。
 *
 * 电脑经 USB 调试打开、关掉 USB 方式也是起这个服务:清单里它对外开放,但要求调用方持有
 * INTERACT_ACROSS_USERS_FULL。这个权限 shell 有,普通 App 拿不到(只给系统签名和安装器,adb 也授不了),
 * 所以只有 `adb shell am start-foreground-service` 这样以 shell 身份发起的才起得了;Huanger 自己起不受限。
 * 以前台服务的方式起:安卓 12 起后台的 App 一般不能自己开前台服务,但由 shell 发起的启动不在此限。
 */
class McpService : Service() {
    private val runtime get() = (application as HuangerApp).mcp

    override fun onBind(intent: Intent?): IBinder? = null

    /** 最近处理到的那次启动;停服务只停到它为止,后面还有没处理的启动就由那一次自己判断。 */
    @Volatile private var handledStart = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService 之后必须几秒内进前台,不能等个人数据、不能等设置读完:先用不依赖设置的通知进前台,
        // 之后要退出就退出。系统不让进前台时就此退出,不让进程崩
        TaskService.ensureChannels(this)
        val foreground = runCatching { enterForeground(notification(ready = false)) }
            .onFailure { Log.w("HuangerMcp", "computer access service could not enter the foreground", it) }.isSuccess
        // 系统重建本服务时个人数据(设置)还在后台解开:做完再按同一个 intent 处理
        if (!ai.xianhuang.agent.account.AccountData.ready) {
            ai.xianhuang.agent.account.AccountData.whenReadyOnMain { onStartCommand(intent, flags, startId) }
            return START_NOT_STICKY
        }
        handledStart = startId
        running = this
        val quitting = FeatureFlags.get(this).quitRequested()
        // 只给开了开发者模式的畅享会员:没资格时电脑经 adb 发来的 USB_ON 也不开,原因写进 mcp-usb.json 和日志
        val allowed = runCatching { runtime.allowed() }.getOrDefault(false)
        if (!allowed) {
            Log.w("HuangerMcp", "computer access refused (action=${intent?.action}): $REFUSED_REASON")
            runCatching { runtime.usb.disable() }
            if (intent?.action == McpModes.ACTION_USB_ON) runCatching { runtime.writeRefusal(REFUSED_REASON) }
        }
        val applied = allowed && !quitting && runCatching { McpModes.apply(intent?.action, runtime.settings, runtime.usb, runtime.relaySettings) }
            .onFailure { Log.w("HuangerMcp", "could not update computer access settings", it) }.isSuccess
        val ready = foreground && !FeatureFlags.get(this).quitRequested() && applied && runCatching { runtime.sync() }
            .onFailure { Log.w("HuangerMcp", "could not start computer access", it) }.getOrDefault(false)
        if (!ready) {
            runtime.stopServer()
            if (allowed) runtime.usb.unpublish()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        // 真的开着了:换成写明哪种方式、哪个端口的通知
        runCatching { enterForeground(notification(ready = true)) }
        return START_STICKY
    }

    private fun enterForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    override fun onDestroy() {
        if (running === this) running = null
        runtime.stopServer()
        super.onDestroy()
    }

    /** [ready] 为假时不读设置(个人数据可能还没解开),只写标题。 */
    private fun notification(ready: Boolean): Notification {
        val body = when {
            !ready -> null
            runtime.relaySettings.config.value.enabled -> R.string.relay_notif_body
            runtime.settings.enabled.value && runtime.usb.enabled.value -> R.string.mcp_notif_body_both
            runtime.usb.enabled.value -> R.string.mcp_notif_body_usb
            else -> R.string.mcp_notif_body
        }
        val open = TaskService.openApp(this)
        val off = PendingIntent.getService(this, 1, Intent(this, McpService::class.java).setAction(McpModes.ACTION_TURN_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, TaskService.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.mcp_notif_title))
            .setContentText(body?.let { tr(it, runtime.settings.port) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, tr(R.string.mcp_turn_off), off).build())
            .build()
    }

    companion object {
        @Volatile private var running: McpService? = null

        /** 开关都关了,停掉服务:只停已经处理过的启动。还没处理的那次会自己看到开关关着,进过前台后退出。 */
        fun stopHandled() { running?.let { it.stopSelfResult(it.handledStart) } }

        /** 和任务通知(槽位编号、结果编号段)错开。 */
        private const val NOTIFICATION_ID = 30_001
        const val REFUSED_REASON = "Computer access needs Developer mode turned on in Huanger settings, which is available to Premium members only."
    }
}
