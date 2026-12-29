package ai.xianhuang.agent.calls

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.TaskService
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * AI 电话期间的前台服务:撑住进程(锁屏、切到后台也不断),挂一条通知,上面有「接管」「挂断」。
 * 自己不做事:电话跑在 [CallRuntime] 里,这里看着它的 live,没有电话了就停。
 */
class CallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val calls get() = (application as HuangerApp).calls
    private var watch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TaskService.ensureChannels(this)
        val foreground = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification(calls.live.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification(calls.live.value))
            }
        }.onFailure { Log.w(TAG, "call service could not enter the foreground: ${it.javaClass.simpleName}") }.isSuccess
        when (intent?.action) {
            ACTION_HANGUP -> calls.requestStop("hangup")
            ACTION_TAKEOVER -> calls.requestStop("takeover")
        }
        if (!foreground || calls.live.value == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (watch == null) watch = scope.launch {
            calls.live.collect { live ->
                if (live == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(live)) }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun action(action: String, code: Int) = PendingIntent.getService(this, code,
        Intent(this, CallService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(live: CallRuntime.Live?): Notification {
        val text = when (live?.phase) {
            CallRuntime.Phase.Active -> tr(R.string.calls_notif_active)
            CallRuntime.Phase.Ending -> tr(R.string.calls_notif_ending)
            else -> tr(R.string.calls_notif_dialing)
        }
        val builder = Notification.Builder(this, TaskService.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.calls_notif_title, live?.number?.let(CallRuntime::maskNumber).orEmpty()))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(TaskService.openApp(this))
        if (live != null && live.phase != CallRuntime.Phase.Ending) {
            if (live.phase == CallRuntime.Phase.Active) {
                builder.addAction(Notification.Action.Builder(null, tr(R.string.calls_action_takeover), action(ACTION_TAKEOVER, 2)).build())
            }
            builder.addAction(Notification.Action.Builder(null, tr(R.string.calls_action_hangup), action(ACTION_HANGUP, 1)).build())
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "HgrCall"
        private const val ACTION_HANGUP = "ai.xianhuang.agent.calls.HANGUP"
        private const val ACTION_TAKEOVER = "ai.xianhuang.agent.calls.TAKEOVER"
        /** 和任务、登录、电脑连接的通知错开。 */
        private const val NOTIFICATION_ID = 30_004

        /** 开始拨号时调;开不了前台服务只记一笔,电话照打(少了锁屏时撑住进程的保护)。 */
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, CallService::class.java)) }
                .onFailure { Log.w(TAG, "call service not started: ${it.javaClass.simpleName}") }
        }
    }
}
