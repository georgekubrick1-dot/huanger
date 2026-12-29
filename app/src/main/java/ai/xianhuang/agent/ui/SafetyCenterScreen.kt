package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.E2eSync
import ai.xianhuang.agent.safety.SafetyCenter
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
import ai.xianhuang.agent.ui.xh.XhIcon
import ai.xianhuang.agent.ui.xh.XhIconImage
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 安全中心(0.7.0.2 重排):上面一句「N 项保护全部开启」/「已开启 M/N 项」(不打分),下面六条安全与隐私能力。
 * - 付款保护:永远不替你付款(没有开关);下面两个开关「帮你下单」「推进到付款」(默认开,0.7.1.2);
 * - 副屏隔离:开关(默认开 = 副屏隔离;关闭 = 前台模式,底层共用 `FeatureFlags.foregroundPhone`);
 * - 端到端加密:支持直接在本页开启云端同步并走端到端加密开通流程(设二次验证密码、展示恢复码);
 * - 密码箱:直接在本页管理条目、开关指纹或清空密码箱;
 * 0.7.2.1 起分四个模块(顺序固定):付款安全、操作安全(副屏隔离、删除前也先问我、发验证码)、数据安全(本地去隐私、端到端加密、密码箱)、
 * 应用安全(应用权限)。运行记录不在这里,入口只在 设置 › 运行记录。
 * - 「应用权限」进二级菜单:应用系统授权、以后都允许、应用访问(0.7.2.1,应用访问从设置搬来)。
 * - 同账号新手机发起「用旧手机授权」时,上方显示一条待处理授权卡片([pendingHandoff])。
 */
@Composable
fun SafetyCenterScreen(
    facts: SafetyCenter.Facts,
    onBack: () -> Unit,
    onFix: (SafetyCenter.Fix) -> Unit,
    /** 付款保护 ›「帮你下单」「推进到付款」(0.7.1.2,取代自主模式)。 */
    onPlaceOrder: (Boolean) -> Unit = {},
    onAdvanceToPay: (Boolean) -> Unit = {},
    onIsolation: (Boolean) -> Unit = {},
    /** 操作安全 ›「删除前也先问我」(0.7.2.1 从设置搬来,存储仍是 `FeatureFlags.askBeforeDelete`)。 */
    onAskBeforeDelete: (Boolean) -> Unit = {},
    onRefresh: () -> Unit = {},
    pendingHandoff: E2eSync.PendingHandoff? = null,
    onReviewHandoff: () -> Unit = {},
    /** 「应用权限」一行(0.7.1.2;0.7.2.1 起进二级菜单:应用系统授权、以后都允许、应用访问);null 不显示。 */
    onOpenAppPermissions: (() -> Unit)? = null,
    /** 「允许晃儿发送验证码」开关(0.7.1.2,原解除限制里的「密码和验证码」);null 不显示。 */
    otpAllowed: Boolean? = null,
    onOtpAllowed: (Boolean) -> Unit = {},
) {
    val rows = SafetyCenter.rows(facts)
    val c = HuangerTheme.colors
    var open by rememberSaveable { mutableStateOf<String?>(null) }

    val app = LocalContext.current.applicationContext as? HuangerApp
    val user = app?.account?.user?.collectAsState()?.value
    val member = app?.account?.syncPerk?.collectAsState()?.value ?: false
    val cloudEnabled = app?.recordCloud?.enabledFlow?.collectAsState()?.value ?: false
    val e2eState = app?.e2eSync?.state?.collectAsState()?.value ?: E2eSync.State.Unknown
    var confirmCloud by remember { mutableStateOf(false) }
    var keyDialog by remember { mutableStateOf<SyncKeyMode?>(null) }
    var askingOtp by remember { mutableStateOf(false) }

    LaunchedEffect(user?.accountId) {
        if (app != null && user != null) {
            app.account.refreshPoints()
            runCatching { app.recordCloud.reconcileSetting() }
        }
    }
    LaunchedEffect(user?.accountId, cloudEnabled, member) {
        if (app != null && user != null && cloudEnabled && member) {
            runCatching { withContext(Dispatchers.IO) { app.e2eSync.refresh(user.accountId) } }
            onRefresh()
        }
    }

    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val startCloudEnable: () -> Unit = {
        when {
            app == null || user == null || !member -> onFix(SafetyCenter.Fix.Account)
            !cloudEnabled -> confirmCloud = true
            e2eState == E2eSync.State.NeedsSetup -> keyDialog = SyncKeyMode.Setup
            e2eState is E2eSync.State.NeedsUnlock -> keyDialog = SyncKeyMode.Unlock
            else -> scope.launch {
                runCatching { withContext(Dispatchers.IO) { app.e2eSync.refresh(user.accountId) } }
                when (app.e2eSync.state.value) {
                    E2eSync.State.NeedsSetup -> keyDialog = SyncKeyMode.Setup
                    is E2eSync.State.NeedsUnlock -> keyDialog = SyncKeyMode.Unlock
                    is E2eSync.State.Ready -> onRefresh()
                    else -> onFix(SafetyCenter.Fix.Account)
                }
            }
        }
    }

    // 图标和设置页同一套(0.7.1.2 v4):SettingsLookScope 下行首是 24dp 线性图标(墨色主体 + 一笔品牌橙,`AccentIcon`),
    // 没有底色块;开 / 关只看右边的状态字和标题颜色,图标不跟着变色
    SettingsLookScope { PageScaffold(stringResource(R.string.safety_center_title), onBack, Modifier.testTag("safety-center")) {
        // 0.7.2.3:页头「N 项保护全部开启」与说明句去掉,直接从模块开始
        Spacer(Modifier.height(4.dp))
        if (pendingHandoff != null) {
            val sub = pendingHandoff.deviceName?.let { "「$it」请求迁移云端同步钥匙，点此核对 6 位配对码" }
                ?: "另一台手机请求迁移云端同步钥匙，点此核对 6 位配对码"
            GroupCard {
                ListRow(
                    icon = HuangerIcons.Key,
                    title = "有新手机请求授权",
                    subtitle = sub,
                    first = true,
                    onClick = onReviewHandoff,
                ) {
                    TextButton(onClick = onReviewHandoff, modifier = Modifier.testTag("safety-handoff-review")) {
                        Text("去处理", style = HuangerType.Caption, color = c.accent)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        // 0.7.2.1 四个模块,顺序固定:付款安全、操作安全、数据安全、应用安全
        // ① 付款安全:说明写明两个开关都开也永远不替你付款;下面两个开关(程序在执行入口按它们拦)
        GroupLabel(stringResource(R.string.safety_mod_pay))
        GroupCard(Modifier.testTag("safety-pay")) {
            Text(stringResource(R.string.safety_pay_line), style = ai.xianhuang.agent.ui.components.SettingsSubStyle, color = c.ink2,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp).testTag("safety-pay-intro"))
            PaySwitchRow(HuangerIcons.Decision, R.string.safety_place_order, R.string.safety_place_order_sub, facts.placeOrder, onPlaceOrder,
                "safety-switch-PlaceOrder", SafetyCenter.orderEvidence(facts))
            PaySwitchRow(null, R.string.safety_advance_pay, R.string.safety_advance_pay_sub, facts.advanceToPay, onAdvanceToPay,
                "safety-switch-AdvancePay", SafetyCenter.payEvidence(facts))
        }
        @Composable
        fun ItemRows(items: List<SafetyCenter.Row>, firstIndex: Int = 0) = items.forEachIndexed { idx, row ->
            val i = idx + firstIndex
            val expanded = open == row.item.name
            ListRow(
                iconOf(row.item), stringResource(row.title), stringResource(row.line), first = i == 0,
                titleColor = if (row.on) c.ink else c.ink3,
                onClick = { open = if (expanded) null else row.item.name },
            ) {
                when (row.item) {
                    SafetyCenter.Item.Isolation -> HuangerSwitch(
                        checked = !facts.foregroundPhone,
                        onCheckedChange = onIsolation,
                        modifier = Modifier.testTag("safety-switch-Isolation"),
                    )
                    SafetyCenter.Item.AskDelete -> HuangerSwitch(
                        checked = facts.askBeforeDelete,
                        onCheckedChange = onAskBeforeDelete,
                        modifier = Modifier.testTag("safety-switch-AskDelete"),
                    )
                    else -> Text(
                        stringResource(if (row.on) R.string.safety_on else R.string.safety_off),
                        style = HuangerType.Caption,
                        color = if (row.on) c.ok else c.ink3,
                        modifier = Modifier.testTag("safety-state-${row.item.name}"),
                    )
                }
            }
            if (expanded || (!row.on && row.offNote != null) || (!row.on && row.item == SafetyCenter.Item.E2e) || (!row.on && row.item == SafetyCenter.Item.Vault)) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp).testTag("safety-detail-${row.item.name}")) {
                if (expanded) {
                    Text(stringResource(row.explain), style = HuangerType.Caption, color = c.ink2)
                    row.evidence.forEach { e ->
                        Text(stringResource(e.text, e.count), style = HuangerType.Caption, color = c.ink, modifier = Modifier.padding(top = 6.dp).testTag("safety-evidence"))
                    }
                }
                row.offNote?.let { Text(stringResource(it), style = HuangerType.Caption, color = c.ink3, modifier = Modifier.padding(top = if (expanded) 6.dp else 0.dp)) }
                if (row.item == SafetyCenter.Item.Vault) {
                    SafetyVaultActions(vaultUsable = facts.vaultUsable, onChanged = onRefresh)
                }
                if (row.item == SafetyCenter.Item.E2e) {
                    if (!row.on) {
                        TextButton(onClick = startCloudEnable, modifier = Modifier.testTag("safety-fix-E2e")) {
                            Text(stringResource(R.string.safety_go_enable), style = HuangerType.Caption, color = c.accent)
                        }
                    } else if (expanded && app != null && user != null && cloudEnabled && member && e2eState is E2eSync.State.Ready) {
                        TextButton(onClick = { keyDialog = SyncKeyMode.Rotate }, modifier = Modifier.testTag("safety-e2e-rotate")) {
                            Text("重新生成恢复码", style = HuangerType.Caption, color = c.accent)
                        }
                    }
                } else {
                    row.fix?.let { fix ->
                        TextButton(onClick = { onFix(fix) }, modifier = Modifier.testTag("safety-fix-${row.item.name}")) {
                            Text(stringResource(R.string.safety_go_enable), style = HuangerType.Caption, color = c.accent)
                        }
                    }
                }
            }
        }
        // ② 操作安全:副屏隔离、删除前也先问我、允许晃儿发送验证码
        GroupLabel(stringResource(R.string.safety_mod_op))
        FooterNote(stringResource(R.string.safety_mod_op_note))
        GroupCard(Modifier.testTag("safety-mod-Operation")) {
            ItemRows(rows.filter { it.item.module == SafetyCenter.Module.Operation })
            otpAllowed?.let { on ->
                ListRow(HuangerIcons.Message, stringResource(R.string.otp_switch_title), stringResource(R.string.otp_switch_sub)) {
                    HuangerSwitch(on, { want -> if (want) askingOtp = true else onOtpAllowed(false) }, Modifier.testTag("safety-switch-Otp"))
                }
            }
        }
        // ③ 数据安全:本地去隐私、端到端加密、密码箱
        GroupLabel(stringResource(R.string.safety_mod_data))
        FooterNote(stringResource(R.string.safety_mod_data_note))
        GroupCard(Modifier.testTag("safety-mod-Data")) {
            ItemRows(rows.filter { it.item.module == SafetyCenter.Module.Data })
        }
        // ④ 应用安全:只放「应用权限」一行,点进去是三项二级菜单
        onOpenAppPermissions?.let {
            GroupLabel(stringResource(R.string.safety_mod_app))
            FooterNote(stringResource(R.string.safety_mod_app_note))
            GroupCard(Modifier.testTag("safety-grants")) {
                ListRow(null, stringResource(R.string.app_perm_title), stringResource(R.string.app_perm_sub),
                    first = true, onClick = it, leading = { XhIconImage(XhIcon.CheckCircle) }, leadingWidth = 28.dp) { RowChevron() }
            }
        }
    } }

    if (askingOtp) AlertDialog(
        onDismissRequest = { askingOtp = false },
        title = { Text(stringResource(R.string.unlock_risk_title, stringResource(R.string.otp_switch_title))) },
        text = {
            Column {
                Text(stringResource(R.string.unlock_risk_body))
                HoldButton(Modifier.padding(top = 16.dp)) { held ->
                    if (held >= SafetyUnlockRules.HOLD_MS) onOtpAllowed(true)
                    askingOtp = false
                }
            }
        },
        confirmButton = { TextButton({ askingOtp = false }) { Text(stringResource(R.string.cancel)) } },
    )

    if (confirmCloud && app != null) AlertDialog(
        onDismissRequest = { confirmCloud = false },
        title = { Text("开启云端同步？") },
        text = { Text(RecordCloudCopy.CONSENT) },
        confirmButton = {
            TextButton(onClick = {
                app.recordCloud.setEnabled(true)
                confirmCloud = false
                val accountId = user?.accountId
                if (accountId != null) {
                    scope.launch {
                        if (app.e2eSync.state.value == E2eSync.State.Unknown) {
                            runCatching { withContext(Dispatchers.IO) { app.e2eSync.refresh(accountId) } }
                        }
                        when (app.e2eSync.state.value) {
                            E2eSync.State.NeedsSetup -> keyDialog = SyncKeyMode.Setup
                            is E2eSync.State.NeedsUnlock -> keyDialog = SyncKeyMode.Unlock
                            else -> onRefresh()
                        }
                    }
                } else {
                    onRefresh()
                }
            }) { Text("同意并开启") }
        },
        dismissButton = { TextButton(onClick = { confirmCloud = false }) { Text(stringResource(R.string.cancel)) } },
    )

    keyDialog?.let { m ->
        SyncKeyDialogs(
            onDismiss = {
                keyDialog = null
                onRefresh()
            },
            mode = m,
        )
    }
}

private fun iconOf(item: SafetyCenter.Item): ImageVector = when (item) {
    SafetyCenter.Item.Payment -> HuangerIcons.Decision
    SafetyCenter.Item.Isolation -> HuangerIcons.Desktop
    SafetyCenter.Item.AskDelete -> HuangerIcons.Trash
    SafetyCenter.Item.Privacy -> HuangerIcons.EyeOff
    SafetyCenter.Item.E2e -> HuangerIcons.Lock
    SafetyCenter.Item.Vault -> HuangerIcons.Key
}

/** 付款保护里的一个开关:标题、小字(SettingsSubStyle),开着时下面一行最近 30 天的证据。 */
@Composable
private fun PaySwitchRow(icon: ImageVector?, title: Int, sub: Int, on: Boolean, onChange: (Boolean) -> Unit, tag: String, evidence: SafetyCenter.Evidence?) {
    // 没给 [icon] 的用设置页「应用访问」那枚 28 盾牌(XhIcon.Shield,对勾是品牌橙),和设置页同一张图
    ListRow(icon, stringResource(title), stringResource(sub), onClick = { onChange(!on) },
        leading = if (icon == null) ({ XhIconImage(XhIcon.Shield) }) else null, leadingWidth = 28.dp) {
        HuangerSwitch(on, onChange, Modifier.testTag(tag))
    }
    evidence?.let { e ->
        Text(stringResource(e.text, e.count), style = ai.xianhuang.agent.ui.components.SettingsNoteStyle, color = HuangerTheme.colors.ink3,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp).testTag("safety-evidence"))
    }
}

/** 首次取本机状态前的骨架占位:首帧立刻画出顶栏、导语和卡片轮廓,不闪假开关状态。 */
@Composable
fun SafetyCenterPlaceholder(onBack: () -> Unit) {
    val c = HuangerTheme.colors
    val bar = RoundedCornerShape(6.dp)
    SettingsLookScope { PageScaffold(stringResource(R.string.safety_center_title), onBack, Modifier.testTag("safety-center")) {
        Spacer(Modifier.height(4.dp).testTag("safety-skeleton"))
        GroupCard {
            repeat(SafetyCenter.Item.entries.size) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // 和设置页行首图标同位:28 的图标位、24 的图形,没有底色块
                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(22.dp).background(c.fill, RoundedCornerShape(6.dp))) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.width(96.dp).height(15.dp).background(c.fill, bar))
                        Box(Modifier.fillMaxWidth(0.82f).height(12.dp).background(c.fill, bar))
                    }
                    Box(Modifier.width(38.dp).height(14.dp).background(c.fill, bar))
                }
            }
        }
    } }
}
