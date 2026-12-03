package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.settings.AppGrantList
import ai.xianhuang.agent.settings.AskFirstCard
import ai.xianhuang.agent.settings.AskFirstStore
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerSwitch
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.SettingsLookScope
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.xh.XhIcon
import ai.xianhuang.agent.ui.xh.XhIconImage
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** 安全中心 › 应用权限 里的几页:[Menu] 是应用权限本页(0.7.2.2 起一页铺开),[List] 应用授权列表、[Access] 应用访问是二级页。 */
enum class AppPermPage { Menu, List, Access }

/**
 * 安全中心 › 「应用权限」(路由 `Route.AppPermissions`)。0.7.2.2 起一页铺开,从上到下:
 * 1. 「允许晃儿智能授权」总开关(默认开,[AskFirstStore.smartGrantOn]):系统授权框按 App 场景只授最小必要的权限
 *    (见 core 的 SmartGrant);关掉后先问卡上多一项「允许晃儿智能授权」,选了把它重新打开;
 * 2. 应用授权列表([AppGrantListScreen]):按 App 列已授权 / 晃儿授权的 / 以后允许智能授权的;
 * 3. 应用访问:和 0.7.2.1 一样,点进去是原来的页([AppAccessScreen]);
 * 4. 其他授权:「全部允许」(解除限制,`SafetyUnlocks.systemSettings`)和以前选过的「以后都允许」,可撤销。
 * 旧的 设置 › 应用访问 / 设置 › 应用权限 入口重定向到这里([start])。二级页返回回本页,本页返回回上一页。
 */
@Composable
fun AppPermissionsScreen(
    onBack: () -> Unit,
    start: AppPermPage = AppPermPage.Menu,
    store: AskFirstStore = (LocalContext.current.applicationContext as HuangerApp).askFirst,
    /** 系统层撤销:开新对话并把这句话填进输入框;null 时不显示系统层的撤销按钮。 */
    onAskHuanger: ((String) -> Unit)? = null,
    /** 「应用访问」页要不要让模型给应用分类(截图测试里关掉)。 */
    classifyApps: Boolean = true,
    /** 有任务在跑时开不了「全部允许」(关可以)。 */
    taskRunning: Boolean = false,
    /** 应用授权列表读本机应用;测试里替换。 */
    loadApps: (suspend () -> List<AppGrantList.App>)? = null,
) = SettingsLookScope {
    var page by rememberSaveable { mutableStateOf(start) }
    val toMenu = { page = AppPermPage.Menu }
    if (page != AppPermPage.Menu) BackHandler(onBack = toMenu)
    ai.xianhuang.agent.ui.components.SubPageStates(AppPermPage.Menu, page) {
        when (page) {
            AppPermPage.Menu -> AppPermissionsMain(onBack = onBack, onOpen = { page = it }, store = store, taskRunning = taskRunning)
            AppPermPage.List -> AppGrantListScreen(onBack = toMenu, store = store, onAskHuanger = onAskHuanger, loadApps = loadApps)
            AppPermPage.Access -> AppAccessScreen(onBack = toMenu, classifyApps = classifyApps)
        }
    }
}

/** 应用权限本页:智能授权总开关、应用授权列表入口、应用访问入口,下面是其他授权。 */
@Composable
fun AppPermissionsMain(
    onBack: () -> Unit,
    onOpen: (AppPermPage) -> Unit,
    store: AskFirstStore = (LocalContext.current.applicationContext as HuangerApp).askFirst,
    taskRunning: Boolean = false,
    /** 「全部允许」此刻的值和改法;默认读写 `FeatureFlags.unlocks().systemSettings`(测试里可替换)。 */
    allowAll: Boolean? = null,
    onAllowAll: ((Boolean) -> Unit)? = null,
) = SettingsLookScope {
    val smart by store.smartGrantOn.collectAsState()
    PageScaffold(stringResource(R.string.app_perm_title), onBack, Modifier.testTag("app-perm-menu")) {
        GroupCard(Modifier.testTag("app-perm-smart")) {
            ListRow(HuangerIcons.Shield, stringResource(R.string.app_perm_smart_title), stringResource(R.string.app_perm_smart_sub), first = true,
                onClick = { store.setSmartGrant(!smart) }) {
                HuangerSwitch(smart, { store.setSmartGrant(it) }, Modifier.testTag("app-perm-smart-switch"))
            }
        }
        GroupCard {
            ListRow(null, stringResource(R.string.app_perm_list_title), stringResource(R.string.app_perm_list_sub), first = true,
                leading = { XhIconImage(XhIcon.CheckCircle) }, leadingWidth = 28.dp,
                onClick = { onOpen(AppPermPage.List) }) { Box(Modifier.testTag("app-perm-menu-List")) { RowChevron() } }
            ListRow(null, stringResource(R.string.appaccess_title), stringResource(R.string.app_perm_menu_access_sub),
                leading = { XhIconImage(XhIcon.Shield) }, leadingWidth = 28.dp,
                onClick = { onOpen(AppPermPage.Access) }) { Box(Modifier.testTag("app-perm-menu-Access")) { RowChevron() } }
        }
        OtherGrants(store, taskRunning, allowAll, onAllowAll)
    }
}

/**
 * 其他授权:「全部允许」总开关(0.7.2.1 从 设置 › 任务运行 › 允许更改系统设置 搬来,存储仍是 `SafetyUnlocks.systemSettings`):
 * 开着时所有应用的授权框「允许」、系统开关都不再先问;开要看风险说明并长按([SafetyUnlockRules]),任务进行中开不了,关一点就关。
 * 下面是用户以前选过「以后都允许」的类别(系统开关、删提醒、读验证码短信,和旧版的权限类别),直接撤销,撤销跟着账号同步。
 * 旧版的权限类别 0.7.2.2 起并入智能授权:总开关开着才算数。
 */
@Composable
private fun OtherGrants(store: AskFirstStore, taskRunning: Boolean, allowAll: Boolean?, onAllowAll: ((Boolean) -> Unit)?) {
    val context = LocalContext.current
    val flags = remember { ai.xianhuang.agent.settings.FeatureFlags.get(context) }
    var stored by remember { mutableStateOf(allowAll ?: flags.unlocks().systemSettings) }
    val allOn = allowAll ?: stored
    val setAll: (Boolean) -> Unit = onAllowAll ?: { on -> flags.setUnlocks(flags.unlocks().copy(systemSettings = on)); stored = on }
    var askingAll by remember { mutableStateOf(false) }
    val turnAll: (Boolean) -> Unit = { on -> if (!on) setAll(false) else if (SafetyUnlockRules.canTurnOn(taskRunning)) askingAll = true }
    val entries by store.entries.collectAsState()
    val granted = entries.values.filter { it.granted }.sortedByDescending { it.at }
    val format = DateFormat.getDateInstance(DateFormat.MEDIUM)
    GroupLabel(stringResource(R.string.app_perm_other_label))
    FooterNote(stringResource(R.string.app_perm_other_note))
    GroupCard(Modifier.testTag("app-perm-allow-all")) {
        ListRow(HuangerIcons.Gear, stringResource(R.string.app_perm_all_title),
            stringResource(if (taskRunning && !allOn) R.string.app_perm_all_running else R.string.app_perm_all_sub), first = true,
            onClick = { turnAll(!allOn) }) {
            HuangerSwitch(allOn, turnAll, Modifier.testTag("work-system-settings"), enabled = allOn || !taskRunning)
        }
    }
    if (granted.isNotEmpty()) GroupCard(Modifier.testTag("askfirst-grants")) {
        granted.forEachIndexed { i, e ->
            val since = stringResource(R.string.askfirst_settings_since, format.format(Date(e.at)))
            val covered = allOn && coveredByAllowAll(e.category)
            ListRow(HuangerIcons.Shield, AskFirstCard.categoryName(e.category),
                if (covered) since + " · " + stringResource(R.string.app_perm_all_covered) else since, first = i == 0) {
                TextButton(onClick = { store.revoke(e.category) }, modifier = Modifier.testTag("askfirst-revoke-${e.category}")) {
                    Text(stringResource(R.string.askfirst_settings_revoke), color = HuangerTheme.colors.bad)
                }
            }
        }
    }
    if (granted.size > 1) TextButton(onClick = store::revokeAll, modifier = Modifier.testTag("askfirst-revoke-all")) {
        Text(stringResource(R.string.askfirst_settings_revoke_all), color = HuangerTheme.colors.bad)
    }
    if (askingAll) {
        AlertDialog(
            onDismissRequest = { askingAll = false },
            title = { Text(stringResource(R.string.unlock_risk_title, stringResource(R.string.app_perm_all_title))) },
            text = {
                Column {
                    Text(stringResource(R.string.unlock_risk_body))
                    HoldButton(Modifier.padding(top = 16.dp), enabled = !taskRunning) { held ->
                        if (held >= SafetyUnlockRules.HOLD_MS && SafetyUnlockRules.canTurnOn(taskRunning)) setAll(true)
                        askingAll = false
                    }
                }
            },
            confirmButton = { TextButton({ askingAll = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * 应用权限 › 应用授权列表(0.7.2.2):按 App 列三类([AppGrantList]):已授权(系统此刻的真实授权,PackageManager 读)、
 * 晃儿授权的(晃儿在授权框上点过的,带档位、凭什么点的和日期;「始终 / 使用期间」可交给晃儿去系统设置撤销)、
 * 以后允许智能授权的(总开关开着时)。
 */
@Composable
fun AppGrantListScreen(
    onBack: () -> Unit,
    store: AskFirstStore = (LocalContext.current.applicationContext as HuangerApp).askFirst,
    onAskHuanger: ((String) -> Unit)? = null,
    loadApps: (suspend () -> List<AppGrantList.App>)? = null,
) = SettingsLookScope {
    val context = LocalContext.current
    val system by store.systemGrants.collectAsState()
    val smart by store.smartGrantOn.collectAsState()
    val entries by store.entries.collectAsState()
    var apps by remember { mutableStateOf<List<AppGrantList.App>?>(null) }
    LaunchedEffect(Unit) {
        apps = runCatching {
            loadApps?.invoke() ?: withContext(Dispatchers.IO) { AppGrantList.read(context.packageManager, context.packageName) }
        }.getOrDefault(emptyList())
    }
    val format = DateFormat.getDateInstance(DateFormat.MEDIUM)
    PageScaffold(stringResource(R.string.app_perm_list_title), onBack, Modifier.testTag("app-perm-list")) {
        FooterNote(stringResource(R.string.app_perm_list_intro))
        val loaded = apps
        if (loaded == null) {
            GroupCard { ListRow(null, stringResource(R.string.app_perm_list_loading), first = true) }
            return@PageScaffold
        }
        // smart / entries 变了要重算「以后允许智能授权的」
        val rows = remember(loaded, system, smart, entries) { AppGrantList.build(loaded, system, store::smartFor) }
        if (rows.isEmpty()) GroupCard { ListRow(null, stringResource(R.string.app_perm_list_empty), first = true) }
        val none = stringResource(R.string.app_perm_list_none)
        rows.forEach { row ->
            val app = row.label.ifBlank { stringResource(R.string.app_perm_unknown_app) }
            GroupCard(Modifier.testTag("app-perm-app-${row.packageName ?: row.label}")) {
                ListRow(null, app, first = true)
                ListRow(null, stringResource(R.string.app_perm_list_granted),
                    row.granted.joinToString("、") { permissionLabel(it) }.ifEmpty { none })
                ListRow(null, stringResource(R.string.app_perm_list_huanger), if (row.byHuanger.isEmpty()) none else null)
                row.byHuanger.forEach { g ->
                    val perm = permissionLabel(g.permission)
                    val scope = scopeLabel(g.scope)
                    ListRow(null, "· $perm", stringResource(R.string.app_perm_row_sub, scope, byLabel(g.by), format.format(Date(g.at)))) {
                        val lasting = g.scope == AskFirst.GrantScope.Always || g.scope == AskFirst.GrantScope.WhileUsing
                        if (lasting && onAskHuanger != null) {
                            val prompt = stringResource(R.string.app_perm_revoke_prompt, app, perm, scope)
                            TextButton(onClick = { onAskHuanger(prompt) }, modifier = Modifier.testTag("app-perm-revoke-${row.label}|${g.permission}")) {
                                Text(stringResource(R.string.app_perm_revoke_system), color = HuangerTheme.colors.bad)
                            }
                        }
                    }
                }
                ListRow(null, stringResource(R.string.app_perm_list_smart),
                    row.smart.joinToString("、") { permissionLabel(it) }.ifEmpty { none })
            }
        }
    }
}

/**
 * 「全部允许」(`SafetyUnlocks.systemSettings`)覆盖哪些以后都允许的类别:系统授权框(`permission:`)和系统开关(`toggle:`),
 * 和 [ai.xianhuang.agent.core.action.SafetyUnlocks.covers] 里 Permission、Toggle 两类一致;读短信、删提醒等不在内。
 */
internal fun coveredByAllowAll(category: String): Boolean = category.startsWith("permission:") || category.startsWith("toggle:")

/** 权限种类的名字(`location` → 位置信息);认不出照原样。 */
private fun permissionLabel(key: String): String =
    // 验证卡里允许读短信记的是「读验证码短信」(0.7.1.2),不和短信权限框混成「短信 · 短信」
    if (key == ai.xianhuang.agent.core.action.VerifyCode.SMS_PERMISSION) AskFirstCard.categoryName(ai.xianhuang.agent.core.action.VerifyCode.SMS_READ)
    else AskFirstCard.permissionName("permission:$key") ?: key

@Composable
private fun scopeLabel(scope: AskFirst.GrantScope): String = stringResource(when (scope) {
    AskFirst.GrantScope.Always -> R.string.app_perm_scope_always
    AskFirst.GrantScope.WhileUsing -> R.string.app_perm_scope_while
    AskFirst.GrantScope.Once -> R.string.app_perm_scope_once
    AskFirst.GrantScope.Deny -> R.string.app_perm_scope_deny
})

@Composable
private fun byLabel(by: String): String = stringResource(when (by) {
    "always" -> R.string.app_perm_by_always
    "unlocked" -> R.string.app_perm_by_unlocked
    "smart" -> R.string.app_perm_by_smart
    else -> R.string.app_perm_by_once
})
