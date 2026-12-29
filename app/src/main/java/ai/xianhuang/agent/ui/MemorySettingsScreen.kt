package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.memory.MemoryRuntime
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.SubPage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

/**
 * 设置 › 记忆:记忆相关的开关都在这里(使用记忆、自动记住、记住做过的事、从做过的事里学、定期整理)。
 * 侧栏「记忆」页的三个页签(记忆、待确认、懂你)和技能页只看、改、删,不放开关。
 */
@Composable
fun MemorySettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val runtime = remember { MemoryRuntime.of(context) }
    val settings = remember { runtime.settings() }
    val sw by settings.switches.collectAsState()
    SubPage(stringResource(R.string.memory_settings_title), onBack, Modifier.testTag("memory-settings")) {
        GroupLabel(stringResource(R.string.memory_memory))
        GroupCard {
            SwitchRow(stringResource(R.string.memory_use), stringResource(R.string.memory_use_sub), sw.useMemory, first = true) { on -> settings.update { it.copy(useMemory = on) } }
            SwitchRow(stringResource(R.string.memory_auto), stringResource(R.string.memory_auto_sub), sw.autoRemember) { on -> settings.update { it.copy(autoRemember = on) } }
            SwitchRow(stringResource(R.string.memory_tasks), stringResource(R.string.memory_tasks_sub), sw.rememberTasks) { on -> settings.update { it.copy(rememberTasks = on) } }
            SwitchRow(stringResource(R.string.memory_learn), stringResource(R.string.memory_learn_sub), sw.learnSkills) { on -> settings.update { it.copy(learnSkills = on) } }
        }
        // 商店包不排后台定期整理(DreamRuntime.reschedule),开关不给,只在「懂你」页手动「立即整理」
        if (!ai.xianhuang.agent.BuildConfig.STORE) {
            GroupLabel(stringResource(R.string.dream_tab))
            GroupCard {
                SwitchRow(stringResource(R.string.dream_switch), stringResource(R.string.dream_switch_sub), sw.dream, first = true) { on ->
                    settings.update { it.copy(dream = on) }
                }
            }
        }
    }
}
