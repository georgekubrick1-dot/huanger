package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.xh.XhTabs as SegmentedControl
import ai.xianhuang.agent.ui.components.SubPage
import androidx.activity.compose.BackHandler
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

private val SKILL_TAB_TAGS = SkillTab.entries.map { "skills-tab-${it.name}" }

/**
 * 侧栏「技能」:怎么办、哪儿停,晃儿照着办。两段:个人(收下的个人技能、导入入口、在用的 App 知识,内容在 [SkillsSection])、
 * 待确认(技能与 App 知识草稿)。内置技能随 App 自带、用户改不了,0.6.18 起不在这里列(只占地方,还让人以为学到了)。
 * 记忆另有一页([MemoryScreen])。
 */
@Composable
fun SkillsScreen(vm: MemoryViewModel, onBack: () -> Unit) = ai.xianhuang.agent.ui.xh.XhPage {
    BackHandler(onBack = onBack)
    val ui by vm.ui.collectAsState()
    SubPage(stringResource(R.string.memory_skills), onBack, Modifier.testTag("skills-page")) {
        val pendingLabel = if (ui.skillPendingCount > 0) stringResource(R.string.memory_pending_n, ui.skillPendingCount) else stringResource(R.string.memory_pending)
        SegmentedControl(
            listOf(stringResource(R.string.skills_personal), pendingLabel),
            SkillTab.entries.indexOf(ui.skillTab), { vm.select(SkillTab.entries[it]) }, tags = SKILL_TAB_TAGS,
        )
        when (ui.skillTab) {
            SkillTab.Mine -> SkillsSection(vm, ui.skills, pending = false)
            SkillTab.Pending -> {
                if (ui.skillPendingCount == 0) {
                    GroupLabel("")
                    EmptyNote(stringResource(R.string.memory_nothing_pending))
                }
                SkillsSection(vm, ui.skills, pending = true)
            }
        }
    }
    ui.message?.let { m ->
        AlertDialog(onDismissRequest = vm::dismissMessage, text = { Text(m) }, confirmButton = { TextButton(vm::dismissMessage) { Text(stringResource(R.string.ok_got_it)) } })
    }
}
