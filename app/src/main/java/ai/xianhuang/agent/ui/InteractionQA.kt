package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.Interaction

/**
 * 一次来回里用户那一侧怎么显示:回答过了和底部输入栏发出的消息一样是用户气泡,没回答是淡色占位。
 * 晃儿那一侧(问题和选项)不再有单独的问答气泡:决定前、决定后都是同一张卡(见 [DecidedCard])。
 */
sealed interface AnswerSide {
    /** 用 [UserBubble] 显示:主色底、onAccent 字,长按能复制、引用。 */
    data class Bubble(val text: String) : AnswerSide
    /** 还没回答:淡底灰字的占位。 */
    data object Waiting : AnswerSide

    companion object {
        fun of(q: Interaction): AnswerSide = ChatTimeline.answerLine(q)?.let(::Bubble) ?: Waiting
    }
}
