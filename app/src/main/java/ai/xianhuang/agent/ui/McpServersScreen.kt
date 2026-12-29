package ai.xianhuang.agent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.ui.xh.XhCheckRow
import ai.xianhuang.agent.ui.xh.XhField
import ai.xianhuang.agent.ui.xh.XhType
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.settings.McpServerConfig
import ai.xianhuang.agent.settings.McpServerStore
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.HuangerSwitch
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.xh.XhPage
import ai.xianhuang.agent.ui.xh.XhTabs as SegmentedControl
import ai.xianhuang.agent.ui.xh.XhButton
import ai.xianhuang.agent.ui.xh.XhButtonKind
import ai.xianhuang.agent.ui.xh.XhButtonSize
import ai.xianhuang.agent.ui.xh.XhTokens
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.theme.HuangerIcons
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.launch

/** 设置 › MCP 服务器:连接外部 MCP server(outbound),和「连接电脑」的 inbound 设置分开。 */
@Composable
fun McpServersScreen(store: McpServerStore, onBack: () -> Unit) {
    val all by store.servers.collectAsState()
    // 从「连接应用」接入的在那边管(地址不能在这里改,改了就不是官方端点),这里只列手动添加的
    val servers = store.manualServers(all)
    val health by store.health.collectAsState()
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    XhPage {
    PageScaffold(stringResource(R.string.mcp_servers_title), onBack) {
        if (servers.isEmpty()) {
            GroupCard {
                ListRow(HuangerIcons.Link, stringResource(R.string.mcp_servers_empty), stringResource(R.string.mcp_servers_empty_sub), first = true)
            }
        } else {
            GroupCard {
                servers.forEachIndexed { i, server ->
                    val state = health[server.id]
                    val address = if (server.transport == "stdio") server.command else server.url
                    ListRow(
                        HuangerIcons.Link, server.name,
                        subtitle = (state?.let {
                            if (it.ok) stringResource(R.string.mcp_servers_status_ok, it.tools.size)
                            else stringResource(R.string.mcp_servers_status_fail, it.message.orEmpty())
                        } ?: address),
                        detail = state?.let { address },
                        first = i == 0,
                        onClick = { editing = server },
                    ) {
                        HuangerSwitch(server.enabled, { on -> store.setEnabled(server.id, on) })
                    }
                }
            }
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HuangerButton(stringResource(R.string.mcp_servers_add), { adding = true }, size = ButtonSize.Small)
            HuangerButton(
                stringResource(if (refreshing) R.string.mcp_servers_testing else R.string.mcp_servers_refresh_all),
                {
                    refreshing = true
                    scope.launch {
                        store.testAll()
                        refreshing = false
                    }
                },
                size = ButtonSize.Small,
                kind = ButtonKind.Secondary,
                enabled = !refreshing && servers.isNotEmpty(),
            )
        }
        GroupLabel(stringResource(R.string.mcp_servers_help))
        Text(
            stringResource(R.string.mcp_servers_help_text),
            Modifier.padding(horizontal = 16.dp),
            style = XhType.Body12, color = XhTokens.current.textSecondary,
        )
    }

    if (adding || editing != null) {
        McpServerDialog(
            store = store,
            initial = editing,
            onDismiss = { adding = false; editing = null },
            onChanged = { adding = false; editing = null },
        )
    }
    }
}

@Composable
private fun McpServerDialog(
    store: McpServerStore,
    initial: McpServerConfig?,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember { mutableStateOf(initial?.url.orEmpty()) }
    var token by remember { mutableStateOf("") }
    var allowLocal by remember { mutableStateOf(initial?.allowLocalHttp == true) }
    var trustAnnotations by remember { mutableStateOf(initial?.trust == "trust-annotations") }
    var oauth by remember { mutableStateOf(initial?.auth == "oauth") }
    var transport by remember { mutableStateOf(initial?.transport ?: "streamable-http") }
    var command by remember { mutableStateOf(initial?.command.orEmpty()) }
    var allowlist by remember { mutableStateOf(initial?.allowedTools?.joinToString(", ").orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var signingIn by remember { mutableStateOf(false) }
    var savedId by remember { mutableStateOf(initial?.id) }
    var confirmingClearToken by remember { mutableStateOf(false) }
    val savedTokenIds by store.savedTokenIds.collectAsState()
    // 只有已保存、仍按令牌认证的远程服务才能清空令牌(OAuth、stdio 不走这里)
    val hasSavedToken = savedId != null && savedId in savedTokenIds && transport != "stdio" && !oauth
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val signInLabel = stringResource(R.string.mcp_servers_sign_in)
    val signInOk = stringResource(R.string.mcp_servers_sign_in_ok)
    // 应用商店精简包没有沙箱:只给远程两种(streamable-http、旧版 SSE),不给 stdio
    val transportIds = if (store.stdioAvailable) listOf("streamable-http", "http-sse", "stdio") else listOf("streamable-http", "http-sse")
    val transportLabels = listOf(
        stringResource(R.string.mcp_servers_transport_http),
        stringResource(R.string.mcp_servers_transport_sse),
        stringResource(R.string.mcp_servers_transport_stdio),
    ).take(transportIds.size)

    fun config() = McpServerConfig(
        id = savedId ?: initial?.id ?: java.util.UUID.randomUUID().toString(),
        name = name.trim(),
        url = if (transport == "stdio") "" else url.trim(),
        allowLocalHttp = allowLocal,
        trust = if (trustAnnotations) "trust-annotations" else "restricted",
        auth = if (oauth && transport != "stdio") "oauth" else "token",
        transport = transport,
        command = if (transport == "stdio") command.trim() else "",
        allowedTools = allowlist.split(',').map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() },
    )

    fun save(): McpServerConfig? {
        val cfg = config()
        val result = if (savedId == null) {
            store.add(cfg, token.ifBlank { null }).onSuccess { savedId = it.id }
        } else {
            store.update(cfg).also {
                if (it.isSuccess && token.isNotBlank()) store.setToken(cfg.id, token)
                if (it.isSuccess && !oauth && initial?.auth == "oauth") store.clearOAuth(cfg.id)
            }
        }
        result.exceptionOrNull()?.let { error = mcpServerValidationText(it.message); return null }
        error = null
        return cfg
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.mcp_servers_add else R.string.mcp_servers_edit)) },
        text = {
            Column {
                XhField(name, { name = it }, label = stringResource(R.string.mcp_servers_name))
                SegmentedControl(
                    options = transportLabels,
                    selected = transportIds.indexOf(transport).coerceAtLeast(0),
                    onSelect = { transport = transportIds[it] },
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (transport == "stdio") {
                    XhField(command, { command = it }, Modifier.padding(top = 8.dp), label = stringResource(R.string.mcp_servers_command))
                    Text(stringResource(R.string.mcp_servers_stdio_help), Modifier.padding(top = 4.dp), style = XhType.Body12, color = XhTokens.current.textSecondary)
                } else {
                    XhField(url, { url = it }, Modifier.padding(top = 8.dp), label = stringResource(R.string.mcp_servers_url))
                    if (!oauth) {
                        XhField(token, { token = it }, Modifier.padding(top = 8.dp), label = stringResource(R.string.mcp_servers_token),
                            visualTransformation = PasswordVisualTransformation())
                    }
                }
                XhField(allowlist, { allowlist = it }, Modifier.padding(top = 8.dp), label = stringResource(R.string.mcp_servers_allowlist))
                if (transport != "stdio") ToggleRow(stringResource(R.string.mcp_servers_use_oauth), oauth) { oauth = it }
                if (oauth && transport != "stdio") {
                    XhButton(signInLabel, onClick = {
                        val candidate = config()
                        store.validate(candidate)?.let { error = mcpServerValidationText(it); return@XhButton }
                        signingIn = true
                        scope.launch {
                            try {
                                val tokensResult = store.authorize(candidate, persist = false) { link ->
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(link))
                                            .addCategory(Intent.CATEGORY_BROWSABLE)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                                val tokens = tokensResult.getOrElse {
                                    error = context.getString(
                                        R.string.mcp_servers_sign_in_failed,
                                        it.message ?: it.javaClass.simpleName,
                                    )
                                    return@launch
                                }
                                val testResult = store.test(candidate, oauthOverride = tokens, recordHealth = false)
                                val verified = testResult.getOrElse {
                                    error = context.getString(
                                        R.string.mcp_servers_sign_in_failed,
                                        it.message ?: it.javaClass.simpleName,
                                    )
                                    return@launch
                                }
                                val saved = save() ?: return@launch
                                store.setOAuthTokens(saved.id, tokens)
                                store.recordHealthy(saved.id, verified.tools)
                                error = signInOk
                            } finally {
                                signingIn = false
                            }
                        }
                    }, kind = XhButtonKind.Secondary, size = XhButtonSize.Medium)
                }
                if (transport != "stdio") ToggleRow(stringResource(R.string.mcp_servers_allow_local_http), allowLocal) { allowLocal = it }
                ToggleRow(stringResource(R.string.mcp_servers_trust_annotations), trustAnnotations) { trustAnnotations = it }
                error?.let { Text(it, Modifier.padding(top = 6.dp), style = XhType.Body12, color = XhTokens.current.textSecondary) }
                if (testing) Text(stringResource(R.string.mcp_servers_testing), Modifier.padding(top = 6.dp), style = XhType.Body12, color = XhTokens.current.textSecondary)
                if (signingIn) Text(stringResource(R.string.mcp_servers_signing_in), Modifier.padding(top = 6.dp), style = XhType.Body12, color = XhTokens.current.textSecondary)
                if (hasSavedToken) XhButton(stringResource(R.string.mcp_manage_clear_token), { confirmingClearToken = true },
                    kind = XhButtonKind.Text, size = XhButtonSize.Medium, destructive = true, enabled = !testing && !signingIn)
                if (initial != null) XhButton(stringResource(R.string.mcp_servers_delete), { store.remove(initial.id); onChanged() },
                    kind = XhButtonKind.Text, size = XhButtonSize.Medium, destructive = true)
            }
        },
        confirmButton = {
            XhButton(stringResource(R.string.mcp_servers_save), onClick = {
                if (save() != null) onChanged()
            }, size = XhButtonSize.Medium)
        },
        dismissButton = {
            XhButton(stringResource(R.string.mcp_servers_save_test), onClick = {
                val saved = save() ?: return@XhButton
                testing = true
                scope.launch {
                    val result = store.test(saved)
                    testing = false
                    result.fold(
                        onSuccess = { error = "OK: ${it.serverName ?: ""} · ${it.tools.size}" },
                        onFailure = { error = it.message ?: it.javaClass.simpleName },
                    )
                }
            }, kind = XhButtonKind.Secondary, size = XhButtonSize.Medium)
        },
    )

    if (confirmingClearToken && hasSavedToken) {
        AlertDialog(
            onDismissRequest = { confirmingClearToken = false },
            title = { Text(stringResource(R.string.mcp_clear_token_title)) },
            text = { Text(stringResource(R.string.mcp_clear_token_body)) },
            confirmButton = {
                XhButton(stringResource(R.string.clear), onClick = {
                    savedId?.let(store::clearToken)
                    token = ""
                    error = null
                    confirmingClearToken = false
                }, size = XhButtonSize.Medium, destructive = true)
            },
            dismissButton = {
                XhButton(stringResource(R.string.cancel), { confirmingClearToken = false },
                    kind = XhButtonKind.Secondary, size = XhButtonSize.Medium)
            },
        )
    }
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    XhCheckRow(title, checked, onChecked, Modifier.padding(top = 4.dp))
}

/** 把 [McpServerStore.validate] 的内部原因映射为说明正确格式的用户提示。 */
internal fun mcpServerValidationText(code: String?): String = when (code) {
    "name is required" -> tr(R.string.mcp_servers_err_name_required)
    "command is required" -> tr(R.string.mcp_servers_err_command_required)
    "command is too long", "command must be one line" -> tr(R.string.mcp_servers_err_command_format)
    "invalid URL" -> tr(R.string.mcp_servers_err_invalid_url)
    "URL must be https (or http for a local server)" -> tr(R.string.mcp_servers_err_scheme)
    "HTTP is only allowed for local/private servers after enabling it" -> tr(R.string.mcp_servers_err_local_http_optin)
    "HTTP is only allowed for local/private hosts" -> tr(R.string.mcp_servers_err_public_http)
    "URL must not contain user info" -> tr(R.string.mcp_servers_err_userinfo)
    "this host is not allowed" -> tr(R.string.mcp_servers_err_blocked_host)
    else -> code.orEmpty()
}
