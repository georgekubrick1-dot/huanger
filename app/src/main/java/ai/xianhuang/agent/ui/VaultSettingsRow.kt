package ai.xianhuang.agent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.vault.Vault
import ai.xianhuang.agent.vault.VaultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置 › 隐私里的密码箱:写存了几项;点开列出每一项的名字和用途(不显示、不解密密码),可按条删或整个清空,
 * 都要二次确认,和清空一样不另要密码箱验证。没有查看、编辑内容的入口(设计见 docs/dev/vault.md)。
 */
@Composable
internal fun VaultSettingsRow() {
    val vault = Vault.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<VaultStore.Listed>>(emptyList()) }
    var manage by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<VaultStore.Listed?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    var fingerprint by remember { mutableStateOf(false) }
    var enabling by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val bioReady = remember { ai.xianhuang.agent.vault.VaultKeys.biometricReady(context) }
    LaunchedEffect(Unit) { entries = withContext(Dispatchers.IO) { fingerprint = vault.fingerprintOn(); vault.listed() } }
    val count = entries.size
    val sub = if (count > 0) stringResource(R.string.vault_settings_sub, count) else stringResource(R.string.vault_settings_empty)
    ListRow(HuangerIcons.Key, stringResource(R.string.vault_settings_title), done ?: sub,
        onClick = if (count > 0) ({ manage = true }) else null) {
        if (count > 0) HuangerButton(stringResource(R.string.vault_clear), { confirmClear = true }, Modifier.testTag("vault-clear"),
            kind = ButtonKind.Tonal, size = ButtonSize.Small)
    }
    if (manage && count > 0) AlertDialog(
        onDismissRequest = { manage = false },
        title = { Text(stringResource(R.string.vault_list_title)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.vault_list_note), style = MaterialTheme.typography.bodySmall)
                // 指纹可作为 6 位校验码的替代验证,由用户另行开启;关掉不要验证(只会让验证方式变少)
                if (bioReady) Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.vault_fp_setting), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.vault_fp_setting_sub), style = MaterialTheme.typography.bodySmall)
                    }
                    ai.xianhuang.agent.ui.components.HuangerSwitch(fingerprint, { on ->
                        if (on) enabling = true
                        else scope.launch { withContext(Dispatchers.IO) { vault.disableFingerprint() }; fingerprint = false }
                    }, Modifier.testTag("vault-fp-setting"))
                }
                if (enabling) VaultEnableFingerprint(vault) { ok -> enabling = false; fingerprint = ok || fingerprint }
                entries.forEach { e ->
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(e.name, style = MaterialTheme.typography.bodyLarge)
                            e.purpose?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                        TextButton({ confirmDelete = e }, Modifier.testTag("vault-delete")) { Text(stringResource(R.string.vault_delete)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { manage = false }) { Text(stringResource(R.string.vault_list_close)) } },
    )
    confirmDelete?.let { e ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.vault_delete_title, e.name)) },
            text = { Text(stringResource(R.string.vault_delete_body)) },
            confirmButton = { TextButton(onClick = {
                confirmDelete = null
                scope.launch {
                    val left = withContext(Dispatchers.IO) { vault.delete(e.name); vault.listed() }
                    entries = left
                    if (left.isEmpty()) manage = false
                }
            }, Modifier.testTag("vault-delete-confirm")) { Text(stringResource(R.string.vault_delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    val clearedText = stringResource(R.string.vault_clear_done)
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.vault_clear_title)) },
        text = { Text(stringResource(R.string.vault_clear_body)) },
        confirmButton = { TextButton(onClick = {
            confirmClear = false
            scope.launch {
                withContext(Dispatchers.IO) { vault.clear() }
                entries = emptyList(); manage = false; done = clearedText
            }
        }) { Text(stringResource(R.string.vault_clear)) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * 安全中心 › 密码箱展开或不可用时的内联管理控件:
 * 有已存条目时可打开列表查看名字与用途、按条删除、开关指纹;有条目或密码箱不可用(锁定/指纹变更)时可直接清空重设。
 * 改动完成后回调 [onChanged] 刷新安全中心的计数与可用状态。
 */
@Composable
internal fun SafetyVaultActions(vaultUsable: Boolean, onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext as? ai.xianhuang.agent.HuangerApp ?: return
    val vault = remember(app) { Vault.get(app) }
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<VaultStore.Listed>>(emptyList()) }
    var manage by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<VaultStore.Listed?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    var fingerprint by remember { mutableStateOf(false) }
    var enabling by remember { mutableStateOf(false) }
    val bioReady = remember { ai.xianhuang.agent.vault.VaultKeys.biometricReady(context) }
    LaunchedEffect(vaultUsable) {
        entries = withContext(Dispatchers.IO) {
            fingerprint = runCatching { vault.fingerprintOn() }.getOrDefault(false)
            runCatching { vault.listed() }.getOrDefault(emptyList())
        }
    }
    val count = entries.size
    val canClear = count > 0 || !vaultUsable
    if (count > 0 || canClear || done != null) {
        Column(Modifier.padding(top = 6.dp)) {
            done?.let { Text(it, style = ai.xianhuang.agent.ui.theme.HuangerType.Caption, color = ai.xianhuang.agent.ui.theme.HuangerTheme.colors.ink2) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (count > 0) {
                    TextButton(onClick = { manage = true }, modifier = Modifier.testTag("safety-vault-manage")) {
                        Text(stringResource(R.string.vault_list_title), style = ai.xianhuang.agent.ui.theme.HuangerType.Caption, color = ai.xianhuang.agent.ui.theme.HuangerTheme.colors.accent)
                    }
                }
                if (canClear) {
                    TextButton(onClick = { confirmClear = true }, modifier = Modifier.testTag("vault-clear")) {
                        Text(stringResource(R.string.vault_clear), style = ai.xianhuang.agent.ui.theme.HuangerType.Caption, color = ai.xianhuang.agent.ui.theme.HuangerTheme.colors.accent)
                    }
                }
            }
        }
    }
    if (manage && count > 0) AlertDialog(
        onDismissRequest = { manage = false },
        title = { Text(stringResource(R.string.vault_list_title)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.vault_list_note), style = MaterialTheme.typography.bodySmall)
                if (bioReady) Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.vault_fp_setting), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.vault_fp_setting_sub), style = MaterialTheme.typography.bodySmall)
                    }
                    ai.xianhuang.agent.ui.components.HuangerSwitch(fingerprint, { on ->
                        if (on) enabling = true
                        else scope.launch { withContext(Dispatchers.IO) { vault.disableFingerprint() }; fingerprint = false }
                    }, Modifier.testTag("vault-fp-setting"))
                }
                if (enabling) VaultEnableFingerprint(vault) { ok -> enabling = false; fingerprint = ok || fingerprint }
                entries.forEach { e ->
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(e.name, style = MaterialTheme.typography.bodyLarge)
                            e.purpose?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                        TextButton({ confirmDelete = e }, Modifier.testTag("vault-delete")) { Text(stringResource(R.string.vault_delete)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { manage = false }) { Text(stringResource(R.string.vault_list_close)) } },
    )
    confirmDelete?.let { e ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.vault_delete_title, e.name)) },
            text = { Text(stringResource(R.string.vault_delete_body)) },
            confirmButton = { TextButton(onClick = {
                confirmDelete = null
                scope.launch {
                    val left = withContext(Dispatchers.IO) { vault.delete(e.name); vault.listed() }
                    entries = left
                    if (left.isEmpty()) manage = false
                    onChanged()
                }
            }, Modifier.testTag("vault-delete-confirm")) { Text(stringResource(R.string.vault_delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    val clearedText = stringResource(R.string.vault_clear_done)
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.vault_clear_title)) },
        text = { Text(stringResource(R.string.vault_clear_body)) },
        confirmButton = { TextButton(onClick = {
            confirmClear = false
            scope.launch {
                withContext(Dispatchers.IO) { vault.clear() }
                entries = emptyList(); manage = false; done = clearedText
                onChanged()
            }
        }) { Text(stringResource(R.string.vault_clear)) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
