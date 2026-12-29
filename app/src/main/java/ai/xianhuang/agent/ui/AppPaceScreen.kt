package ai.xianhuang.agent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.cap.phone.a11y.launchableApps
import ai.xianhuang.agent.core.cap.phone.OperatingPace
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RadioRow
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.components.SearchField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 设置 › 任务运行 › 操作节奏 › 按应用设置:列表里每个 App 单独一档(快/标准/像人),可增可改可删;
 * 没列入的跟随全局档位。第一次打开时内置 careful App 已预置为「像人」(见 [FeatureFlags.appPaceOverrides])。
 * （移植上游 Mika #673）
 */
@Composable
fun AppPaceScreen(global: OperatingPace, flags: FeatureFlags, onBack: () -> Unit) {
    val context = LocalContext.current
    var overrides by remember { mutableStateOf<Map<String, OperatingPace>?>(null) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    var known by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    // 打开页面就读一次(没初始化过会把内置 careful App 预置进去);本机应用清单另读,不发给任何模型
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            overrides = runCatching { flags.appPaceOverrides() }.getOrElse { emptyMap() }
            apps = runCatching { launchableApps(context.packageManager, context.packageName) }.getOrElse { emptyList() }
            known = runCatching {
                val catalog = GuideCatalog.loadBundled()
                overrides.orEmpty().keys.mapNotNull { pkg -> catalog.appDisplay(pkg)?.let { pkg to it } }.toMap()
            }.getOrElse { emptyMap() }
        }
    }
    fun apply(next: Map<String, OperatingPace>) {
        overrides = next
        flags.setAppPaceOverrides(next)
    }
    fun labelOf(pkg: String): String = apps.firstOrNull { it.first == pkg }?.second ?: known[pkg] ?: pkg

    PageScaffold(stringResource(R.string.settings_pace_per_app), onBack, Modifier.testTag("app-pace-page")) {
        FooterNote(stringResource(R.string.settings_pace_per_app_intro, paceName(global)))
        val list = overrides
        if (list != null && list.isEmpty()) {
            FooterNote(stringResource(R.string.settings_pace_per_app_empty))
        } else if (list != null) {
            GroupCard {
                list.entries.sortedBy { labelOf(it.key) }.forEachIndexed { i, (pkg, pace) ->
                    ListRow(
                        null, labelOf(pkg), pkg, first = i == 0,
                        onClick = { editing = pkg },
                    ) { RowValue(paceName(pace)); RowChevron() }
                }
            }
        }
        HuangerButton(
            stringResource(R.string.settings_pace_per_app_add), { adding = true },
            Modifier.fillMaxWidth().padding(top = 16.dp).testTag("app-pace-add"),
            kind = ButtonKind.Secondary, size = ButtonSize.Large,
        )
    }
    if (adding) AppPacePickerDialog(
        installed = apps,
        already = overrides.orEmpty().keys,
        onDismiss = { adding = false },
        onPick = { pkg ->
            adding = false
            editing = pkg
        },
    )
    editing?.let { pkg ->
        val current = overrides.orEmpty()[pkg]
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(labelOf(pkg)) },
            text = {
                Column {
                    OperatingPace.entries.forEachIndexed { i, p ->
                        RadioRow(paceName(p), selected = p == current, first = i == 0, onClick = {
                            apply(overrides.orEmpty() + (pkg to p))
                            editing = null
                        })
                    }
                    if (current != null) RadioRow(stringResource(R.string.settings_pace_per_app_remove), selected = false, onClick = {
                        apply(overrides.orEmpty() - pkg)
                        editing = null
                    })
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** 添加 App:本机装了的 App 里搜一个(包名或名字),已设置过的不再出现。 */
@Composable
private fun AppPacePickerDialog(
    installed: List<Pair<String, String>>,
    already: Set<String>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val candidates = remember(installed, already, search) {
        installed.filter { (pkg, label) -> pkg !in already && (pkg.contains(search, true) || label.contains(search, true)) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_pace_per_app_add)) },
        text = {
            Column {
                SearchField(search, { search = it }, stringResource(R.string.settings_pace_per_app_search), Modifier.padding(bottom = 8.dp))
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (candidates.isEmpty()) FooterNote(stringResource(R.string.settings_pace_per_app_none))
                    candidates.forEachIndexed { i, (pkg, label) ->
                        ListRow(null, label, pkg, first = i == 0, onClick = { onPick(pkg) })
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun paceName(p: OperatingPace): String = stringResource(
    when (p) {
        OperatingPace.FAST -> R.string.settings_pace_fast
        OperatingPace.STANDARD -> R.string.settings_pace_standard
        OperatingPace.HUMAN -> R.string.settings_pace_human
    },
)
