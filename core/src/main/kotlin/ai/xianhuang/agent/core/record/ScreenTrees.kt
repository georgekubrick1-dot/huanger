package ai.xianhuang.agent.core.record

/**
 * 每次手机读屏的完整界面树交给谁:评测落盘([RunSink.tree],写 screens/NNNN.tree.json)和屏图原料([ScreenTraceSink],
 * 开关 SpeedFlags.screenTrace)。两处都没人要时 [of] 返回 null:读屏那边不挂回调,不多序列化一次树,也不多读一次屏。
 * 有人要时每屏只序列化一次,两处拿到同一份文字、同一个序号。
 */
object ScreenTrees {
    /**
     * [eval] 评测落盘(没开为 null);[trace] 屏图原料(开关关着传 null;[ScreenTraceSink.NONE] 什么都不做,也按没有算)。
     * [encode] 把第 n 次读到的屏序列化成界面树的 JSON 文字。一处出错不连累另一处,也不影响读屏。
     */
    fun <S> of(eval: ((Int, String) -> Unit)?, trace: ScreenTraceSink?, encode: (S, Int) -> String): ((S) -> Unit)? {
        val sink = trace?.takeUnless { it === ScreenTraceSink.NONE }
        if (eval == null && sink == null) return null
        val seq = java.util.concurrent.atomic.AtomicInteger(0)
        return { screen ->
            val n = seq.incrementAndGet()
            val json = encode(screen, n)
            eval?.let { runCatching { it(n, json) } }
            sink?.let { runCatching { it.screen(n, json) } }
        }
    }
}
