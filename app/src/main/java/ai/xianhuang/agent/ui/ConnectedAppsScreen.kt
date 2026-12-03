package ai.xianhuang.agent.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.ui.biz.rememberNetBitmap
import ai.xianhuang.agent.core.cap.mcp.McpAuthType
import ai.xianhuang.agent.core.cap.mcp.McpConnectFlow
import ai.xianhuang.agent.core.cap.mcp.McpConnector
import ai.xianhuang.agent.core.cap.mcp.McpConnectorAuth
import ai.xianhuang.agent.core.cap.mcp.McpConnectorCatalog
import ai.xianhuang.agent.core.cap.mcp.McpConnectorField
import ai.xianhuang.agent.core.cap.mcp.McpConnectorRegion
import ai.xianhuang.agent.core.cap.mcp.McpFieldType
import ai.xianhuang.agent.settings.McpHealth
import ai.xianhuang.agent.settings.McpServerConfig
import ai.xianhuang.agent.settings.McpServerStore
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.components.BarIconButton
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.CapabilityTag
import ai.xianhuang.agent.ui.components.EmptyNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.components.PillTone
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.SearchField
import ai.xianhuang.agent.ui.components.SelectChip
import ai.xianhuang.agent.ui.components.StatusPill
import ai.xianhuang.agent.ui.components.TagTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.ui.xh.XhButton
import ai.xianhuang.agent.ui.xh.XhButtonSize
import kotlinx.coroutines.launch

/** 接入流程走到哪一步(界面上的「授权中 / 验证中」)。 */
sealed interface ConnectPhase {
    /** 正在授权:[app] 是拉起的对方 App 名字,为 null 表示在网页里。[fellBack] 拉端失败已改走网页。 */
    data class Authorizing(val type: McpAuthType, val app: String? = null, val fellBack: Boolean = false) : ConnectPhase
    data object Testing : ConnectPhase
}

/** 「连接应用」的数据与动作;和 [McpServerStore] 分开,界面测试直接喂假的。 */
interface ConnectedAppsActions {
    /**
     * 按目录描述接入:授权(拉端 → 网页授权,或用填的 Key)→ initialize + tools/list,成功才保存。
     * [values] 是表单字段(密钥字段 id 也在里面);[reauthorize] 丢掉旧令牌重新授权。返回工具名。
     */
    suspend fun connect(
        connector: McpConnector,
        values: Map<String, String>,
        reauthorize: Boolean = false,
        phase: (ConnectPhase) -> Unit = {},
    ): Result<List<String>>

    /** 重新检测一个已接入的应用。 */
    suspend fun check(connector: McpConnector): Result<List<String>>
    fun disconnect(connector: McpConnector)
    /** 在 Custom Tabs 里打开(取 Key 的页面、帮助链接)。 */
    fun openPage(url: String)
}

/** 已接入的一个应用:目录条目 + 最近一次健康状态 + 上次填的非密字段 + 是否已存有所需凭据。 */
data class ConnectedApp(
    val connector: McpConnector,
    val health: McpHealth?,
    val fields: Map<String, String> = emptyMap(),
    val hasCredentials: Boolean = true,
)

private sealed interface AppsRoute {
    data object List : AppsRoute
    data object Pick : AppsRoute
    data class Setup(val id: String, val reauth: Boolean = false) : AppsRoute
    data class Detail(val id: String) : AppsRoute
}

/** 设置 › 连接应用:已接入列表 →「+」选择页 → 按目录生成的接入流程;详情里看工具、重新授权、断开。 */
@Composable
fun ConnectedAppsScreen(
    store: McpServerStore,
    onBack: () -> Unit,
    catalog: McpConnectorCatalog = remember(store) { store.catalog() },
) {
    val context = LocalContext.current
    val servers by store.servers.collectAsState()
    val health by store.health.collectAsState()
    val apps = store.catalogServers(servers).mapNotNull { cfg ->
        catalog.byId(cfg.connectorId!!)?.let {
            ConnectedApp(it, health[cfg.id], cfg.connectorFields, hasCredentials = store.hasCredentials(cfg, it))
        }
    }
    val actions = remember(store) { StoreConnectedAppsActions(context, store) }
    ConnectedAppsFlow(catalog, apps, actions, onBack)
}

/** 页面之间的跳转;不带状态源,测试直接用。 */
@Composable
internal fun ConnectedAppsFlow(
    catalog: McpConnectorCatalog,
    apps: List<ConnectedApp>,
    actions: ConnectedAppsActions,
    onBack: () -> Unit,
    initialRegion: McpConnectorRegion = defaultConnectorRegion(LocalConfiguration.current.locales[0]),
    /** 截图用:直接停在某一页。 */
    startAt: String? = null,
) {
    var route by remember {
        mutableStateOf<AppsRoute>(
            when {
                startAt == "pick" -> AppsRoute.Pick
                startAt?.startsWith("setup:") == true -> AppsRoute.Setup(startAt.removePrefix("setup:"))
                startAt?.startsWith("detail:") == true -> AppsRoute.Detail(startAt.removePrefix("detail:"))
                else -> AppsRoute.List
            },
        )
    }
    val busy = remember { mutableStateMapOf<String, Boolean>() }
    if (route != AppsRoute.List) BackHandler { route = if (route is AppsRoute.Setup) AppsRoute.Pick.takeIf { apps.none { a -> a.connector.id == (route as AppsRoute.Setup).id } } ?: AppsRoute.List else AppsRoute.List }
    when (val r = route) {
        AppsRoute.List -> ConnectedAppsList(apps, busy, onBack, onAdd = { route = AppsRoute.Pick }, onOpen = { route = AppsRoute.Detail(it.id) })
        AppsRoute.Pick -> AppPickerPage(catalog, apps.map { it.connector.id }.toSet(), initialRegion,
            onBack = { route = AppsRoute.List }, onPick = { c -> route = if (apps.any { it.connector.id == c.id }) AppsRoute.Detail(c.id) else AppsRoute.Setup(c.id) })
        is AppsRoute.Setup -> catalog.byId(r.id)?.let { c ->
            AppSetupPage(c, apps.firstOrNull { it.connector.id == c.id }?.fields.orEmpty(), r.reauth, actions,
                onBusy = { b -> if (b) busy[c.id] = true else busy.remove(c.id) },
                onBack = { route = if (apps.any { it.connector.id == c.id }) AppsRoute.Detail(c.id) else AppsRoute.Pick },
                onDone = { route = AppsRoute.Detail(c.id) })
        } ?: run { route = AppsRoute.List }
        is AppsRoute.Detail -> apps.firstOrNull { it.connector.id == r.id }?.let { app ->
            AppDetailPage(app, actions, onBack = { route = AppsRoute.List },
                onReauthorize = { route = AppsRoute.Setup(app.connector.id, reauth = true) },
                onDisconnected = { route = AppsRoute.List })
        } ?: run { route = AppsRoute.List }
    }
}

/** 列表里一行的状态。 */
internal enum class AppRowState { Ok, Reauthorize, Failed, Authorizing, Unknown }

internal fun appRowState(app: ConnectedApp, busy: Boolean): AppRowState {
    if (busy) return AppRowState.Authorizing
    if (!app.hasCredentials) {
        return if (app.connector.auth == McpConnectorAuth.Key) AppRowState.Failed else AppRowState.Reauthorize
    }
    val h = app.health ?: return AppRowState.Unknown
    if (h.ok) return AppRowState.Ok
    val kind = McpConnectFlow.classify(Exception(h.message.orEmpty()),
        if (app.connector.auth == McpConnectorAuth.Key) McpAuthType.Key else McpAuthType.OAuth)
    return if (kind == McpConnectFlow.Failure.Reauthorize) AppRowState.Reauthorize else AppRowState.Failed
}

@Composable
private fun ConnectedAppsList(
    apps: List<ConnectedApp>,
    busy: Map<String, Boolean>,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onOpen: (McpConnector) -> Unit,
) {
    val chinese = LocalConfiguration.current.locales[0]?.language == "zh"
    PageScaffold(stringResource(R.string.connectors_title), onBack, actions = {
        Box(Modifier.testTag("apps-add")) { BarIconButton(HuangerIcons.Plus, stringResource(R.string.apps_add), onAdd) }
    }) {
        Text(stringResource(R.string.connectors_intro), Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            style = HuangerType.Caption, color = HuangerTheme.colors.ink3)
        if (apps.isEmpty()) {
            EmptyNote(stringResource(R.string.apps_empty), Modifier.testTag("apps-empty"))
            HuangerButton(stringResource(R.string.apps_add), onAdd, Modifier.fillMaxWidth().testTag("apps-add-first"), kind = ButtonKind.Secondary)
            return@PageScaffold
        }
        GroupCard {
            apps.forEachIndexed { i, app ->
                val c = app.connector
                key(c.id) {
                    val state = appRowState(app, busy[c.id] == true)
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(c) }.padding(horizontal = 14.dp, vertical = 12.dp).testTag("app-${c.id}"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AppIcon(c, chinese, 36)
                        Column(Modifier.weight(1f)) {
                            NameWithTags(c.displayName(chinese), Modifier.testTag("app-${c.id}-name")) {
                                // 已连的列表里也标出非官方的(0.7.0.3)
                                if (c.isCommunity) CapabilityTag(stringResource(R.string.connectors_community_tag), TagTone.Warn, Modifier.testTag("app-${c.id}-community"))
                            }
                            val (text, color) = when (state) {
                                AppRowState.Ok -> stringResource(R.string.apps_status_ok, app.health!!.tools.size) to HuangerTheme.colors.ok
                                AppRowState.Reauthorize -> stringResource(R.string.apps_status_reauth) to HuangerTheme.colors.warn
                                AppRowState.Failed -> stringResource(R.string.apps_status_failed) to HuangerTheme.colors.warn
                                AppRowState.Authorizing -> stringResource(R.string.apps_status_authorizing) to HuangerTheme.colors.accent
                                AppRowState.Unknown -> stringResource(R.string.connectors_connected) to HuangerTheme.colors.ink3
                            }
                            Text(text, Modifier.testTag("app-${c.id}-status"), style = HuangerType.Hint, color = color)
                        }
                        RowChevron()
                    }
                    if (i < apps.lastIndex && ai.xianhuang.agent.ui.components.LocalSettingsLook.current == null) Box(Modifier.fillMaxWidth().padding(start = 62.dp).height(0.5.dp).background(HuangerTheme.colors.hair))
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppPickerPage(
    catalog: McpConnectorCatalog,
    connected: Set<String>,
    initialRegion: McpConnectorRegion,
    onBack: () -> Unit,
    onPick: (McpConnector) -> Unit,
) {
    val chinese = LocalConfiguration.current.locales[0]?.language == "zh"
    var category by remember { mutableStateOf<String?>(null) }
    var region by remember { mutableStateOf(initialRegion) }
    // 0.7.0.3「第三方 MCP」筛选项:只列非官方(社区开源)的,不分国内海外;国内、海外两页照旧也列第三方,卡上标「第三方」
    var thirdParty by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val scope = ConnectorPickScope(region, thirdParty, query)
    // 搜索时不限地区,免得国内页搜不到 Notion
    val visible = catalog.filter(category, query, scope.region, scope.provider).filter { it.oneTap }
    val categories = catalog.categories.filter { cat -> catalog.connectors.any { it.oneTap && it.category == cat && scope.matches(it) } }
    PageScaffold(stringResource(R.string.apps_pick_title), onBack) {
        SearchField(query, { query = it }, stringResource(R.string.connectors_search), Modifier.testTag("connectors-search"))
        // 0.7.1:英文等语言下三枚放不下一行时折行,不再把最后一枚「Third-party MCP」截掉半个字
        FlowRow(Modifier.fillMaxWidth().padding(top = 10.dp).testTag("connectors-scope-chips"),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(McpConnectorRegion.Cn to R.string.connectors_region_cn, McpConnectorRegion.Intl to R.string.connectors_region_intl).forEach { (r, label) ->
                SelectChip(stringResource(label), !thirdParty && region == r, {
                    region = r
                    thirdParty = false
                    if (catalog.connectors.none { it.oneTap && it.region == r && it.category == category }) category = null
                }, Modifier.testTag("connectors-region-${if (r == McpConnectorRegion.Cn) "cn" else "intl"}"))
            }
            // 目录里没有第三方条目(应用商店精简包只留官方的)就不显示这个筛选
            if (catalog.connectors.any { it.oneTap && it.isCommunity }) SelectChip(stringResource(R.string.connectors_filter_third_party), thirdParty, {
                thirdParty = true
                if (catalog.connectors.none { it.oneTap && it.isCommunity && it.category == category }) category = null
            }, Modifier.testTag("connectors-filter-third-party"))
        }
        if (thirdParty) Text(stringResource(R.string.connectors_filter_third_party_note), Modifier.padding(bottom = 2.dp).testTag("connectors-third-party-note"),
            style = HuangerType.Hint, color = HuangerTheme.colors.warn)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SelectChip(stringResource(R.string.connectors_cat_all), category == null, { category = null }, Modifier.testTag("connectors-cat-all"), small = true)
            categories.forEach { cat ->
                SelectChip(categoryLabel(cat), category == cat, { category = cat }, Modifier.testTag("connectors-cat-$cat"), small = true)
            }
        }
        if (visible.isEmpty()) EmptyNote(stringResource(R.string.connectors_empty))
        visible.forEach { c -> key(c.id) { PickCard(c, chinese, c.id in connected) { onPick(c) } } }
    }
}

/**
 * 连接应用卡片的名称 + 标签(第三方、填 Key…):名称和标签一行放得下就同一行;放不下时标签整体折到下一行,
 * 名称占整列宽度按词换行(0.7.1:以前名称 weight 挤在标签左边,英文长名被断成「(Communi / ty)」)。
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun NameWithTags(name: String, nameModifier: Modifier = Modifier, tags: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(name, nameModifier, style = HuangerType.BodyStrong.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading), color = HuangerTheme.colors.ink)
        // 标签一组走,高度和名称一行(22sp 行高)对齐,和名称同一行时上下居中
        Row(Modifier.heightIn(min = with(androidx.compose.ui.platform.LocalDensity.current) { HuangerType.BodyStrong.lineHeight.toDp() }),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { tags() }
    }
}

@Composable
private fun PickCard(c: McpConnector, chinese: Boolean, connected: Boolean, onClick: () -> Unit) {
    val colors = HuangerTheme.colors
    val soon = !c.connectable
    HuangerCard(Modifier.padding(bottom = 10.dp).testTag("connector-${c.id}").alpha(if (soon) 0.55f else 1f)) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = !soon, onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIcon(c, chinese, 40)
            Column(Modifier.weight(1f)) {
                // 0.7.0.3:名称完整显示,不再截成「n8n 工作流（…」;0.7.1:标签放不下时整体折到下一行,
                // 名称用整列宽度按词换行,不再被标签挤成「(Communi / ty)」
                NameWithTags(c.displayName(chinese), Modifier.testTag("connector-${c.id}-name")) {
                    if (c.isCommunity) {
                        CapabilityTag(
                            stringResource(R.string.connectors_community_tag),
                            TagTone.Warn,
                            Modifier.testTag("connector-${c.id}-community"),
                        )
                    }
                    CapabilityTag(authLabel(c), if (c.auth == McpConnectorAuth.Key) TagTone.Accent else TagTone.Neutral)
                }
                if (c.isCommunity) {
                    Text(
                        stringResource(R.string.connectors_community_card_note),
                        Modifier.testTag("connector-${c.id}-community-note"),
                        style = HuangerType.Hint,
                        color = colors.warn,
                    )
                }
                if (c.trading) Text(stringResource(R.string.connectors_trading), Modifier.testTag("connector-${c.id}-trading"),
                    style = HuangerType.Hint, color = colors.warn)
                // 说明完整显示,不用省略号收尾
                Text(c.description.pick(chinese), Modifier.testTag("connector-${c.id}-desc"), style = HuangerType.Caption, color = colors.ink3)
            }
            when {
                soon -> StatusPill(stringResource(R.string.connectors_soon), PillTone.Neutral, Modifier.testTag("connector-${c.id}-soon"))
                connected -> StatusPill(stringResource(R.string.connectors_connected), PillTone.Ok, Modifier.testTag("connector-${c.id}-state"))
                else -> RowChevron()
            }
        }
    }
}

@Composable
private fun AppSetupPage(
    c: McpConnector,
    previous: Map<String, String>,
    reauth: Boolean,
    actions: ConnectedAppsActions,
    onBusy: (Boolean) -> Unit,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val chinese = LocalConfiguration.current.locales[0]?.language == "zh"
    val colors = HuangerTheme.colors
    val usesPasteUrl = remember(c) { McpConnectFlow.usesPasteUrl(c) }
    val fields = remember(c) { McpConnectFlow.fields(c) }
    val values = remember(c) { mutableStateMapOf<String, String>().apply { putAll(McpConnectFlow.initialValues(c, previous)) } }
    var pastedUrl by remember(c) { mutableStateOf("") }
    var problems by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var pendingConnectValues by remember(c) { mutableStateOf<Map<String, String>?>(null) }
    var phase by remember { mutableStateOf<ConnectPhase?>(null) }
    var result by remember { mutableStateOf<Result<List<String>>?>(null) }
    val scope = rememberCoroutineScope()
    val method = McpConnectFlow.plan(c).firstOrNull()
    val appMethod = McpConnectFlow.plan(c).firstOrNull { it.type == McpAuthType.App }

    androidx.compose.runtime.DisposableEffect(c.id) {
        onDispose { onBusy(false) }
    }

    fun executeConnect(resolvedValues: Map<String, String>) {
        result = null
        phase = ConnectPhase.Authorizing(method?.type ?: McpAuthType.None)
        onBusy(true)
        scope.launch {
            try {
                result = actions.connect(c, resolvedValues, reauth) { phase = it }
                    .onFailure { logConnectFailure(c.id, it, method?.type) }
            } finally {
                phase = null
                onBusy(false)
            }
        }
    }

    fun start() {
        val resolvedValues: Map<String, String> = if (usesPasteUrl) {
            when (val parsed = McpConnectFlow.parsePastedUrl(c, pastedUrl)) {
                is McpConnectFlow.PasteUrlResult.Invalid -> {
                    problems = mapOf(McpConnectFlow.PASTE_URL_FIELD_ID to parsed.reason)
                    return
                }
                is McpConnectFlow.PasteUrlResult.Ok -> {
                    problems = emptyMap()
                    values.clear()
                    values.putAll(parsed.values)
                    parsed.values
                }
            }
        } else {
            val fieldProblems = McpConnectFlow.validate(c, values)
            problems = fieldProblems
            if (fieldProblems.isNotEmpty()) return
            values.toMap()
        }
        if (c.isCommunity) {
            pendingConnectValues = resolvedValues
            return
        }
        executeConnect(resolvedValues)
    }

    PageScaffold(stringResource(R.string.connectors_key_title, c.displayName(chinese)), onBack, bottomBar = {
        val r = result
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            when {
                r?.isSuccess == true -> XhButton(stringResource(R.string.apps_done), onDone, Modifier.fillMaxWidth().testTag("setup-done"), size = XhButtonSize.Large)
                phase != null -> XhButton(stringResource(R.string.connectors_connecting), {}, Modifier.fillMaxWidth().testTag("setup-busy"), size = XhButtonSize.Large, enabled = false)
                else -> XhButton(
                    stringResource(if (r?.isFailure == true) R.string.apps_retry else if (reauth) R.string.apps_reauth else R.string.connectors_connect),
                    ::start, Modifier.fillMaxWidth().testTag("setup-connect"), size = XhButtonSize.Large,
                )
            }
        }
    }) {
        HuangerCard(Modifier.padding(bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppIcon(c, chinese, 48)
                Column(Modifier.weight(1f)) {
                    NameWithTags(c.displayName(chinese)) {
                        if (c.isCommunity) {
                            CapabilityTag(
                                stringResource(R.string.connectors_community_tag),
                                TagTone.Warn,
                                Modifier.testTag("setup-community-tag"),
                            )
                        }
                    }
                    Text(c.description.pick(chinese), style = HuangerType.Caption, color = colors.ink3)
                    if (c.trading) Text(stringResource(R.string.connectors_trading), Modifier.testTag("setup-trading"), style = HuangerType.Hint, color = colors.warn)
                }
            }
        }
        if (c.isCommunity) {
            CommunityDisclaimerBanner(c, chinese, actions, Modifier.padding(bottom = 12.dp).testTag("setup-community-notice"))
        }
        // 授权方式:按目录优先级列出,首选不可用时界面会提示已降级
        GroupLabel(stringResource(R.string.apps_method))
        Text(
            when {
                usesPasteUrl -> stringResource(R.string.apps_method_paste_url)
                method?.type == McpAuthType.App -> stringResource(R.string.apps_method_app, c.displayName(chinese))
                method?.type == McpAuthType.OAuth -> stringResource(R.string.apps_method_oauth)
                method?.type == McpAuthType.Key -> stringResource(R.string.apps_method_key)
                else -> stringResource(R.string.apps_method_none)
            },
            Modifier.padding(horizontal = 4.dp).testTag("setup-method"), style = HuangerType.Body, color = colors.ink2,
        )
        if (appMethod != null) Text(stringResource(R.string.apps_method_app_fallback), Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            style = HuangerType.Hint, color = colors.ink3)
        if (method?.type == McpAuthType.Key) {
            if (method.steps.isNotEmpty()) {
                GroupLabel(stringResource(R.string.apps_steps))
                method.steps.forEachIndexed { i, s ->
                    Row(Modifier.padding(horizontal = 4.dp, vertical = 3.dp).testTag("setup-step-$i"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(20.dp).background(colors.accentSoft, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                            Text("${i + 1}", fontSize = 12.sp, color = colors.accent, fontWeight = FontWeight.SemiBold)
                        }
                        Text(s.pick(chinese), style = HuangerType.Body, color = colors.ink2)
                    }
                }
            }
            if (method.keyUrl.isNotBlank()) {
                HuangerButton(
                    stringResource(if (usesPasteUrl) R.string.apps_open_url_page else R.string.apps_open_key_page, c.displayName(chinese)),
                    { actions.openPage(method.keyUrl) },
                    Modifier.fillMaxWidth().padding(vertical = 10.dp).testTag("setup-open-key"),
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.Medium,
                )
            }
        }
        if (usesPasteUrl) {
            PasteUrlInput(
                value = pastedUrl,
                problem = problems[McpConnectFlow.PASTE_URL_FIELD_ID],
                formatHint = method?.pasteDescription?.pick(chinese).orEmpty(),
            ) {
                pastedUrl = it
                problems = problems - McpConnectFlow.PASTE_URL_FIELD_ID
            }
        } else {
            fields.forEach { f -> FieldInput(f, chinese, values[f.id].orEmpty(), problems[f.id], actions) { values[f.id] = it; problems = problems - f.id } }
        }
        if (fields.any { it.type == McpFieldType.Secret }) Text(stringResource(R.string.connectors_key_note), Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            style = HuangerType.Caption, color = colors.ink3)

        phase?.let { p ->
            HuangerCard(Modifier.padding(top = 12.dp).testTag("setup-phase")) {
                Text(
                    when (p) {
                        is ConnectPhase.Authorizing -> when {
                            p.app != null -> stringResource(R.string.apps_authorizing_app, p.app)
                            p.type == McpAuthType.Key || p.type == McpAuthType.None -> stringResource(R.string.apps_testing)
                            p.fellBack -> stringResource(R.string.apps_fell_back) + "\n" + stringResource(R.string.apps_authorizing_web)
                            else -> stringResource(R.string.apps_authorizing_web)
                        }
                        ConnectPhase.Testing -> stringResource(R.string.apps_testing)
                    },
                    Modifier.padding(14.dp), style = HuangerType.Body, color = colors.accent,
                )
            }
        }
        result?.let { r ->
            HuangerCard(Modifier.padding(top = 12.dp).testTag(if (r.isSuccess) "setup-success" else "setup-failure")) {
                Column(Modifier.padding(14.dp)) {
                    r.onSuccess { tools ->
                        Text(stringResource(R.string.apps_success, tools.size), style = HuangerType.BodyStrong, color = colors.ok)
                        Text(tools.take(8).joinToString(" · "), style = HuangerType.Caption, color = colors.ink3, maxLines = 3)
                    }
                    r.onFailure { e ->
                        // 0.7.0.3:界面只给友好提示;英文原文(如「MCP tools/list rejected…」)只进日志,见 logConnectFailure
                        Text(failureText(e, method?.type), Modifier.testTag("setup-failure-text"), style = HuangerType.BodyStrong, color = colors.warn)
                    }
                }
            }
        }
    }
    pendingConnectValues?.let { toConnect ->
        AlertDialog(
            onDismissRequest = { pendingConnectValues = null },
            title = { Text(stringResource(R.string.connectors_community_dialog_title), Modifier.testTag("community-confirm-title")) },
            text = {
                Text(
                    stringResource(R.string.connectors_community_confirm, c.upstreamAppName(chinese)),
                    Modifier.testTag("community-confirm-body"),
                )
            },
            confirmButton = {
                TextButton(
                    {
                        pendingConnectValues = null
                        executeConnect(toConnect)
                    },
                    Modifier.testTag("community-confirm-accept"),
                ) {
                    Text(stringResource(R.string.connectors_community_continue))
                }
            },
            dismissButton = {
                TextButton({ pendingConnectValues = null }, Modifier.testTag("community-confirm-cancel")) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun PasteUrlInput(
    value: String,
    problem: String?,
    formatHint: String,
    onChange: (String) -> Unit,
) {
    val colors = HuangerTheme.colors
    Column(Modifier.padding(top = 10.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(stringResource(R.string.apps_paste_url_label)) },
            singleLine = true,
            isError = problem != null,
            modifier = Modifier.fillMaxWidth().testTag("connector-paste-url-input"),
        )
        val formatWithHintText = stringResource(R.string.apps_field_format_with_hint, formatHint.trim())
        val note = fieldProblemNote(
            problem = problem,
            formatHint = formatHint,
            requiredText = stringResource(R.string.apps_field_required),
            optionText = stringResource(R.string.apps_field_option),
            formatText = stringResource(R.string.apps_paste_url_format),
            formatWithHint = { formatWithHintText },
        ) ?: formatHint.takeIf { it.isNotBlank() }
        note?.let {
            Text(
                it,
                Modifier.padding(horizontal = 4.dp, vertical = 2.dp).testTag("connector-paste-url-note"),
                style = HuangerType.Hint,
                color = if (problem != null) colors.warn else colors.ink3,
            )
        }
    }
}

@Composable
private fun CommunityDisclaimerBanner(
    c: McpConnector,
    chinese: Boolean,
    actions: ConnectedAppsActions,
    modifier: Modifier = Modifier,
) {
    val colors = HuangerTheme.colors
    Column(
        modifier
            .fillMaxWidth()
            .background(colors.warnSoft, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            stringResource(R.string.connectors_community_notice, c.upstreamAppName(chinese)),
            style = HuangerType.Caption,
            color = colors.warn,
        )
        c.repo?.takeIf { it.isNotBlank() }?.let { repo ->
            Text(
                repo,
                Modifier.padding(top = 4.dp).clickable { actions.openPage(repo) }.testTag("community-repo-link"),
                style = HuangerType.Hint,
                color = colors.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FieldInput(
    f: McpConnectorField,
    chinese: Boolean,
    value: String,
    problem: String?,
    actions: ConnectedAppsActions,
    onChange: (String) -> Unit,
) {
    val colors = HuangerTheme.colors
    Column(Modifier.padding(top = 10.dp)) {
        val label = f.label.pick(chinese).ifBlank { f.id }
        if (f.type == McpFieldType.Select || f.type == McpFieldType.Region) {
            Text(label, style = HuangerType.Label, color = colors.ink2, modifier = Modifier.padding(horizontal = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                f.options.forEach { o ->
                    SelectChip(o.label.pick(chinese).ifBlank { o.value }, value == o.value, { onChange(o.value) },
                        Modifier.testTag("field-${f.id}-${o.value}"), small = true)
                }
            }
        } else {
            OutlinedTextField(
                value, onChange, label = { Text(label) }, singleLine = true, isError = problem != null,
                visualTransformation = if (f.type == McpFieldType.Secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.fillMaxWidth().testTag(if (f.type == McpFieldType.Secret) "connector-key-input" else "field-${f.id}"),
            )
        }
        val formatHint = f.description.pick(chinese)
        val formatWithHintText = stringResource(R.string.apps_field_format_with_hint, formatHint.trim())
        val note = fieldProblemNote(
            problem = problem,
            formatHint = formatHint,
            requiredText = stringResource(R.string.apps_field_required),
            optionText = stringResource(R.string.apps_field_option),
            formatText = stringResource(R.string.apps_field_format),
            formatWithHint = { formatWithHintText },
        ) ?: formatHint.takeIf { it.isNotBlank() }
        note?.let { Text(it, Modifier.padding(horizontal = 4.dp, vertical = 2.dp).testTag("field-${f.id}-note"), style = HuangerType.Hint,
            color = if (problem != null) colors.warn else colors.ink3) }
        if (f.helpUrl.isNotBlank() && f.type != McpFieldType.Secret) {
            TextButton({ actions.openPage(f.helpUrl) }) { Text(stringResource(R.string.apps_help), fontSize = 13.sp) }
        }
    }
}

@Composable
private fun AppDetailPage(
    app: ConnectedApp,
    actions: ConnectedAppsActions,
    onBack: () -> Unit,
    onReauthorize: () -> Unit,
    onDisconnected: () -> Unit,
) {
    val chinese = LocalConfiguration.current.locales[0]?.language == "zh"
    val c = app.connector
    val colors = HuangerTheme.colors
    val usesPasteUrl = remember(c) { McpConnectFlow.usesPasteUrl(c) }
    var confirm by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val state = appRowState(app, checking)
    PageScaffold(c.displayName(chinese), onBack) {
        HuangerCard(Modifier.padding(bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppIcon(c, chinese, 48)
                Column(Modifier.weight(1f)) {
                    NameWithTags(c.displayName(chinese)) {
                        if (c.isCommunity) {
                            CapabilityTag(
                                stringResource(R.string.connectors_community_tag),
                                TagTone.Warn,
                                Modifier.testTag("detail-community-tag"),
                            )
                        }
                    }
                    if (c.trading) Text(stringResource(R.string.connectors_trading), style = HuangerType.Hint, color = colors.warn)
                    Text(
                        when (state) {
                            AppRowState.Ok -> stringResource(R.string.apps_status_ok, app.health!!.tools.size)
                            AppRowState.Reauthorize -> stringResource(R.string.apps_status_reauth)
                            AppRowState.Failed -> failureText(Exception(app.health?.message.orEmpty()),
                                if (c.auth == McpConnectorAuth.Key) McpAuthType.Key else McpAuthType.OAuth)
                            AppRowState.Authorizing -> stringResource(R.string.apps_testing)
                            AppRowState.Unknown -> stringResource(R.string.connectors_connected)
                        },
                        Modifier.testTag("detail-status"), style = HuangerType.Hint,
                        color = if (state == AppRowState.Ok) colors.ok else if (state == AppRowState.Unknown) colors.ink3 else colors.warn,
                    )
                }
            }
        }
        if (c.isCommunity) {
            CommunityDisclaimerBanner(c, chinese, actions, Modifier.padding(bottom = 12.dp).testTag("detail-community-notice"))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HuangerButton(stringResource(R.string.apps_check), {
                checking = true
                scope.launch { actions.check(c); checking = false }
            }, Modifier.weight(1f).testTag("detail-check"), kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !checking)
            if (c.auth != McpConnectorAuth.None) {
                val changeLabel = when {
                    usesPasteUrl -> R.string.apps_change_url
                    c.auth == McpConnectorAuth.Key -> R.string.apps_change_key
                    else -> R.string.apps_reauth
                }
                HuangerButton(stringResource(changeLabel), onReauthorize,
                    Modifier.weight(1f).testTag("detail-reauth"), kind = ButtonKind.Secondary, size = ButtonSize.Medium)
            }
        }
        val tools = app.health?.tools.orEmpty()
        GroupLabel(stringResource(R.string.apps_tools, tools.size), Modifier.padding(top = 12.dp))
        if (tools.isEmpty()) EmptyNote(stringResource(R.string.apps_tools_unknown))
        else GroupCard {
            tools.forEach { t ->
                Text(t, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp).testTag("detail-tool-$t"),
                    style = HuangerType.Body, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        HuangerButton(stringResource(R.string.connectors_disconnect), { confirm = true },
            Modifier.fillMaxWidth().padding(top = 16.dp).testTag("connector-${c.id}-disconnect"), kind = ButtonKind.Text)
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.connectors_disconnect_title, c.displayName(chinese))) },
            text = { Text(stringResource(R.string.connectors_disconnect_text)) },
            confirmButton = {
                TextButton({ actions.disconnect(c); confirm = false; onDisconnected() }, Modifier.testTag("connector-disconnect-confirm")) {
                    Text(stringResource(R.string.connectors_disconnect))
                }
            },
            dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun AppIcon(c: McpConnector, chinese: Boolean, sizeDp: Int) {
    val colors = HuangerTheme.colors
    val shape = RoundedCornerShape((sizeDp * 0.24f).dp)
    val url = remember(c.id, c.iconUrl, c.icon) { resolveConnectorIconUrl(c) }
    val bitmap = rememberNetBitmap(url, cacheKey = url?.let { "connector-icon:${c.id}" }, maxSide = 160)
    if (bitmap != null) {
        Box(
            Modifier
                .size(sizeDp.dp)
                .clip(shape)
                .background(Color.White)
                .border(0.5.dp, colors.edge, shape)
                .testTag("connector-icon-${c.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap.asImageBitmap(),
                contentDescription = c.displayName(chinese),
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        }
    } else {
        Box(
            Modifier
                .size(sizeDp.dp)
                .clip(shape)
                .background(colors.accentSoft)
                .testTag("connector-fallback-${c.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Text(c.displayName(chinese).take(1).uppercase(), fontSize = (sizeDp * 0.45f).sp, fontWeight = FontWeight.SemiBold, color = colors.accent)
        }
    }
}

internal fun resolveConnectorIconUrl(c: McpConnector, apiBase: String = HuangerAccount.base()): String? {
    val raw = c.resolvedIconUrl ?: return null
    val marker = "/connectors/icons/${c.id}"
    return if (raw.endsWith(marker)) "${apiBase.trimEnd('/')}$marker" else raw
}

@Composable
private fun failureText(e: Throwable, method: McpAuthType?): String = when (McpConnectFlow.classify(e, method)) {
    McpConnectFlow.Failure.BadKey -> stringResource(R.string.apps_fail_badkey)
    McpConnectFlow.Failure.Reauthorize -> stringResource(R.string.apps_fail_reauth)
    McpConnectFlow.Failure.Forbidden -> stringResource(R.string.apps_fail_forbidden)
    McpConnectFlow.Failure.Network -> stringResource(R.string.apps_fail_network)
    McpConnectFlow.Failure.Cancelled -> stringResource(R.string.apps_fail_cancelled)
    McpConnectFlow.Failure.Server -> stringResource(R.string.apps_fail_server)
    McpConnectFlow.Failure.OAuthProtocol -> stringResource(R.string.apps_fail_oauth)
    McpConnectFlow.Failure.Other -> stringResource(R.string.apps_fail_other)
}

/** 接入失败的原文(英文技术信息)只写进日志/运行记录,不上界面;单测里没有 android.util.Log,失败就算了。 */
internal fun logConnectFailure(connectorId: String, e: Throwable, method: McpAuthType?) {
    val line = connectFailureLogLine(connectorId, e, method)
    runCatching { android.util.Log.w("ConnectedApps", line, e) }
}

/** 日志里的一行:连接器、分类和原文。 */
internal fun connectFailureLogLine(connectorId: String, e: Throwable, method: McpAuthType?): String =
    "connect $connectorId failed (${McpConnectFlow.classify(e, method)}): ${e.message.orEmpty().take(500)}"

/** 字段校验未通过时输入框下方的错误提示:格式不对时优先附带该字段声明的格式说明。 */
internal fun fieldProblemNote(
    problem: String?,
    formatHint: String,
    requiredText: String,
    optionText: String,
    formatText: String,
    formatWithHint: (String) -> String,
): String? = problem?.let {
    when (it) {
        "required" -> requiredText
        "option" -> optionText
        else -> formatHint.trim().takeIf { h -> h.isNotEmpty() }?.let(formatWithHint) ?: formatText
    }
}

/** 中国大陆、港澳台地区或中文界面默认显示国内连接器,其余默认国际。 */
internal fun defaultConnectorRegion(locale: java.util.Locale?): McpConnectorRegion =
    if (locale?.country in setOf("CN", "HK", "MO", "TW") || (locale?.country.isNullOrEmpty() && locale?.language == "zh"))
        McpConnectorRegion.Cn else McpConnectorRegion.Intl

@Composable
private fun categoryLabel(cat: String): String = stringResource(
    when (cat) {
        "life" -> R.string.connectors_cat_life
        "travel" -> R.string.connectors_cat_travel
        "office" -> R.string.connectors_cat_office
        "docs" -> R.string.connectors_cat_docs
        "search" -> R.string.connectors_cat_search
        "finance" -> R.string.connectors_cat_finance
        "dev" -> R.string.connectors_cat_dev
        "design" -> R.string.connectors_cat_design
        "maps" -> R.string.connectors_cat_maps
        else -> R.string.connectors_cat_other
    },
)

@Composable
private fun authLabel(c: McpConnector): String = stringResource(
    when {
        c.methods.firstOrNull()?.type == McpAuthType.App -> R.string.connectors_auth_app
        c.auth == McpConnectorAuth.None -> R.string.connectors_auth_none
        c.auth == McpConnectorAuth.Key -> R.string.connectors_auth_key
        else -> R.string.connectors_auth_oauth
    },
)

/**
 * 真实的接入动作:拉端(装了对方 App、且它能接管授权页)→ Custom Tabs 网页授权 → 取 Key;
 * 先在内存里完成授权与 MCP 握手(initialize + tools/list + 轻量探测),全部通过后才落盘写入配置与凭据,
 * 中途放弃、返回或握手失败绝不在已连接列表留下记录,换 Key / 重新授权失败也不覆盖原有效凭据。
 */
internal class StoreConnectedAppsActions(
    private val context: Context?,
    private val store: McpServerStore,
    /** 测试注入:代替真实浏览器完成 OAuth 授权。 */
    private val oauthAuthorize: (suspend (McpServerConfig, ((String) -> Unit)) -> Result<ai.xianhuang.agent.core.cap.mcp.McpOAuthTokens>)? = null,
    private val onOpenPage: ((String) -> Unit)? = null,
) : ConnectedAppsActions {
    override suspend fun connect(
        connector: McpConnector,
        values: Map<String, String>,
        reauthorize: Boolean,
        phase: (ConnectPhase) -> Unit,
    ): Result<List<String>> {
        val plan = McpConnectFlow.plan(connector)
        val method = plan.firstOrNull() ?: return Result.failure(IllegalStateException("connector_not_supported"))
        val secret = method.secretField?.let { values[it.id]?.trim() }
        val fields = values.filterKeys { k -> method.fields.any { it.id == k && it.type != McpFieldType.Secret } }
        val candidate = store.prepareConnector(connector, secret, fields).getOrElse { return Result.failure(it) }
        val oauthMethods = plan.filter { it.type == McpAuthType.App || it.type == McpAuthType.OAuth }
        val existingOauth = store.oauthTokens(candidate.id)
        var freshOauth: ai.xianhuang.agent.core.cap.mcp.McpOAuthTokens? = null
        if (oauthMethods.isNotEmpty() && (reauthorize || existingOauth == null)) {
            val app = plan.firstOrNull { it.type == McpAuthType.App }?.packages?.firstOrNull(::installed)
            var fellBack = false
            val openPrompt: (String) -> Unit = { url ->
                val launched = app != null && launchInApp(url, app)
                if (!launched) {
                    fellBack = app != null || plan.first().type == McpAuthType.App
                    openPage(url)
                }
                phase(ConnectPhase.Authorizing(if (launched) McpAuthType.App else McpAuthType.OAuth,
                    if (launched) connector.displayName(true) else null, fellBack))
            }
            val authResult = oauthAuthorize?.invoke(candidate, openPrompt)
                ?: store.authorize(candidate, persist = false, openBrowser = openPrompt)
            freshOauth = authResult.getOrElse { return Result.failure(it) }
        }
        phase(ConnectPhase.Testing)
        val verified = store.test(
            config = candidate,
            tokenOverride = secret,
            oauthOverride = freshOauth ?: existingOauth,
            recordHealth = false,
        ).getOrElse { return Result.failure(it) }
        val saved = store.addConnector(connector, secret, fields).getOrElse { return Result.failure(it) }
        freshOauth?.let { store.setOAuthTokens(saved.id, it) }
        store.recordHealthy(saved.id, verified.tools)
        return Result.success(verified.tools)
    }

    override suspend fun check(connector: McpConnector): Result<List<String>> {
        val cfg = store.connectorConfigs()[connector.id] ?: return Result.failure(IllegalStateException("not_connected"))
        return store.test(cfg).map { it.tools }
    }

    override fun disconnect(connector: McpConnector) = store.removeConnector(connector.id)

    /** Custom Tabs:不引 androidx.browser,按协议带上会话 extra,浏览器支持时以自定义标签页打开,否则普通打开。 */
    override fun openPage(url: String) {
        if (onOpenPage != null) {
            onOpenPage.invoke(url)
            return
        }
        val ctx = context ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .putExtras(Bundle().apply { putBinder(EXTRA_CUSTOM_TABS_SESSION, null) })
            .putExtra(EXTRA_CUSTOM_TABS_SHARE_STATE, 2)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
    }

    private fun installed(pkg: String): Boolean {
        val ctx = context ?: return false
        return runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

    /** 让对方 App 打开授权页(它登记了这个域名的 App Link);接不了就返回 false,由调用方降级到网页。 */
    private fun launchInApp(url: String, pkg: String): Boolean {
        val ctx = context ?: return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg)
            .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (ctx.packageManager.queryIntentActivities(intent, 0).isEmpty()) return false
        return runCatching { ctx.startActivity(intent) }.isSuccess
    }

    private companion object {
        const val EXTRA_CUSTOM_TABS_SESSION = "android.support.customtabs.extra.SESSION"
        const val EXTRA_CUSTOM_TABS_SHARE_STATE = "androidx.browser.customtabs.extra.SHARE_STATE"
    }
}

/**
 * 选应用页此刻按什么筛(0.7.0.3):国内 / 海外两页列该地区全部(官方和第三方都列,第三方卡上标出);
 * 「第三方 MCP」只列非官方的、不分地区;搜索时不限地区(第三方筛选下仍只搜第三方)。
 */
internal data class ConnectorPickScope(val selectedRegion: McpConnectorRegion, val thirdParty: Boolean, val query: String) {
    val region: McpConnectorRegion? get() = selectedRegion.takeIf { query.isBlank() && !thirdParty }
    val provider: ai.xianhuang.agent.core.cap.mcp.McpConnectorProvider? get() =
        if (thirdParty) ai.xianhuang.agent.core.cap.mcp.McpConnectorProvider.Community else null
    fun matches(c: McpConnector): Boolean = (region == null || c.region == region) && (provider == null || c.provider == provider)
}
