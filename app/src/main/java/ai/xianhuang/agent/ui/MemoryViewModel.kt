package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.core.memory.MemoryIndex
import ai.xianhuang.agent.core.memory.MemoryItem
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemoryRejected
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.core.memory.MemoryStatus
import ai.xianhuang.agent.core.memory.MemoryStore
import ai.xianhuang.agent.core.memory.TaskMemory
import ai.xianhuang.agent.core.memory.TaskMemoryStore
import ai.xianhuang.agent.core.knowledge.FrontMatter
import ai.xianhuang.agent.core.skills.SkillDrafter
import ai.xianhuang.agent.core.skills.SkillImport
import ai.xianhuang.agent.core.assembly.knownToolNames
import ai.xianhuang.agent.core.skills.PersonalSkill
import ai.xianhuang.agent.core.skills.PersonalSkills
import ai.xianhuang.agent.core.skills.SkillStatus
import ai.xianhuang.agent.core.knowledge.AppKnowledgeDraftStore
import ai.xianhuang.agent.core.knowledge.AppKnowledgeDrafter
import ai.xianhuang.agent.core.knowledge.AppKnowledgeStage
import ai.xianhuang.agent.core.knowledge.AppKnowledgeTrial
import ai.xianhuang.agent.settings.MemorySettings
import ai.xianhuang.agent.settings.MemorySwitches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import ai.xianhuang.agent.i18n.uiLocale
import ai.xianhuang.agent.core.assembly.knownTools
import ai.xianhuang.agent.core.tool.Verb

/** 记忆页三段:已记下的、等你批准的记忆、懂你(定期整理的画像与整理记录)。 */
enum class Segment { Memories, Pending, Understand }

/** 「懂你」页:[profile] 生效的画像(定期整理写的带依据);[records] 整理记录,新的在前。 */
data class UnderstandUi(
    val enabled: Boolean = true,
    val running: Boolean = false,
    val profile: List<ai.xianhuang.agent.core.memory.ProfileEntry> = emptyList(),
    val records: List<ai.xianhuang.agent.core.memory.DreamRecord> = emptyList(),
)

/** 技能页两段:个人的(收下的个人技能与在用的 App 知识)、待确认的(技能与 App 知识草稿)。内置技能不列(0.6.18)。 */
enum class SkillTab { Mine, Pending }


/** 列表里的一条记忆;[source] 是「你在 10 月 23 日说:『…』」或「你手写的」。 */
data class Row(
    val id: String, val kind: MemoryKind, val content: String, val keywords: List<String>, val source: String,
    val pinned: Boolean, val pending: Boolean, val replaces: String?,
)

/** [clearStage]:0 没在清除,1 第一次确认,2 第二次确认。[message] 是一次性的提示(比如「这类信息我不会记」)。 */
/** 记忆页「做过的事」:[shown] 有没有这一段;[cloudSync] 账号开没开云端同步(关着就不再记,已有的照样能看能删)。 */
data class TaskMemoryUi(val shown: Boolean = false, val cloudSync: Boolean = false, val items: List<TaskMemory> = emptyList())

data class MemoryUi(
    val segment: Segment = Segment.Memories,
    val skillTab: SkillTab = SkillTab.Mine,
    val query: String = "",
    val pending: List<Row> = emptyList(),
    val rows: List<Row> = emptyList(),
    val brokenNotice: String? = null,
    val switches: MemorySwitches = MemorySwitches(),
    val message: String? = null,
    val clearStage: Int = 0,
    val skills: SkillsUi = SkillsUi(),
) {
    /** 记忆页「待确认」段的条数:待批准的记忆。 */
    val pendingCount: Int get() = pending.size
    /** 技能页「待确认」段的条数:技能草稿 + 还没收下的 App 知识草稿。 */
    val skillPendingCount: Int get() = skills.drafts.size + skills.appKnowledge.count { it.stage == AppKnowledgeStage.Draft }
}

/**
 * 「记忆」页和「技能」页共用的状态。记忆页:分段、搜索(空查询按更新时间倒序)、待批准的做法、编辑、置顶、删除、手写新增、
 * 全部清除(两次确认)和开关;技能页:个人 / 待确认两段([SkillsUi])。
 */
class MemoryViewModel(
    private val store: MemoryStore,
    private val settings: MemorySettings,
    private val skills: PersonalSkills?,
    scope: CoroutineScope,
    brokenNotice: StateFlow<String?> = MutableStateFlow(null),
    /** 全部清除:记忆文件、坏文件另存、个人技能都删掉并重建密钥。 */
    private val wipe: () -> Unit = { store.clearAll() },
    private val clock: () -> Long = System::currentTimeMillis,
    /** 删掉了一条记忆:对话里指向它的提示也去掉。 */
    private val onForgotten: (String) -> Unit = {},
    /** 收下改过的技能时校验提到的工具名。 */
    private val toolNames: Set<String> = knownToolNames(),
    /** 跑技能脚本的工具名。 */
    private val scriptTool: String? = knownTools().nameOf(Verb.RunBundledScript),
    /** 收下改过的技能时:提到跑脚本的工具的,脚本得是清单里标为可运行的。 */
    private val runnableScripts: Set<String> = emptySet(),
    private val appDrafts: AppKnowledgeDraftStore? = null,
    /** 内置技能的名字:导入的技能不能用。 */
    private val builtinSkillNames: Set<String> = emptySet(),
    /** 跨对话的任务摘要(本机、随账号封存);没给时页面不显示「做过的事」。 */
    private val taskMemory: TaskMemoryStore? = null,
    /** 当前账号开没开「云端同步」:关着时不记任务摘要,页面上说明要先开它(ADR 0025)。 */
    cloudSync: StateFlow<Boolean> = MutableStateFlow(false),
    /** 定期整理(懂你);没给时页面只显示空状态。 */
    private val dream: ai.xianhuang.agent.memory.DreamRuntime? = null,
) {
    private val profileVersion = MutableStateFlow(0)

    /** 「懂你」一段:画像、整理记录、是否在整理。 */
    val understand: StateFlow<UnderstandUi> = combine(
        dream?.let { runCatching { it.log().records }.getOrNull() } ?: MutableStateFlow(emptyList()),
        dream?.running ?: MutableStateFlow(false), settings.switches, profileVersion, store.items,
    ) { records, running, sw, _, _ ->
        UnderstandUi(sw.useMemory && sw.dream, running,
            dream?.let { d -> runCatching { d.log(); profileOf(d) }.getOrNull() }.orEmpty(), records)
    }.stateIn(scope, SharingStarted.Eagerly, UnderstandUi())

    private fun profileOf(d: ai.xianhuang.agent.memory.DreamRuntime) = d.profileStore().active().sortedByDescending { it.atMs }

    /** 「立即整理一次」:同样扣点数,结果进整理记录。 */
    fun dreamNow() { dream?.launchManual() }
    fun undoDream(recordId: String) { dream?.log()?.undoRecord(recordId); profileVersion.update { it + 1 } }
    fun undoDreamChange(recordId: String, changeId: String) { dream?.log()?.undoChange(recordId, changeId); profileVersion.update { it + 1 } }
    /** 在「懂你」里删掉一条画像。 */
    fun deleteProfile(id: String) { dream?.profileStore()?.removeById(id); profileVersion.update { it + 1 } }

    /** 「做过的事」一段的状态:摘要新的在前。 */
    val tasks: StateFlow<TaskMemoryUi> = combine(taskMemory?.items ?: MutableStateFlow(emptyList()), cloudSync, settings.switches) { items, sync, sw ->
        TaskMemoryUi(shown = taskMemory != null, cloudSync = sync, items = items.sortedByDescending { it.createdAt })
    }.stateIn(scope, SharingStarted.Eagerly, TaskMemoryUi(shown = taskMemory != null))

    /** 删掉一条任务摘要。 */
    fun deleteTask(id: String) { taskMemory?.forget(id) }

    /** 清掉全部任务摘要(只清这一类,记忆与技能不动)。 */
    fun clearTasks() { taskMemory?.clearAll() }

    private val local = MutableStateFlow(MemoryUi())
    private val skillsVersion = MutableStateFlow(0)

    val ui: StateFlow<MemoryUi> = combine(local, store.items, settings.switches, brokenNotice, skillsVersion) { l, items, sw, broken, _ ->
        val all = filtered(items, l.query)
        l.copy(
            pending = all.filter { it.status == MemoryStatus.pending }.map(::row),
            rows = all.filter { it.status == MemoryStatus.active }.map(::row),
            brokenNotice = broken, switches = sw,
            skills = skillsUi(),
        )
    }.stateIn(scope, SharingStarted.Eagerly, MemoryUi())

    fun select(s: Segment) = local.update { it.copy(segment = s) }
    fun select(t: SkillTab) = local.update { it.copy(skillTab = t) }
    fun search(q: String) = local.update { it.copy(query = q) }
    fun dismissMessage() = local.update { it.copy(message = null) }

    fun edit(id: String, content: String, keywords: List<String>) =
        report(store.update(id, content, keywords, MemorySource("manual", atMs = clock())).exceptionOrNull())
    fun setPinned(id: String, pinned: Boolean) = store.setPinned(id, pinned)
    fun delete(id: String) {
        if (store.forget(id).isSuccess) onForgotten(id)
    }
    fun approve(id: String) { store.approve(id) }
    /** 待批准的做法点「不要」= 删除。 */
    fun reject(id: String) = delete(id)

    fun add(kind: MemoryKind, content: String, keywords: List<String>) =
        report(store.add(kind, content, keywords, MemorySource("manual", atMs = clock())).exceptionOrNull())

    fun requestClear() = local.update { it.copy(clearStage = 1) }
    fun cancelClear() = local.update { it.copy(clearStage = 0) }
    fun confirmClear() {
        val stage = local.value.clearStage
        if (stage == 2) wipe()
        local.update { it.copy(clearStage = if (stage == 1) 2 else 0) }
        skillsVersion.update { it + 1 }
    }

    fun setSwitches(transform: (MemorySwitches) -> MemorySwitches) = settings.update(transform)

    private fun report(e: Throwable?) {
        val msg = when ((e as? MemoryRejected)?.code) {
            null -> null
            "sensitive" -> tr(R.string.memory_sensitive)
            "too_long" -> tr(R.string.memory_too_long)
            "memory_full" -> tr(R.string.memory_full)
            "unavailable" -> tr(R.string.memory_unavailable)
            else -> tr(R.string.memory_not_changed)
        }
        if (msg != null) local.update { it.copy(message = msg) }
    }

    private fun filtered(items: List<MemoryItem>, query: String): List<MemoryItem> =
        if (query.isBlank()) items.sortedByDescending { it.updatedAt }
        else MemoryIndex(items).search(query, items.size.coerceAtLeast(1), includePending = true).map { it.first }

    private fun row(m: MemoryItem) = Row(m.id, m.kind, m.content, m.keywords, sourceLine(m.source), m.pinned, m.status == MemoryStatus.pending, m.replaces)

    // ---- 技能分段 ----
    private fun skillsUi(): SkillsUi = skills?.let { SkillsUi.of(it, appDrafts) } ?: SkillsUi()
    private fun skillsChanged() = skillsVersion.update { it + 1 }

    /**
     * 收下草稿;[edited] 是用户改过的全文,和起草出来的一样要过格式与安全校验,不过就不收并说明。
     * 导入的草稿是别人写的,没改过也照样再校验一遍;自学的草稿起草时已按那次运行的工具校验过,没改过就不再查。
     */
    fun approveSkill(draftId: String, edited: String? = null) {
        val p = skills ?: return
        val checked = edited ?: p.drafts()[draftId]?.takeIf { it.imported }?.markdown
        val problem = checked?.let { SkillDrafter.validate(it, toolNames, scriptTool, runnableScripts) }
        if (problem != null) {
            local.update { it.copy(message = SKILL_PROBLEMS[problem] ?: tr(R.string.skill_bad_format)) }
            return
        }
        if (p.approve(draftId, edited) == null) {
            local.update { it.copy(message = tr(R.string.skill_changed)) }
        }
        skillsChanged()
    }

    fun rejectSkill(draftId: String) { skills?.reject(draftId); skillsChanged() }

    /**
     * 导入别人分享的技能全文:过了校验放进「待确认」并切过去,返回 null;不过就返回原因,由导入框自己显示(框还开着,粘的字不丢)。
     */
    fun importSkill(text: String): String? {
        val p = skills ?: return tr(R.string.skill_bad_format)
        return when (val r = SkillImport.prepare(text, p, builtinSkillNames, toolNames, scriptTool, runnableScripts, UUID.randomUUID().toString(), clock())) {
            is SkillImport.Result.Ready -> {
                p.putPending(r.id, r.skill)
                skillsChanged()
                local.update { it.copy(skillTab = SkillTab.Pending, message = tr(R.string.skill_imported)) }
                null
            }
            is SkillImport.Result.Rejected -> SKILL_PROBLEMS[r.problem] ?: tr(R.string.skill_bad_format)
        }
    }

    fun approveAppDraft(id: String) { appDrafts?.approve(id); skillsChanged() }
    fun rejectAppDraft(id: String) { appDrafts?.reject(id); skillsChanged() }

    fun suspendSkill(name: String) = changeSkill(name) { it.copy(status = SkillStatus.suspended) }

    /** 恢复时清掉旧结果,免得下一次一不顺又马上被停用。 */
    fun restoreSkill(name: String) = changeSkill(name) {
        it.copy(status = it.restoredStatus(), outcomes = emptyList())
    }

    fun deleteSkill(name: String) { skills?.remove(name); skillsChanged() }

    fun restorePreviousSkill(name: String) {
        val p = skills ?: return
        val revision = p.revisions(name).firstOrNull() ?: return
        if (!p.restore(revision.id)) local.update { it.copy(message = tr(R.string.skill_restore_failed)) }
        skillsChanged()
    }

    private fun changeSkill(name: String, change: (PersonalSkill) -> PersonalSkill) {
        val p = skills ?: return
        p.get(name)?.let { p.put(change(it)) }
        skillsChanged()
    }

    companion object {
        private val SKILL_PROBLEMS get() = mapOf(
            "sensitive" to tr(R.string.memory_sensitive),
            "invalid_name" to tr(R.string.skill_invalid_name),
            "missing_description" to tr(R.string.skill_missing_description),
            "missing_section" to tr(R.string.skill_missing_section),
            "too_long" to tr(R.string.skill_too_long),
            "unknown_tool" to tr(R.string.skill_unknown_tool),
            "builtin_name" to tr(R.string.skill_builtin_name),
            "draft_pending" to tr(R.string.skill_draft_pending),
        )

        fun sourceLine(s: MemorySource): String =
            if (s.type == "manual") tr(R.string.memory_manual)
            else SimpleDateFormat(tr(R.string.date_pattern_md), uiLocale()).format(Date(s.atMs)).let { day ->
                // 「懂你」合并出来的记忆没有用户原话:写明是晃儿整理时合并的,不出现空引号
                if (s.type == "dream") tr(R.string.memory_dream_merged, day)
                else if (s.channel != null && s.channel != "Ui") tr(R.string.memory_said_via, day, s.channel, s.quote.orEmpty())
                else tr(R.string.memory_said, day, s.quote.orEmpty())
            }
    }
}

/**
 * 一份 App 知识补充。待确认的:[revision] 为 true 是对在用那份的修订,否则是第一次补充;
 * [changedLines] 是相对在用那份(第一次补充时相对空白)加了、去掉的行。
 * [replaced]:收下的修订正在试用,暂时顶替了这一份(不注入;修订被归档就换回来)。
 */
data class AppKnowledgeRow(val id: String, val name: String, val markdown: String, val stage: AppKnowledgeStage,
    val revision: Boolean = false, val changedLines: List<String> = emptyList(), val replaced: Boolean = false)

/** 技能分段的内容:待收下的草稿和已收下的个人技能(在用的在前)。 */

data class SkillsUi(val drafts: List<SkillRow> = emptyList(), val installed: List<SkillRow> = emptyList(),
    val appKnowledge: List<AppKnowledgeRow> = emptyList()) {
    companion object {
        fun of(skills: PersonalSkills, appDrafts: AppKnowledgeDraftStore? = null): SkillsUi {
            val installed = skills.list()
            val byName = installed.associateBy { it.name }
            val drafts = skills.drafts().map { (id, d) ->
                row(id, d).copy(changedLines = d.replacesDraftOf?.let { byName[it] }?.let { changedLines(it.markdown, d.markdown) }.orEmpty())
            }
            val all = appDrafts?.all().orEmpty()
            val byId = all.associateBy { it.id }
            val appRows = all.filter { it.stage != AppKnowledgeStage.Archived }.map { d ->
                val row = AppKnowledgeRow(d.id, d.display.ifBlank { d.appName }, d.markdown, d.stage)
                if (d.stage != AppKnowledgeStage.Draft) row.copy(replaced = AppKnowledgeTrial.inUse(all, d.appName)?.id != d.id)
                else row.copy(revision = d.revises != null,
                    changedLines = changedLines(d.revises?.let { byId[it] }?.markdown?.let(AppKnowledgeDrafter::facts).orEmpty(), d.markdown))
            }
            return SkillsUi(drafts, installed.sortedBy { it.status == SkillStatus.suspended }.map { row(it.name, it, skills) }, appRows)
        }

        private fun row(id: String, s: PersonalSkill, skills: PersonalSkills? = null): SkillRow {
            val meta = FrontMatter.parse(s.markdown).first
            val word = tr(R.string.skill_placeholder)
            fun shown(t: String) = ai.xianhuang.agent.core.skills.SkillRedactor.forUser(t, word)
            return SkillRow(
                id, s.name, shown((meta["display"] as? String)?.takeIf { it.isNotBlank() } ?: s.name), shown(meta["description"] as? String ?: ""),
                s.markdown, suspended = s.status == SkillStatus.suspended, trial = s.status == SkillStatus.trial,
                canRestore = skills?.revisions(s.name)?.isNotEmpty() == true,
                recent = s.outcomes.takeLast(3).map(::outcomeLabel),
                userCreated = s.createdByUser,
                imported = s.imported,
            )
        }

        /** 更新草稿相对原来那份(技能或 App 知识补充):「+ 」新增的行、「- 」去掉的行(不比空行)。 */
        fun changedLines(old: String, new: String): List<String> {
            val before = old.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            val after = new.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            return after.filter { it !in before }.map { "+ $it" } + before.filter { it !in after }.map { "- $it" }
        }

        private fun outcomeLabel(o: String) = when (o) {
            "verified" -> tr(R.string.verify_passed)
            "unverified" -> tr(R.string.verify_unverified)
            "verifier_rejected" -> tr(R.string.verify_returned)
            else -> tr(R.string.capsule_failed)
        }
    }
}

/** [id] 是草稿编号(已收下的为技能名);[changedLines] 是更新草稿相对原技能改了的行。 */
data class SkillRow(
    val id: String, val name: String, val display: String, val description: String, val markdown: String,
    val suspended: Boolean = false, val trial: Boolean = false, val canRestore: Boolean = false,
    val recent: List<String> = emptyList(), val changedLines: List<String> = emptyList(),
    /** 用户在任务里要求写下的(不是从办成的任务里学来的)。 */
    val userCreated: Boolean = false,
    /** 从别人分享的全文导入的。 */
    val imported: Boolean = false,
)

