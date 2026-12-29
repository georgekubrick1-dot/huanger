package ai.xianhuang.agent.ui

import android.app.KeyguardManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.device.CredentialKind
import ai.xianhuang.agent.core.device.DeviceCredential
import ai.xianhuang.agent.settings.DeviceAccessSettings
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.FooterNote
import ai.xianhuang.agent.ui.components.GroupCard
import ai.xianhuang.agent.ui.components.GroupLabel
import ai.xianhuang.agent.ui.components.InputRow
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerSwitch
import ai.xianhuang.agent.ui.components.RadioRow
import ai.xianhuang.agent.ui.components.RowActions
import ai.xianhuang.agent.ui.components.TileTone
import ai.xianhuang.agent.ui.theme.HuangerIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 电脑连接页中的主屏准备设置。新凭据不进可恢复状态,不显示旧凭据;不设防截屏(0.6.14 起闲晃不主动让屏幕截成黑的)。 */
@Composable
fun DeviceAccessSection(settings: DeviceAccessSettings) {
    val config by settings.config.collectAsState()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(CredentialKind.Pin) }
    var value by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    fun change(action: () -> Unit, done: () -> Unit = {}) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try { withContext(Dispatchers.IO) { action() }; done() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    fun closeEditor() { value = ""; repeat = ""; editing = false }

    GroupLabel(stringResource(R.string.device_access_group))
    GroupCard {
        ListRow(HuangerIcons.Desktop, stringResource(R.string.device_access_title), stringResource(R.string.device_access_sub), first = true) {
            HuangerSwitch(config.enabled, { on -> change({ settings.setEnabled(on) }) }, Modifier.testTag("device-access-enabled"), enabled = !busy)
        }
        // 开了解锁却没存凭据:滑动解锁或没有锁屏的手机不用凭据也能解,只有设了安全锁屏(PIN、密码、图案)时才提醒。
        // 读不到按设了算(移植 Mika #930)
        val deviceSecure = runCatching { context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure }.getOrNull() ?: true
        val missingRequiredCredential = config.enabled && deviceSecure && config.kind == null && !config.blocked
        val subtitle = when {
            config.blocked -> R.string.device_access_blocked
            config.kind == CredentialKind.Pin -> R.string.device_access_pin_saved
            config.kind == CredentialKind.Password -> R.string.device_access_password_saved
            missingRequiredCredential -> R.string.device_access_credential_required
            else -> R.string.device_access_no_credential
        }
        ListRow(HuangerIcons.Key, stringResource(R.string.device_access_credential), stringResource(subtitle),
            tone = when {
                config.blocked -> TileTone.Bad
                missingRequiredCredential -> TileTone.Warn
                else -> TileTone.Neutral
            },
            onClick = { if (!busy) { kind = config.kind ?: CredentialKind.Pin; editing = true } })
        if (config.kind != null && !editing) RowActions {
            HuangerButton(stringResource(R.string.device_access_clear), { change({ settings.clearCredential() }) }, kind = ButtonKind.Tonal, size = ButtonSize.Small, enabled = !busy)
        }
    }
    FooterNote(stringResource(R.string.device_access_foot))
    if (editing) {
        GroupCard {
            RadioRow(stringResource(R.string.device_access_pin), kind == CredentialKind.Pin, first = true,
                onClick = { kind = CredentialKind.Pin; value = ""; repeat = "" }, enabled = !busy)
            RadioRow(stringResource(R.string.device_access_password), kind == CredentialKind.Password,
                onClick = { kind = CredentialKind.Password; value = ""; repeat = "" }, enabled = !busy)
            InputRow(stringResource(R.string.device_access_value), value, { if (!busy) value = it.take(64) },
                stringResource(R.string.device_access_value_hint), secret = true,
                keyboard = if (kind == CredentialKind.Pin) KeyboardType.NumberPassword else KeyboardType.Password,
                modifier = Modifier.testTag("device-access-credential"))
            InputRow(stringResource(R.string.device_access_repeat), repeat, { if (!busy) repeat = it.take(64) },
                stringResource(R.string.device_access_repeat_hint), secret = true,
                keyboard = if (kind == CredentialKind.Pin) KeyboardType.NumberPassword else KeyboardType.Password,
                modifier = Modifier.testTag("device-access-repeat"))
            RowActions {
                HuangerButton(stringResource(R.string.device_access_save), {
                    val k = kind; val v = value
                    change({ settings.setCredential(k, v) }, ::closeEditor)
                }, size = ButtonSize.Small, enabled = !busy && value == repeat && DeviceCredential.valid(kind, value.toCharArray()))
                HuangerButton(stringResource(R.string.cancel), ::closeEditor, kind = ButtonKind.Tonal, size = ButtonSize.Small, enabled = !busy)
            }
        }
        FooterNote(stringResource(if (kind == CredentialKind.Pin) R.string.device_access_pin_hint else R.string.device_access_password_hint))
    }
    if (failed) FooterNote(stringResource(R.string.device_access_save_failed))
}

