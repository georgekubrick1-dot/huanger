package ai.xianhuang.agent.core.tool

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * 这一步的结果没有模型看(照路线回放的一步,见 [ai.xianhuang.agent.core.action.OriginPolicy.lean]):工具收尾不再附动作后的读屏和截图
 * (等界面稳定、刚打开读不出按钮时轮询、认字、截图),回放读屏核对页面时也不认字。回放下一步动手前自己读屏、按页面等
 * ([ai.xianhuang.agent.core.replay.Replayer]),这些给模型看的活白花时间:0.7.3.7 R2 问题 4,回放第 1 步打开 App 撞 8 秒步上限,
 * App 其实已经开在首页。执行入口按来源装上(协程上下文);没装时什么都不变。动作本身、守卫、动作后的效果核对都照旧。
 */
class LeanStep private constructor() : AbstractCoroutineContextElement(LeanStep) {
    companion object Key : CoroutineContext.Key<LeanStep> {
        val ON = LeanStep()

        /** 当前这一步装没装。 */
        suspend fun on(): Boolean = coroutineContext[LeanStep] != null
    }
}
