package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.replay.ReplayLocal
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.HuangerSwitch
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RadioRow
import ai.xianhuang.agent.core.decision.DecisionMode

/** 一个工程开关:[id] 用作测试标签,[change] 算出改过这一项之后的整组开关。 */
data class DevSwitch(
    val id: String, val title: String, val subtitle: String, val checked: Boolean, val change: (Boolean) -> SpeedFlags,
)

/** 开发者选项的两组:速度(已验证、默认多半开着)和实验(默认关)。开关的值与存储([SpeedFlags])不变。 */
object DeveloperSwitches {
    fun speed(flags: SpeedFlags): List<DevSwitch> = listOf(
        DevSwitch("adaptive-vision", tr(R.string.dev_adaptive), tr(R.string.dev_adaptive_sub), flags.adaptiveVision) { flags.copy(adaptiveVision = it) },
        DevSwitch("inline-screen", tr(R.string.dev_inline), tr(R.string.dev_inline_sub), flags.inlineScreen) { flags.copy(inlineScreen = it) },
        DevSwitch("batch-steps", tr(R.string.dev_batch), tr(R.string.dev_batch_sub), flags.batchSteps) { flags.copy(batchSteps = it) },
        DevSwitch("deep-links", tr(R.string.dev_deep_links), tr(R.string.dev_deep_links_sub), flags.deepLinks) { flags.copy(deepLinks = it) },
        DevSwitch("light-steps", tr(R.string.dev_light), tr(R.string.dev_light_sub), flags.lightSteps) { flags.copy(lightSteps = it) },
    )

    fun experimental(flags: SpeedFlags): List<DevSwitch> = listOf(
        DevSwitch("parallel-tasks", tr(R.string.dev_parallel), tr(R.string.dev_parallel_sub), flags.parallelTasks) { flags.copy(parallelTasks = it) },
        DevSwitch("structured-compaction", tr(R.string.dev_compaction), tr(R.string.dev_compaction_sub), flags.structuredCompaction) { flags.copy(structuredCompaction = it) },
    )
}

/** 「照上次走通的路线做」三档(本机设定,见 [ai.xianhuang.agent.core.replay.ReplayPolicy])的文字。 */
object ReplayCopy {
    fun label(m: ReplayLocal): String = when (m) {
        ReplayLocal.Auto -> tr(R.string.dev_replay_auto)
        ReplayLocal.On -> tr(R.string.dev_replay_on)
        ReplayLocal.Off -> tr(R.string.dev_replay_off)
    }

    fun detail(m: ReplayLocal): String = when (m) {
        ReplayLocal.Auto -> tr(R.string.dev_replay_auto_sub)
        ReplayLocal.On -> tr(R.string.dev_replay_sub)
        ReplayLocal.Off -> tr(R.string.dev_replay_off_sub)
    }
}

/** 「决策模型」三档的文字。 */
object DecisionCopy {
    fun label(m: DecisionMode): String = when (m) {
        DecisionMode.Off -> tr(R.string.dev_decision_off)
        DecisionMode.Shadow -> tr(R.string.dev_decision_shadow)
        DecisionMode.On -> tr(R.string.dev_decision_on)
    }

    fun detail(m: DecisionMode): String = when (m) {
        DecisionMode.Off -> tr(R.string.dev_decision_off_sub)
        DecisionMode.Shadow -> tr(R.string.dev_decision_shadow_sub)
        DecisionMode.On -> tr(R.string.dev_decision_on_sub)
    }
}

val DEVELOPER_NOTE: String get() = tr(R.string.dev_note)

/** 当前看图模型的「看图定位已验证」:[model] 是它的模型名。 */
data class GroundingSetting(val model: String, val verified: Boolean)

object GroundingCopy {
    val GROUP: String get() = tr(R.string.cap_vision)
    val TITLE: String get() = tr(R.string.dev_grounding)

    fun subtitle(model: String) = tr(R.string.dev_grounding_sub, model)
}

/**
 * 设置 › 高级与其他 › 开发者选项:速度和实验两组开关;
 * 有看图模型时另有它的「看图定位已验证」([grounding] 为 null 时不显示);最后是「运行统计」的入口([onOpenRunStats] 为 null 时不显示)。
 */
@Composable
fun DeveloperOptionsScreen(
    speed: SpeedFlags,
    onSpeed: (SpeedFlags) -> Unit,
    onBack: () -> Unit,
    grounding: GroundingSetting? = null,
    onGrounding: (Boolean) -> Unit = {},
    onOpenRunStats: (() -> Unit)? = null,
    /** 「业务页用 React Native」的当前值;null 不显示这一行。 */
    rnBizPages: Boolean? = null,
    onRnBizPages: (Boolean) -> Unit = {},
    /** 「业务页组件画廊」(RN 公共组件深浅色验收页);null 不显示这一行(没登录、或正式包)。 */
    onOpenRnGallery: (() -> Unit)? = null,
    /** 「决策模型」的当前档;null 不显示这一组(用自己的模型时没有这个后端)。 */
    decisionMode: DecisionMode? = null,
    onDecisionMode: (DecisionMode) -> Unit = {},
    /** 「照上次走通的路线做」本机设定(跟随服务端放行 / 强制开 / 强制关);null 不显示这一组。 */
    replayLocal: ReplayLocal? = null,
    onReplayLocal: (ReplayLocal) -> Unit = {},
) {
    PageScaffold(tr(R.string.settings_developer), onBack) {
        GroupLabel(tr(R.string.dev_speed))
        SwitchGroup(DeveloperSwitches.speed(speed), onSpeed)
        GroupLabel(tr(R.string.dev_experiments))
        SwitchGroup(DeveloperSwitches.experimental(speed), onSpeed)
        if (replayLocal != null) {
            GroupLabel(tr(R.string.dev_replay))
            GroupCard {
                ReplayLocal.entries.forEachIndexed { i, m ->
                    RadioRow(ReplayCopy.label(m), selected = m == replayLocal, onClick = { onReplayLocal(m) }, subtitle = ReplayCopy.detail(m), first = i == 0)
                }
            }
        }
        if (rnBizPages != null) {
            GroupCard {
                ListRow(null, tr(R.string.dev_rn_biz), tr(R.string.dev_rn_biz_sub), first = true, onClick = { onRnBizPages(!rnBizPages) }) {
                    HuangerSwitch(rnBizPages, onRnBizPages, Modifier.testTag("dev-rn-biz-pages"))
                }
                if (onOpenRnGallery != null) {
                    ListRow(null, tr(R.string.dev_rn_gallery), tr(R.string.dev_rn_gallery_sub), onClick = onOpenRnGallery) { RowChevron() }
                }
            }
        }
        if (decisionMode != null) {
            GroupLabel(tr(R.string.dev_decision))
            GroupCard {
                DecisionMode.entries.forEachIndexed { i, m ->
                    RadioRow(DecisionCopy.label(m), selected = m == decisionMode, onClick = { onDecisionMode(m) }, subtitle = DecisionCopy.detail(m), first = i == 0)
                }
            }
        }
        if (grounding != null) {
            GroupLabel(GroundingCopy.GROUP)
            GroupCard {
                ListRow(null, GroundingCopy.TITLE, GroundingCopy.subtitle(grounding.model), first = true, onClick = { onGrounding(!grounding.verified) }) {
                    HuangerSwitch(grounding.verified, onGrounding, Modifier.testTag("dev-grounding-verified"))
                }
            }
        }
        if (onOpenRunStats != null) {
            GroupLabel(tr(R.string.dev_run_log))
            GroupCard {
                ListRow(null, RunMetricsCopy.STATS_TITLE, RunMetricsCopy.STATS_SUBTITLE, first = true, onClick = onOpenRunStats) { RowChevron() }
            }
        }
        FooterNote(DEVELOPER_NOTE)
    }
}

@Composable
private fun SwitchGroup(switches: List<DevSwitch>, onSpeed: (SpeedFlags) -> Unit) {
    GroupCard {
        switches.forEachIndexed { i, s ->
            // 整行都能点:开关小,行大
            ListRow(null, s.title, s.subtitle, first = i == 0, onClick = { onSpeed(s.change(!s.checked)) }) {
                HuangerSwitch(s.checked, { onSpeed(s.change(it)) }, Modifier.testTag("dev-${s.id}"))
            }
        }
    }
}
