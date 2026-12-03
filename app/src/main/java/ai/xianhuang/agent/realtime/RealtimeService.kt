package ai.xianhuang.agent.realtime

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.TaskService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log

/**
 * 登录期间常驻的前台服务:只为让进程在后台活着,WebSocket 与 JuggleIM 接收通道才不断(连接本身在 [RealtimeHub],
 * 跟进程走,服务起不来时 App 在前台照样连着)。登录后起、退出登录停;被系统回收后重建(START_STICKY)。
 *
 * 不复用 [TaskService]:那个服务没任务就自己退出,通知槽位与任务进度绑在一起;这里要的是一直开着、安静的一条。
 * 前台服务类型用 specialUse(和电脑连接同理):dataSync 在安卓 15 起每天累计只给 6 小时,到点被系统停掉,不适合常驻。
 * 类型和清单里 `android:foregroundServiceType="specialUse"` 必须一致(见 [FGS_TYPE])。
 *
 * 0.7.1.2:onCreate 第一件事就 startForeground,任何别的(取 Hub、连接)都在它之后;能不能起由 [RealtimeServiceGate] 管,
 * 后台、插桩/评测进程不再调 startForegroundService(之前在后台被拉起时会 am_anr → bg anr 被杀)。
 */
class RealtimeService : Service() {
    private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        inForeground = enterForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 被 START_STICKY 重建时 onCreate 也会再跑;保险起见没进前台就再试一次(仍在最前面)
        if (!inForeground) inForeground = enterForeground()
        // 系统重建本服务时个人数据还在后台解开:先停掉,做完后 App 启动流程会再起它(realtime.start)
        if (!ai.xianhuang.agent.account.AccountData.ready) {
            if (inForeground) stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
            stopSelf()
            return START_NOT_STICKY
        }
        val hub = (application as HuangerApp).realtime
        // 没能进前台(安卓 12 起后台被拒),或退出登录了(或系统重建时已没有登录态):不留着
        if (!inForeground || !hub.signedIn) {
            if (!inForeground) gate.onLaunchRejected() else gate.onServiceGone()
            if (inForeground) stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
            stopSelf()
            return START_NOT_STICKY
        }
        hub.ensureConnected()
        return START_STICKY
    }

    override fun onDestroy() {
        gate.onServiceGone()
        super.onDestroy()
    }

    /** 建频道 + startForeground,都是轻量的同步调用;失败(ForegroundServiceStartNotAllowedException 等)返回 false。 */
    private fun enterForeground(): Boolean = runCatching {
        ensureChannel(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification(), FGS_TYPE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        gate.onEnteredForeground()
    }.onFailure { Log.w(TAG, "realtime service could not enter the foreground", it) }.isSuccess

    private fun notification(): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(tr(R.string.realtime_notif_title))
        .setContentText(tr(R.string.realtime_notif_body))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setContentIntent(TaskService.openApp(this))
        .build()

    companion object {
        private const val TAG = "HuangerRealtime"
        /** 安静的常驻通知频道(最低重要程度,不响不弹)。 */
        const val CHANNEL = "realtime_connection"
        /** 和任务通知、电脑连接(30_001)错开。 */
        private const val NOTIFICATION_ID = 30_101
        /** 和清单 foregroundServiceType="specialUse" 一致(RealtimeServiceManifestTest 核对)。 */
        const val FGS_TYPE = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE

        /** 进程级的启停判断;插桩/评测进程由 [HuangerApp] 在启动时标出。 */
        @Volatile var gate = RealtimeServiceGate(Build.VERSION.SDK_INT, instrumented = false)
            internal set

        fun ensureChannel(context: Context) {
            val ch = NotificationChannel(CHANNEL, tr(R.string.realtime_channel), NotificationManager.IMPORTANCE_MIN)
            ch.description = tr(R.string.realtime_channel_desc)
            ch.setShowBadge(false)
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }

        /** 插桩 / 评测进程:实时服务一律不自动起。 */
        fun markInstrumented() {
            gate = RealtimeServiceGate(Build.VERSION.SDK_INT, instrumented = true)
        }

        /**
         * 登录着且允许时才 startForegroundService:安卓 12 起 App 不在前台就不调,记下等界面回到前台
         * ([RealtimeHub.onAppForeground])再起;系统仍拒绝(ForegroundServiceStartNotAllowedException)同样等前台。
         */
        fun start(context: Context, signedIn: Boolean, appVisible: Boolean) {
            when (gate.decideStart(signedIn, appVisible)) {
                RealtimeServiceGate.Start.Launch -> runCatching {
                    context.startForegroundService(Intent(context, RealtimeService::class.java))
                }.onFailure {
                    gate.onLaunchRejected()
                    Log.w(TAG, "could not start realtime service; will retry when the app is in the foreground", it)
                }
                RealtimeServiceGate.Start.WaitForeground -> Log.i(TAG, "app in background: realtime service waits for the foreground")
                RealtimeServiceGate.Start.Never -> Unit
            }
        }

        fun stop(context: Context) {
            when (gate.decideStop()) {
                // 已请求起、还没进前台:stopService 会让系统判 did-not-call-startForeground;服务进前台后见没登录会自己退
                RealtimeServiceGate.Stop.LetServiceExit -> Unit
                RealtimeServiceGate.Stop.StopNow -> runCatching { context.stopService(Intent(context, RealtimeService::class.java)) }
                RealtimeServiceGate.Stop.Nothing -> Unit
            }
        }
    }
}
