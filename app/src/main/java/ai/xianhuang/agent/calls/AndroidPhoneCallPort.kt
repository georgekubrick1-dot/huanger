package ai.xianhuang.agent.calls

import ai.xianhuang.agent.core.cap.calls.PhoneCallPort
import ai.xianhuang.agent.core.cap.calls.PhoneCallTask
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.CopyOnWriteArrayList

/** 把一个任务里的 phone_call_* 工具接到本机的 [CallRuntime]。一个任务一个实例:记着这个任务自己拨过哪几通。 */
class AndroidPhoneCallPort(private val runtime: CallRuntime) : PhoneCallPort {
    private val placed = CopyOnWriteArrayList<String>()

    override fun unavailable(): String? = runtime.unavailableNow()?.model
    override fun emergency(number: String): Boolean = runtime.emergency(number)
    override suspend fun dial(number: String, task: PhoneCallTask, conversationId: String?, wait: Boolean): JsonObject =
        runtime.dial(number, task, conversationId, wait) { placed += it }
    override suspend fun state(): JsonObject = runtime.state(placed.toList())
    override suspend fun hangup(): JsonObject = runtime.hangup()
    override suspend fun takeover(): JsonObject = runtime.takeover()
}
