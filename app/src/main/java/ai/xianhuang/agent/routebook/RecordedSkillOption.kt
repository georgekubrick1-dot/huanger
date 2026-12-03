package ai.xianhuang.agent.routebook

import ai.xianhuang.agent.core.routebook.RecordedSkill
import ai.xianhuang.agent.core.routebook.RecordingBrief
import ai.xianhuang.agent.core.skills.PersonalSkills
import java.util.concurrent.ConcurrentHashMap

/**
 * 录完路书后结果卡片上那个默认不勾的「把确认点存成我的技能」(见 docs/dev/route-recording.md)。
 * 录制时用户说的「停下确认的地方」是技能该存的东西,路书里用不上;勾了才用 [RecordedSkill] 起草一份个人技能放进「待确认」,
 * 取消勾选就撤回那份草稿。录的时候没说停下确认的地方,不给这个选项。只在内存里:App 进程被杀后选项消失,已放进待确认的草稿还在。
 */
class RecordedSkillOption(
    private val skills: () -> PersonalSkills?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Recorded(val brief: RecordingBrief, val sessionId: String)

    private val briefs = ConcurrentHashMap<String, Recorded>()
    /** 路线编号 → 放进待确认的草稿编号。 */
    private val saved = ConcurrentHashMap<String, String>()

    /** 录完时记下这次的目标和确认点([routeId] 是录下的路线编号,[sessionId] 是录制会话编号)。 */
    fun remember(routeId: String, brief: RecordingBrief, sessionId: String) {
        briefs[routeId] = Recorded(brief, sessionId)
    }

    /** 这一轮给不给这个选项:是录制的、说过停下确认的地方。 */
    fun offered(routeId: String): Boolean = briefs[routeId]?.brief?.let { it.stops.isNotEmpty() && it.packageName != null && !it.sensitive } == true

    fun isSaved(routeId: String): Boolean = saved.containsKey(routeId)

    /** 勾上:起草一份待确认的个人技能;取消:撤回那份草稿。返回此刻是否已存成草稿。 */
    @Synchronized fun set(routeId: String, on: Boolean): Boolean {
        val store = skills() ?: return isSaved(routeId)
        if (!on) {
            saved.remove(routeId)?.let { id -> runCatching { store.reject(id) } }
            return false
        }
        if (isSaved(routeId)) return true
        val r = briefs[routeId] ?: return false
        val taken = runCatching { store.list().map { it.name }.toSet() + store.drafts().values.map { it.name } }.getOrDefault(emptySet())
        val skill = RecordedSkill.draft(r.brief, r.sessionId, clock()) { it in taken } ?: return false
        val id = "${RecordedSkill.SOURCE}-${r.sessionId.filter(Char::isLetterOrDigit).take(32)}"
        if (runCatching { store.putPending(id, skill) }.isFailure) return false
        saved[routeId] = id
        return true
    }
}
