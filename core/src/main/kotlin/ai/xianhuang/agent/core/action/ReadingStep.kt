package ai.xianhuang.agent.core.action

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * 执行入口为读屏一类的步骤(读屏、列元素、截图、描述、诊断)过关卡时装上(只在宿主要了 [ActionExecutor] 的 gatesReads 时):
 * 关卡据此只在任务被挪走时让它等,锁屏、助手掉线照旧不挡读屏。0.7.3.7 J §6-1:App 被挪到主屏后、模型下一次动屏幕之前,
 * 它一直在读晃儿那块黑屏,还去诊断「黑屏」。
 */
class ReadingStep private constructor() : AbstractCoroutineContextElement(ReadingStep) {
    companion object Key : CoroutineContext.Key<ReadingStep> {
        val ON = ReadingStep()

        /** 这次过关卡的是不是读屏一类的步骤。 */
        suspend fun on(): Boolean = coroutineContext[ReadingStep] != null
    }
}
