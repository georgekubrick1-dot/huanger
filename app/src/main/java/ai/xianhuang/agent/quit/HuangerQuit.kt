package ai.xianhuang.agent.quit

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.task.TriggerRuntime
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process

/**
 * 完全退出闲晃(复刻 Mika 3f34ad82 的 MikaQuit):用户滑掉界面、或进程被回收时,无障碍服务还开着,胶囊和后台任务一直在。
 * 用户在设置里明确点「完全退出」时:记下退出标记、收起胶囊(胶囊模式按 Off 算)、停掉正在跑的任务和前台服务、撤掉定时的系统闹钟、
 * 收掉通知,最后结束进程。无障碍服务本身不关(那是用户的系统设置);系统把它重新绑起来时按退出标记安静待着,
 * 不画胶囊、不触发定时、不把内置助手拉起来,直到用户自己打开闲晃([resume])。
 */
object HuangerQuit {
    private val handler = Handler(Looper.getMainLooper())
    private var exit: Runnable? = null

    fun quit(context: Context) {
        val app = context.applicationContext as HuangerApp
        FeatureFlags.get(app).setQuitRequested(true)
        runCatching { TriggerRuntime.suspendAlarms(app) }
        // 正在跑的任务都停掉(各自收尾、写进对话)
        runCatching { app.taskState.runs.value.forEach { TaskService.cancel(app, it.key) } }
        exit?.let(handler::removeCallbacks)
        val r = Runnable {
            exit = null
            runCatching { app.stopService(Intent(app, TaskService::class.java)) }
            runCatching { app.stopService(Intent(app, ai.xianhuang.agent.sandbox.SandboxService::class.java)) }
            runCatching { app.getSystemService(NotificationManager::class.java)?.cancelAll() }
            Process.killProcess(Process.myPid())
        }
        exit = r
        (context as? Activity)?.finishAndRemoveTask()
        // 给任务收尾、写对话留一点时间;用户看上去是点了就退
        handler.postDelayed(r, EXIT_DELAY_MS)
    }

    /** 用户又打开了闲晃:清掉退出标记,胶囊、定时、助手照常。 */
    fun resume(context: Context) {
        exit?.let(handler::removeCallbacks)
        exit = null
        val flags = FeatureFlags.get(context)
        if (!flags.quitRequested()) return
        flags.setQuitRequested(false)
        runCatching { TriggerRuntime.rearm(context) }
    }

    private const val EXIT_DELAY_MS = 1_200L
}
