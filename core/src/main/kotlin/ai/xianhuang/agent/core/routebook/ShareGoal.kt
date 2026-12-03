package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.agent.Interaction

/**
 * 记路线、做分享草稿用的「原话」:这一轮用户说的话,后面接上中途追问里用户答的话
 * (「汉口火车站打车费用（天源公馆1号楼）」),好让回答里的字也能记成槽。没答过、答的话原话里已有的,就是原话。
 *
 * 结果卡片的分享底稿(TaskRun 收尾时记路线)、「还没分享的」(PendingShares)、点开分享入口时做草稿,三处必须用同一句:
 * 路线模板是按它记的,草稿按模板从它里面取槽值,对不上就不能分享。
 */
object ShareGoal {
    fun of(userText: String, interactions: List<Interaction>): String {
        val answers = interactions.filter { it.kind == "ask" }.mapNotNull { it.answer?.trim()?.takeIf(String::isNotEmpty) }
            .filter { it !in userText }.distinct()
        return if (answers.isEmpty()) userText else userText + answers.joinToString("，", "（", "）")
    }
}
