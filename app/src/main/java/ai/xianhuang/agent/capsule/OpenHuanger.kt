package ai.xianhuang.agent.capsule

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 悬浮大窗 / 胶囊上的「回到闲晃」:把 Huanger 拉到前台,拉上来为止(0.7.1,r2-chat 问题 1:vivo 上 3 次里 2 次没拉起)。
 *
 * 为什么一次不够:用户按了 Home 回桌面后,系统有约 5 秒的「切换应用保护」(stop app switches),这期间后台进程起的
 * Activity 会被延后甚至丢掉(vivo / 部分 OEM 直接丢);我们在后台(只有无障碍浮层)时还受「后台启动 Activity」限制。
 * 回桌面后马上点胶囊、点「回到闲晃」正好落在这段时间里,所以第一次常常没反应,隔几秒再点就好了。
 *
 * 做法:每次都按下面的顺序试([launch] 的一次尝试,见 [androidLaunch]):
 * 1. 已有 Huanger 的任务栈时先 `AppTask.moveToFront()`(把已有的对话页整栈拉回,不新建);
 * 2. 用 PendingIntent 发出打开对话的 Intent,安卓 14 起明说允许从后台启动(`MODE_BACKGROUND_ACTIVITY_START_ALLOWED`);
 * 3. 都不行再退回普通 `startActivity`。
 * 然后看 [visible](Huanger 有 Activity 起来了,见 [AppForeground]):在 [RETRY_MS] 各个时刻还没起来就再试一次,
 * 总共覆盖过那 5 秒;起来了就停。连点几次只留最后一次的那一串。纯逻辑部分单测见 OpenHuangerTest。
 */
internal class OpenHuanger(
    private val scope: CoroutineScope,
    private val visible: StateFlow<Boolean>,
    /** 试一次拉起;[attempt] 从 0 数。返回这一次有没有发出去(没发出去也照样等下一次重试)。 */
    private val launch: (attempt: Int) -> Boolean,
    private val retryMs: List<Long> = RETRY_MS,
) {
    private var job: Job? = null

    /** 拉起 Huanger;返回这一串尝试的 Job(测试用)。 */
    fun open(): Job {
        job?.cancel()
        // 已经在前台(从对话页里点的):照常发一次,让它切到那个对话,不重试
        val alreadyVisible = visible.value
        return scope.launch {
            launch(0)
            if (alreadyVisible) return@launch
            for ((i, wait) in retryMs.withIndex()) {
                if (withTimeoutOrNull(wait) { visible.first { it } } != null) return@launch
                launch(i + 1)
            }
        }.also { job = it }
    }

    companion object {
        private const val TAG = "OpenHuanger"

        /**
         * 每一次尝试之后最多等多久看它起没起来,再试下一次。加起来约 6.6 秒,盖过系统回桌面后约 5 秒的切换保护;
         * 第一段短一点,正常情况下几百毫秒就起来了,不会多发。
         */
        val RETRY_MS = listOf(700L, 1_200L, 1_700L, 3_000L)

        /** 真机上的一次尝试(见类说明的 1~3)。[intent] 是打开对话的那个(TaskService.openAppIntent)。 */
        fun androidLaunch(context: Context, intent: Intent, attempt: Int): Boolean {
            val moved = runCatching {
                val am = context.getSystemService(ActivityManager::class.java)
                val task = am?.appTasks?.firstOrNull { t -> runCatching { t.taskInfo }.getOrNull()?.let { it.numActivities > 0 } == true }
                task?.moveToFront()
                task != null
            }.onFailure { Log.w(TAG, "moveToFront failed (attempt $attempt)", it) }.getOrDefault(false)
            val sent = runCatching {
                val pi = PendingIntent.getActivity(context, REQUEST_CODE, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val options = ActivityOptions.makeBasic()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                }
                pi.send(context, 0, null, null, null, null, options.toBundle())
                true
            }.onFailure { Log.w(TAG, "PendingIntent send failed (attempt $attempt)", it) }.getOrDefault(false)
            if (sent) return true
            return runCatching { context.startActivity(intent); true }
                .onFailure { Log.w(TAG, "startActivity failed (attempt $attempt)", it) }.getOrDefault(moved)
        }

        private const val REQUEST_CODE = 0x0B4C
    }
}
