package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.agent.Turn

/**
 * 判断这一轮是不是「录制路书」对话里的一轮。路书页点「录制路书」会新开一段对话，替用户发出 rec_kickoff 那句话。
 * 录制的这几轮里，晃儿只负责问清要录什么，然后调 record_route 交给用户在副屏上亲手示范，自己不去 App 里做
 * (例：用户说「我要发个微信，给陈东」，应该拉起微信让用户录，晃儿不能自己去搜联系人)。
 *
 * 只管开头那几轮(按「这一轮」判断，不按整段对话)：下面任一情况就算录制结束，这一轮按普通任务做、照常有屏幕工具——
 * - 之前已经录成过一次(那一轮挂着录制的草稿)；
 * - 之前有一轮被用户停下、或没做成就结束了(不录了、取消、出错)；
 * - kickoff 之后已经来回了 [MAX_FOLLOW_UPS] 轮还没录成(用户早就在说别的事了)。
 * 以前只看第一句是不是 kickoff，没录成就整段对话一直没有手机工具，晃儿还以为手机没连上(用户反馈 XH2-006、XH3-002)。
 */
object RecordingKickoff {
    /** kickoff 之后还算录制的轮数：问 App / 答要录什么 / 「再改改」之后再说一遍。 */
    const val MAX_FOLLOW_UPS = 2

    /** 正常结束的一轮(晃儿回答了，或问了一句等用户答)；停下、失败都算用户不录了。 */
    private val ANSWERED = setOf("succeeded", "unverified")

    /**
     * [kickoffs]：rec_kickoff 在各种 App 语言下的原文。
     * [goal]：这一轮的原话。
     * [priorTurns]：这段对话之前已经结束的几轮。
     */
    fun isRecordingConversation(kickoffs: Set<String>, goal: String, priorTurns: List<Turn>): Boolean {
        val keys = kickoffs.map(::norm).filter { it.isNotEmpty() }.toSet()
        if (keys.isEmpty()) return false
        val first = priorTurns.firstOrNull { !ai.xianhuang.agent.core.agent.TopicScope.notUserTurn(it) }?.userText ?: goal
        if (norm(first) !in keys) return false
        if (priorTurns.count { !ai.xianhuang.agent.core.agent.TopicScope.isNote(it) } > MAX_FOLLOW_UPS) return false
        // 这段对话里已经录成过一次(那一轮挂着录制的草稿)：录制对话已经结束
        if (priorTurns.any { t -> t.shareRoute?.let(RecordedRoute::isRecorded) == true }) return false
        // 有一轮被停下或没做成:用户不录了,接下来说的话按普通任务做
        return priorTurns.all { it.status in ANSWERED }
    }

    private fun norm(s: String) = s.trim().replace(Regex("\\s+"), " ")
}
