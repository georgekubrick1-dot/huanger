package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.knowledge.GuideInfo

/**
 * 路书和技能同时命中一个任务时怎么给(见 docs/dev/routebook-and-skills.md)。
 *
 * - 技能讲「这类事怎么办、在哪儿要确认、怎样算办成、什么时候停下」;路书只讲「上次点了哪几个按钮」。
 * - 路书照给;同时载入了相关技能时附一句「技能的确认点和完成标准优先」([Decision.Subordinate])。
 */
object RoutebookSkillPolicy {
    enum class Decision { Give, Subordinate }

    /**
     * [skills] 是这次载入全文的技能;[appNameOf] 把包名换成知识条目名(技能的 apps 写的是条目名,如 meituan)。
     * 技能没写 apps 时按「相关」算(通用场景技能对哪个 App 都适用)。
     */
    fun decide(book: ReferenceBook, skills: List<GuideInfo>, appNameOf: (String) -> String?): Decision {
        if (skills.isEmpty()) return Decision.Give
        val bookApps = book.packages.flatMap { listOfNotNull(it, appNameOf(it)) }.toSet()
        fun related(s: GuideInfo) = s.apps.isEmpty() || s.apps.any(bookApps::contains)
        return if (skills.any(::related)) Decision.Subordinate else Decision.Give
    }
}
