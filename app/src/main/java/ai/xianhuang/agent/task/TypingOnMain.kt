package ai.xianhuang.agent.task

/**
 * 小窗里亲手操作时「为打字挪到主屏」(TaskRun.watchKeyboard)的两条判定(0.6.14 荣耀 S5:跨 task 之后小窗点击不再转发、不记步)。
 */
internal object TypingOnMain {
    /**
     * 记着挪到主屏打字的任务 [task](-1 没有;Int.MAX_VALUE 正在挪),它此刻在屏 [displayOfTask]:不在主屏(0)了就是过期的记录,
     * 应当清掉,小窗里的点按照常记步、转发到副屏。正在挪、读不到(-1 按还在处理)时不清。
     */
    fun stale(task: Int, displayOfTask: Int): Boolean =
        task >= 0 && task != Int.MAX_VALUE && displayOfTask > 0

    /** 点之前最上面的窗口 [before]、现在的 [now]:都读得到且不同,就是换了页面(点的是链接,不是输入框)。 */
    fun navigated(before: Int, now: Int): Boolean = before >= 0 && now >= 0 && before != now

    /** 挪到主屏打字的任务 [task] 已挪好(不是正在挪、不是没有)时,用户在小窗里按下就把它挪回副屏。 */
    fun returnsOnPipTouch(task: Int): Boolean = task >= 0 && task != Int.MAX_VALUE
}
