package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.core.record.RunEvent

/**
 * 「任务没办完就结束」的关卡(0.7.3.11,ADR 0076):要动手办事的任务,模型只回文字、要当最终回答交出之前,
 * 先按用户的目标核对一次办成了没有([GoalTracker.check]:独立的轻量模型,看用户原话、完成标准、最近的动作和实际读到的屏)。
 *
 * - 办成了、做不下去要用户来(回答里已经在问、等付款、等登录):放行,照常交出。
 * - 还差、模型自己还能做:把差什么告诉它,接着做(`goal_not_met`),任务不结束。
 * - 被退回后什么也没做又回了一段文字、或退回次数到了上限([GoalTracker.maxPushbacks],按任务档位)还差:
 *   不再退回去做,请它照实写收尾(复用回答核对没对上的那条提醒);下一条文字照常交出,结局标成没办完([UNFINISHED_NOTE] + 差什么)。
 * - 核对器要用户决定的(`goal_needs_user`)提醒一次去问。
 * - 判不出(超时、出错、回复读不懂)一律放行,不因为核对器拖住任务。
 * - 判过办成之后,回答又被别的关卡退回(写操作对账让它再读一次屏、回答核对让它改写):只要这中间没再动手改东西、目标也没变,
 *   沿用办成的结论,不再问一次核对器(真机回归:办成的任务被对账退回后核对跑了两遍)。
 *
 * 只管要动手办事的任务(目标说明的意图是 act,由调用方判断);问答、查信息、闲聊不走这里,不多一次模型调用。
 * 一个任务一个实例。
 */
internal class UnfinishedGuard(
    private val tracker: GoalTracker,
    /** 这次运行做过的动作(工具名和脱敏后的参数),主循环边做边加。 */
    private val actions: List<String>,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
) {
    sealed interface Gate {
        /** 照常交出。 */
        data object Pass : Gate
        /** 退回:[notice] 发给模型,任务接着做。 */
        data class Bounce(val notice: Notice) : Gate
    }

    /** 核对说还差、退回去接着做的次数。 */
    var bounces = 0
        private set
    /** 上次退回之后模型有没有再动手;没动手又回文字的,不再退回(它不做,再催也是空转)。 */
    private var actedSince = true
    /** 已经请它照实收尾:还差的那部分。之后模型又去动手了就清掉,下一次回文字重新核对。 */
    var closing: String? = null
        private set
    private var needsUserNoted = false
    /** 上一次判办成时核对的是什么(目标和标准);之后只读过屏、没再动手时沿用,不重复核对。 */
    private var achievedFor: String? = null

    /** 模型真的调了工具。[read] 为只读的调用(读屏、查询):不改变办成没有,判过办成的结论照旧算数。 */
    fun onAction(read: Boolean = false) {
        actedSince = true
        closing = null
        if (!read) achievedFor = null
    }

    private fun scopeKey() = tracker.goal + "\u0000" + tracker.criteria.joinToString("\u0000")

    /**
     * 第 [answer] 这段文字要当最终回答交出:核对一次。[evidence] 是这次运行实际读到的原文(压缩摘要里留下的在前)。
     * 已经请它照实收尾过([closing] 不为 null)就不再核对,直接放行。
     */
    suspend fun check(answer: String, evidence: String): Gate {
        if (closing != null) return Gate.Pass
        if (achievedFor == scopeKey()) return pass("achieved kept")
        val progressed = bounces == 0 || actedSince
        val v = tracker.check(answer, actions, evidence, progressed = progressed, capped = false)
        tracker.summary()?.let { emit(RunEvent.State(now(), "goal_report", it)) }
        achievedFor = if (v is GoalTracker.Verdict.Achieved) scopeKey() else null
        return when (v) {
            is GoalTracker.Verdict.Missing ->
                if (progressed && bounces < tracker.maxPushbacks) {
                    bounces++
                    actedSince = false
                    emit(RunEvent.State(now(), "goal_not_met", RunEvent.clip(Redactor.text(v.missing))))
                    Gate.Bounce(Notice(Feedback["unconfirmed_source"], Feedback.format("goal_not_met", "missing" to v.missing)))
                } else close(v.missing)
            is GoalTracker.Verdict.Impossible -> close(v.what)
            is GoalTracker.Verdict.NeedsUser ->
                if (needsUserNoted) pass("needs_user") else {
                    needsUserNoted = true
                    emit(RunEvent.State(now(), "goal_needs_user", RunEvent.clip(Redactor.text(v.what))))
                    Gate.Bounce(Notice(Feedback["unconfirmed_source"], Feedback.format("goal_needs_user", "what" to v.what)))
                }
            GoalTracker.Verdict.Stop -> pass("stop")
            GoalTracker.Verdict.Achieved -> pass(tracker.summary()?.let { "achieved $it" } ?: "achieved")
        }
    }

    private fun pass(how: String): Gate {
        emit(RunEvent.State(now(), "goal_checked", how))
        return Gate.Pass
    }

    /** 不再退回去做:请它照实写收尾,记下还差什么。 */
    private fun close(missing: String): Gate {
        closing = missing
        emit(RunEvent.State(now(), UNFINISHED_STATE, RunEvent.clip(Redactor.text(missing))))
        return Gate.Bounce(TurnPolicy.unconfirmed(emptyList(), listOf(missing)))
    }

    /** 交出的结局:请它照实收尾过的,标成核对过、没办完(界面标出,运行记录里是 unverified);别的原样。 */
    fun settle(end: TaskState): TaskState {
        val missing = closing ?: return end
        if (end !is TaskState.Succeeded || end.stop != null) return end
        return end.copy(verified = false, reviewed = true, note = listOfNotNull(UNFINISHED_NOTE + missing, end.note).joinToString("；"))
    }

    companion object {
        /** 运行事件:核对说没办完、不再退回,请模型照实收尾;detail 是还差什么。 */
        const val UNFINISHED_STATE = "goal_unfinished"
        /**
         * 结局上的说明,后面接还差什么;界面接在「未确认,建议看一眼」后面。写成「可能还差」:这是轻量模型的判断,
         * 和界面「非办成一律不说没有完成」同一口径(0732 E1),办成没有照旧由交出之后的结局判定说了算。
         */
        const val UNFINISHED_NOTE = "可能还差:"
    }
}
