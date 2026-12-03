package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.knowledge.FrontMatter
import ai.xianhuang.agent.core.memory.SensitiveFilter
import ai.xianhuang.agent.core.skills.PersonalSkill
import ai.xianhuang.agent.core.skills.PersonalSkills
import ai.xianhuang.agent.core.skills.SkillStatus

/**
 * 录制前的对话:晃儿一项一项问(在哪个 App、要做成什么、哪一步算完成、哪些地方要停下确认),用户每答一句填一项。
 * 纯逻辑;问的话和回的话由界面按 [BriefField] 取各语言的文字。
 */
object BriefDialog {
    sealed interface Reply {
        /** 填上了,接着问 [next];都填好了 [next] 为 null(该给确认卡片了)。 */
        data class Next(val brief: RecordingBrief, val next: BriefField?) : Reply
        /** 说的 App 在手机上没找到([said] 是用户说的名字)。 */
        data class AppNotFound(val said: String) : Reply
        /** 这句话像密码、验证码、卡号:不收、不落盘。 */
        data object Sensitive : Reply
        data object Blank : Reply
    }

    /** 用户说「没有」时,停下确认的地方为空。 */
    private val NONE = Regex("^(没有|没|无|不用|不需要|none|no|nothing|nope)[。.!！]?$", RegexOption.IGNORE_CASE)
    private val SPLIT = Regex("[，,、;；\n]+")

    /**
     * 用户回答了此刻在问的那一项。[apps] 是装着的 App(包名 → 名字),说的 App 名按它认:名字一样的优先,其次互相包含的。
     */
    fun answer(brief: RecordingBrief, text: String, apps: List<Pair<String, String>>): Reply {
        val t = text.trim()
        if (t.isEmpty()) return Reply.Blank
        if (SensitiveFilter.hit(t) != null) return Reply.Sensitive
        val field = brief.missing ?: if (brief.packageName == null) BriefField.App else return Reply.Next(brief, null)
        val next = when (field) {
            BriefField.App -> {
                val pkg = matchApp(t, apps) ?: return Reply.AppNotFound(t)
                brief.copy(appLabel = apps.first { it.first == pkg }.second, packageName = pkg)
            }
            BriefField.Goal -> brief.copy(goal = t)
            BriefField.DoneWhen -> brief.copy(doneWhen = t)
            BriefField.Stops -> if (NONE.matches(t)) brief.copy(stops = emptyList(), stopsAsked = true)
                else brief.copy(stops = t.split(SPLIT).map { it.trim() }.filter { it.isNotEmpty() }, stopsAsked = true)
        }.clipped()
        return Reply.Next(next, next.missing)
    }

    fun matchApp(said: String, apps: List<Pair<String, String>>): String? {
        val s = said.trim().lowercase()
        apps.firstOrNull { it.second.trim().lowercase() == s || it.first.lowercase() == s }?.let { return it.first }
        return apps.filter { (_, label) -> val l = label.trim().lowercase(); l.isNotEmpty() && (l in s || s in l) }
            .minByOrNull { kotlin.math.abs(it.second.length - said.length) }?.first
    }
}

/**
 * 用户主动同意后,把这次说的确认点写成一份待确认的个人技能草稿(只有目标、完成标志、停下确认的地方,不带录下的步骤和输入)。
 * 不自动生成:只有用户在录完后点了「存成技能」才调用;草稿仍要用户在「记忆与技能」里收下才用。
 */
object RecordedSkill {
    fun draft(brief: RecordingBrief, sessionId: String, nowMs: Long, nameTaken: (String) -> Boolean): PersonalSkill? {
        if (brief.stops.isEmpty() || brief.packageName == null || brief.sensitive) return null
        val stem = "recorded-" + sessionId.filter { it.isLetterOrDigit() }.lowercase().take(8)
        val name = generateSequence(1) { it + 1 }.take(50).map { if (it == 1) stem else "$stem-$it" }.firstOrNull { !nameTaken(it) } ?: return null
        val md = buildString {
            appendLine("---")
            appendLine("name: $name")
            appendLine("display: ${yaml(brief.goal.take(24))}")
            appendLine("description: ${yaml(("在${brief.appLabel}里" + brief.goal).take(80))}")
            appendLine("apps: [${yaml(brief.packageName)}]")
            appendLine("aliases: []")
            appendLine("---")
            appendLine("## 入口")
            appendLine("在「${plain(brief.appLabel)}」里做:${plain(brief.goal)}。")
            appendLine("## 步骤")
            appendLine("按当前界面一步步做;这份技能来自用户录制路书时说的要求,具体怎么点以界面为准。")
            appendLine("## 容易出错的地方")
            appendLine("没走到用户说的完成标志,不算办成。")
            appendLine("## 怎样算办成")
            appendLine(plain(brief.doneWhen) + "。")
            appendLine("## 什么时候停下交给用户")
            brief.stops.forEach { appendLine("- ${plain(it)}:停下来让用户自己确认。") }
        }.trim()
        if (FrontMatter.parse(md).first["name"] != name || SensitiveFilter.hit(md) != null) return null
        return PersonalSkill(name, md, SkillStatus.pending, learnedFrom = "$SOURCE:$sessionId", replacesDraftOf = null,
            createdAt = nowMs, outcomes = emptyList(), source = PersonalSkill.SOURCE_USER).takeIf { PersonalSkills.NAME.matches(name) }
    }

    const val SOURCE = "recorded"

    private fun plain(s: String) = s.replace('`', '\'').replace(Regex("\\s+"), " ").trim()
    private fun yaml(s: String) = "\"" + plain(s).replace("\\", "\\\\").replace("\"", "'") + "\""
}
