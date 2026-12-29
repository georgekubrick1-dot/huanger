package ai.xianhuang.agent.task

/**
 * 用户接管后点「交回」(或任务被挪到主屏后点继续):把目标 App 挪回 Huanger 的屏。
 *
 * 0.6.18.4 真机反馈:任务进行中用户从桌面点开了同一个 App,接管后点「交回」,一直报「没能把 App 挪回闲晃的屏幕」。
 * 原来只按开始时记下的任务编号挪一次;从桌面启动可能换了任务、或系统重建了任务,旧编号挪不动,重试也是同一个编号。
 * 现在依次试:
 *  1. 记下的任务编号;
 *  2. 按包名找这个 App 现在在主屏上的任务(用户从桌面打开的那个),挪它,挪成了改认它为目标;
 *  3. 这个 App 已经不在主屏上(用户划掉了):在 Huanger 的屏上重新打开它接着做。
 *  还在主屏上却挪不动时不在 Huanger 屏上另开一份(会和用户手上那份抢),照实失败。
 * 每一步失败的原因记进 [steps],写进运行记录和日志,下次上报对话能看出卡在哪一步。
 */
internal class MoveBack(
    private val moveTask: suspend (taskId: Int) -> Boolean,
    /** 这个包现在的任务:(任务编号, 所在屏) 列表;读不到为 null。 */
    private val tasksOf: suspend (packageName: String) -> List<Pair<Int, Int>>?,
    /** 在 Huanger 屏上打开这个包,返回打开后的任务编号,开不了为 -1。 */
    private val reopen: suspend (packageName: String) -> Int,
    /** 挪成(或重开)后改认的目标任务。 */
    private val adopt: (taskId: Int) -> Unit,
    private val mainDisplay: Int = 0,
    /** 晃儿的屏;给了的话,这个 App 换了任务编号但已经在这块屏上时直接改认它,不再重开(Mika #840)。 */
    private val agentDisplay: Int? = null,
) {
    /**
     * [giveUp]:恢复不了(不是挪不动,再点「继续」也一样)时给模型的原因,调用方据此不再停在「挪不回去」(Mika #840)。
     * [unknown]:读不到这个包的任务(内置助手断开一类),说不清在不在,调用方照旧处理。
     */
    data class Result(val ok: Boolean, val steps: List<String>, val giveUp: String? = null, val unknown: Boolean = false)

    suspend fun run(taskId: Int, packageName: String?): Result {
        val steps = mutableListOf<String>()
        if (taskId >= 0) {
            if (moveTask(taskId)) return Result(true, steps + "moved task $taskId")
            steps += "task $taskId did not move"
        }
        if (packageName == null) return Result(false, steps + "no target package")
        val tasks = tasksOf(packageName)
        if (tasks == null) return Result(false, steps + "cannot list tasks of $packageName", unknown = true)
        val onMain = tasks.filter { it.second == mainDisplay }.map { it.first }.filter { it != taskId }
        for (id in onMain) {
            if (moveTask(id)) {
                adopt(id)
                return Result(true, steps + "moved $packageName task $id from main screen")
            }
            steps += "$packageName task $id on main screen did not move"
        }
        if (tasks.any { it.second == mainDisplay }) return Result(false, steps + "$packageName still on main screen, not opening a second copy")
        // App 自己重启过、任务编号换了,但新任务已经在晃儿的屏上:改认它,不用重开
        tasks.firstOrNull { agentDisplay != null && it.second == agentDisplay && it.first != taskId }?.let { (id, _) ->
            adopt(id)
            return Result(true, steps + "$packageName already on agent screen as task $id")
        }
        val reopened = reopen(packageName)
        if (reopened >= 0) {
            adopt(reopened)
            return Result(true, steps + "reopened $packageName as task $reopened")
        }
        return Result(false, steps + "reopen $packageName failed",
            giveUp = "Couldn't reopen $packageName on Huanger's screen. Open it before continuing or choose another way.")
    }
}
