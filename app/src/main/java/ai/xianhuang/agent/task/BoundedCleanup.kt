package ai.xianhuang.agent.task

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext
import ai.xianhuang.agent.core.agent.TaskState

/**
 * 任务收尾的每一步(还借来的页面、定屏上 App 的去留、关运行记录、还原静音、放屏……)都有上限:
 * 某一步卡住(内置助手的调用不返回、主线程忙)时不再等它,记一笔接着收尾,任务照样结束、名额照样放出来。
 *
 * 卡住的那一步放在单独的作用域里跑:阻塞的 binder 调用掐不断,超时后它在后台自己跑完,不挡收尾。
 * 调用方被取消也照样走完(收尾本身不可取消),和以前的 NonCancellable 一样。
 */
internal object BoundedCleanup {
    /** 每一步最多等这么久。 */
    const val STEP_TIMEOUT_MS = 10_000L

    private val detached = CoroutineScope(SupervisorJob())

    /**
     * 跑 [block],最多等 [timeoutMs];做完返回它的结果,抛错返回 null(收尾一步出错不影响后面几步),
     * 超时调 [onTimeout] 后返回 null。
     */
    suspend fun <T> step(
        name: String,
        context: CoroutineContext = Dispatchers.IO,
        timeoutMs: Long = STEP_TIMEOUT_MS,
        onTimeout: (String) -> Unit = {},
        block: suspend () -> T,
    ): T? = withContext(NonCancellable) {
        val work = detached.async(context) { runCatching { block() } }
        val done = withTimeoutOrNull(timeoutMs) { work.await() }
        if (done == null) {
            onTimeout(name)
            null
        } else done.getOrNull()
    }
}

/** 按了停止之后对「等用户」状态的处理:不再显示、不再发通知。纯函数,TaskRun 和测试共用。 */
internal object StopPolicy {
    /** 这个状态是在等用户回答、处理或确认(会弹「需要你回答/处理」)。 */
    fun awaitsUser(s: TaskState): Boolean =
        s is TaskState.WaitingInput || s is TaskState.WaitingTakeover || s is TaskState.WaitingConfirmation

    /** 按了停止后,收尾结束前,界面上的状态该不该换成「正在停止」。 */
    fun showStopping(s: TaskState): Boolean = awaitsUser(s) || s is TaskState.Held

    /** 循环发来的状态还往不往外发:按了停止后迟到的「等用户」不再发,横幅不会再弹回来。 */
    fun mayPublish(s: TaskState, stopPressed: Boolean): Boolean = !(stopPressed && awaitsUser(s))
}
