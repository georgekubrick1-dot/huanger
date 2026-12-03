package ai.xianhuang.agent.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/**
 * 删掉对话会连带什么:有没有在跑或排队的任务(会被停掉),挂着几条未来的安排([FuturePlans]:定时任务、提醒、记下的事)。
 * 未来的安排默认保留,用户在确认框里选「一起删除」才删。批量删时两项按所有选中的对话合起来([plus])。
 */
data class DeleteImpact(val runningTask: Boolean, val futurePlans: Int) {
    operator fun plus(other: DeleteImpact) = DeleteImpact(runningTask || other.runningTask, futurePlans + other.futurePlans)

    companion object {
        val NONE = DeleteImpact(runningTask = false, futurePlans = 0)
    }
}

/**
 * 删掉一个对话:停掉它在跑、排队的任务并等它收尾(收尾时存进的那一轮也在删的范围里),
 * 然后删它的工作区(附件、用户发来的屏幕、任务写的文件)和对话记录。
 * 挂在它上面的未来安排默认保留(在安排页管理),下次触发会在原对话编号下重新留下结果;
 * 用户选了「一起删除」时先经 [removeFuturePlans] 删掉它们(定时任务从触发账本删掉并重排闹钟,记下的事从安排里删掉)。
 * 运行记录(运行统计用)是全局的,不删。
 */
class ConversationDeleter(
    private val store: ConversationStore,
    /** 有任务在跑或排队的对话。 */
    private val active: StateFlow<List<String>>,
    /** 停掉这个对话所有在跑、排队的任务。 */
    private val cancelTasks: (conversationId: String) -> Unit,
    /** 挂在这个对话上、还没过去的安排(见 [FuturePlans])。 */
    private val futurePlansOf: (conversationId: String) -> List<FuturePlan>,
    /** 删掉这几条安排:定时任务从触发账本删掉(连同闹钟),记下的事从安排里删掉。 */
    private val removePlans: (List<FuturePlan>) -> Unit,
    /** 删掉这个对话的工作区。 */
    private val deleteWorkspace: suspend (conversationId: String) -> Unit,
    /** 停任务后最多等它收尾这么久;过了照删。 */
    private val stopWaitMs: Long = 15_000,
    /** 读写定时任务和对话记录在哪儿做。 */
    private val io: CoroutineContext = Dispatchers.IO,
    private val forgetRemoteTasks: (String) -> Unit = {},
) {
    fun impact(conversationId: String): DeleteImpact =
        DeleteImpact(conversationId in active.value, runCatching { futurePlansOf(conversationId).size }.getOrDefault(0))

    /** 「一起删除」:删掉挂在这个对话上的未来安排(只删确认框里数到的那些,已经过去的留着),返回删了几条。 */
    suspend fun removeFuturePlans(conversationId: String): Int = withContext(io) {
        val plans = futurePlansOf(conversationId)
        if (plans.isNotEmpty()) removePlans(plans)
        plans.size
    }

    suspend fun delete(conversationId: String) {
        if (conversationId in active.value) {
            cancelTasks(conversationId)
            withTimeoutOrNull(stopWaitMs) { active.first { conversationId !in it } }
        }
        // 工作区删不掉(运行环境不支持等)也照样删对话记录
        try { deleteWorkspace(conversationId) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
        withContext(io) {
            forgetRemoteTasks(conversationId)
            store.delete(conversationId)
        }
    }
}
