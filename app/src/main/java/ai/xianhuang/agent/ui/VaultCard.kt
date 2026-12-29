package ai.xianhuang.agent.ui

import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.vault.VaultKind
import ai.xianhuang.agent.core.vault.VaultLockout
import ai.xianhuang.agent.core.vault.VaultRecipient
import ai.xianhuang.agent.core.vault.VaultSave
import ai.xianhuang.agent.core.vault.VaultUnlock
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.HuangerCard
import ai.xianhuang.agent.ui.components.HuangerSwitch
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerType
import ai.xianhuang.agent.vault.Vault
import ai.xianhuang.agent.vault.VaultKeys
import ai.xianhuang.agent.vault.VaultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * 密码箱的对话卡片(设计见 docs/dev/vault.md、ADR 0047):录入和授权都在这张卡片上。
 * - 数字密码、证件号、卡号用卡片自带的键盘(不经输入法,输入法收不到);字母密码、账号、API Key 用系统输入法的密码输入类型
 *   (不联想、不学习个性化词、不自动填充),卡片写明输入法可能看到按键。
 * - 只显示圆点(证件号、卡号只露后 4 位);卡片在屏上时窗口带 FLAG_SECURE(截屏、录屏、最近任务里是黑的)。
 * - 按下的字放在 [Chars] 的数组里,卡片收起时清零,不进对话正文、历史和模型。
 * - 6 位校验码必有:密码箱还没建时先设(输两次一致);之后每次存入、替换、填入都要输对(或用户另开的指纹)。
 */
@Composable
internal fun VaultCard(vault: Vault, card: Vault.Card) {
    SecureWindow()
    when (card) {
        is Vault.Card.Save -> SaveCard(vault, card)
        is Vault.Card.Use -> UseCard(vault, card)
    }
}

/** 卡片在屏上时给窗口加 FLAG_SECURE,收起时去掉(0.6.19 起恢复,见 ADR 0047)。 */
@Composable
private fun SecureWindow() {
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity) {
        val w = activity?.window
        w?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/** 按下的字:定长数组,不变成 String;[wipe] 清零。 */
internal class Chars(val max: Int) {
    val chars = CharArray(max)
    var length by mutableIntStateOf(0)
    fun add(c: Char) { if (length < max) { chars[length] = c; length++ } }
    fun back() { if (length > 0) { length--; chars[length] = '\u0000' } }
    fun copy(): CharArray = chars.copyOf(length)
    fun same(o: Chars) = length == o.length && (0 until length).all { chars[it] == o.chars[it] }
    /** 用 [src] 整个换掉(系统输入框读出的字);多出 [max] 的截掉。 */
    fun set(src: CharArray) { wipe(); src.take(max).forEach(::add) }
    fun wipe() { chars.fill('\u0000'); length = 0 }
}

@Composable
private fun rememberChars(max: Int): Chars {
    val d = remember { Chars(max) }
    DisposableEffect(Unit) { onDispose { d.wipe() } }
    return d
}

/**
 * 存一项的几步。[Confirm]:「存进密码箱?」卡片的第一步(预填的值只露掩码,写明已发给过模型);
 * [Secret]/[Repeat]:录入(要输两遍的种类再输一遍);[AddPin] 0.6.18 以前的指纹箱补设前先过指纹;
 * [NewPin]:设 6 位校验码(两遍,见 [VaultPinSetup]);[RepeatPin] 保留给旧状态;[Verify]:已建的箱先输对 6 位校验码(或指纹)。
 */
internal enum class SaveStep { Confirm, Secret, Repeat, AddPin, NewPin, RepeatPin, Verify }

/** 卡片步骤的走法(纯逻辑,单测见 VaultCardFlowTest)。 */
internal object VaultCardFlow {
    fun first(card: Vault.Card.Save): SaveStep = when {
        card.prefill != null -> SaveStep.Confirm
        else -> SaveStep.Secret
    }

    /** 值录好(或确认了预填)之后:没建箱设 6 位校验码;老指纹箱先过指纹再补设;否则验证。 */
    fun afterSecret(card: Vault.Card.Save): SaveStep = when {
        card.setup -> SaveStep.NewPin
        card.addPin -> SaveStep.AddPin
        else -> SaveStep.Verify
    }

    /** 录入那一步过后:要输两遍的到 [SaveStep.Repeat],不然往下。 */
    fun afterFirstEntry(card: Vault.Card.Save): SaveStep = if (card.kind.twice) SaveStep.Repeat else afterSecret(card)

    /** 自带键盘上有哪些键:证件号多一个 X。 */
    fun keys(kind: VaultKind): String = if (kind == VaultKind.IdNumber) "0123456789X" else "0123456789"

    /** 录入框里显示的:卡片键盘的种类显示圆点,证件号、卡号末 4 位照常露(便于用户核对);其他只露圆点。 */
    fun shown(kind: VaultKind, c: CharArray): String = when {
        c.isEmpty() -> " "
        kind == VaultKind.CardNumber || kind == VaultKind.IdNumber ->
            (0 until c.size).joinToString("") { i -> if (i >= c.size - 4) c[i].toString() else "•" }.chunked(4).joinToString(" ")
        else -> "●".repeat(c.size.coerceAtMost(24))
    }

    /** 错 [remaining] 次就锁定前的提示。 */
    fun remainingLine(remaining: Int?): Int? = remaining?.takeIf { it in 1 until VaultLockout.MAX_FAILURES }
}

@Composable
private fun SaveCard(vault: Vault, card: Vault.Card.Save) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val kind = card.kind
    val secret = rememberChars(kind.maxChars)
    val repeat = rememberChars(kind.maxChars)
    var step by remember { mutableStateOf(VaultCardFlow.first(card)) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var withFingerprint by remember { mutableStateOf(false) }
    /** 老指纹箱补设时,过指纹解开的 K(补设完清零)。 */
    var oldKey by remember { mutableStateOf<ByteArray?>(null) }
    DisposableEffect(Unit) { onDispose { oldKey?.fill(0) } }
    fun done(r: VaultSave) { secret.wipe(); repeat.wipe(); oldKey?.fill(0); vault.answer(card, r) }
    fun value(): CharArray = card.prefill?.takeIf { secret.length == 0 }?.withChars { it.copyOf() } ?: secret.copy()

    /** 拿到数据钥之后存下;明文拷贝在 saveWith 里清零。 */
    fun saveWith(k: ByteArray) { done(vault.saveWith(k, card.entry, card.purpose, value(), kind)) }

    /** 新设了 6 位校验码:建箱(或给老指纹箱补上),勾了指纹的再过一次指纹另包一份 K。 */
    fun pinSet(p: CharArray) = scope.launch {
        busy = true
        try {
            val k = withContext(Dispatchers.Default) {
                val old = oldKey
                if (old != null) { vault.store.addPin(old, p); old.copyOf() } else { VaultKeys.deleteBioKey(); vault.store.setupPin(p) }
            }
            if (withFingerprint && card.biometric) {
                val cipher = withContext(Dispatchers.Default) { VaultKeys.setupCipher() }
                val b = VaultKeys.authenticate(context, tr(R.string.vault_fp_title), tr(R.string.vault_fp_enable), tr(R.string.cancel), cipher)
                // 指纹没过不影响存:6 位校验码已经设好,指纹以后可以再开
                if (b is VaultKeys.Bio.Ok) withContext(Dispatchers.Default) { runCatching { vault.store.enableBiometric(k, b.cipher) } }
            }
            withContext(Dispatchers.Default) { saveWith(k) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { done(VaultSave.Unavailable("unreadable")) }
        finally { p.fill('\u0000'); busy = false }
    }

    val title = if (card.prefill != null) stringResource(R.string.vault_offer_title) else stringResource(R.string.vault_save_title, card.entry)
    CardFrame(title, textInput = !kind.keypad && step in setOf(SaveStep.Secret, SaveStep.Repeat)) {
        when (step) {
            SaveStep.Confirm -> {
                val masked = remember(card) { card.prefill!!.withChars(kind::mask) }
                Text(stringResource(R.string.vault_offer_body, kindName(kind), card.entry), style = HuangerType.Body, color = HuangerTheme.colors.ink)
                Text(masked, Modifier.padding(vertical = 8.dp).testTag("vault-mask"), fontSize = 18.sp, letterSpacing = 2.sp, color = HuangerTheme.colors.ink)
                // 如实写:这条已经发给过模型,存进去撤不回
                Text(stringResource(R.string.vault_offer_sent), style = HuangerType.Caption, fontWeight = FontWeight.SemiBold, color = HuangerTheme.colors.bad)
                if (card.replaces) Text(stringResource(R.string.vault_replaces, card.entry), Modifier.padding(top = 4.dp), style = HuangerType.Caption, color = HuangerTheme.colors.ink2)
                Buttons(onCancel = { done(VaultSave.Declined) }, cancel = stringResource(R.string.vault_offer_no), primary = stringResource(R.string.vault_offer_yes), enabled = !busy) {
                    error = null; step = VaultCardFlow.afterSecret(card)
                }
            }
            SaveStep.Secret, SaveStep.Repeat -> {
                val d = if (step == SaveStep.Secret) secret else repeat
                val label = stringResource(if (step == SaveStep.Secret) R.string.vault_value_enter else R.string.vault_value_repeat, kindName(kind))
                if (kind.keypad) {
                    Prompt(label, VaultCardFlow.shown(kind, d.copy()), error, hint = stringResource(hintOf(kind)))
                    Keypad(d, VaultCardFlow.keys(kind), enabled = !busy)
                } else {
                    Prompt(label, null, error, hint = stringResource(hintOf(kind)))
                    SystemSecretField(d, key = step)
                }
                if (card.replaces && step == SaveStep.Secret) Text(stringResource(R.string.vault_replaces, card.entry), Modifier.padding(top = 4.dp), style = HuangerType.Caption, color = HuangerTheme.colors.ink2)
                Buttons(onCancel = { done(VaultSave.Declined) }, primary = stringResource(R.string.vault_next),
                    enabled = d.length > 0 && !busy) {
                    val c = d.copy()
                    val ok = try { kind.valid(c) } finally { c.fill('\u0000') }
                    when {
                        !ok -> { error = tr(invalidOf(kind)); d.wipe() }
                        step == SaveStep.Secret -> { error = null; step = VaultCardFlow.afterFirstEntry(card) }
                        secret.same(repeat) -> { error = null; step = VaultCardFlow.afterSecret(card) }
                        else -> { error = tr(R.string.vault_secret_mismatch); secret.wipe(); repeat.wipe(); step = SaveStep.Secret }
                    }
                }
            }
            SaveStep.AddPin -> {
                Text(stringResource(R.string.vault_addpin_body), style = HuangerType.Body, color = HuangerTheme.colors.ink)
                VerifyStep(vault, fingerprint = true, pinRequired = false, fpSubtitle = tr(R.string.vault_fp_save, card.entry),
                    onKey = { k -> oldKey = k; step = SaveStep.NewPin },
                    onLocked = { done(VaultSave.Locked(it)) }, onUnavailable = { done(VaultSave.Unavailable(it)) },
                    onCancel = { done(VaultSave.Declined) })
            }
            SaveStep.NewPin, SaveStep.RepeatPin -> VaultPinSetup(
                busy = busy, biometric = card.biometric, withFingerprint = withFingerprint, onFingerprint = { withFingerprint = it },
                onCancel = { done(VaultSave.Declined) }, onPin = { p -> pinSet(p) })
            SaveStep.Verify -> VerifyStep(vault, card.fingerprint, pinRequired = true, fpSubtitle = tr(R.string.vault_fp_save, card.entry),
                onKey = { k -> saveWith(k) },
                onLocked = { done(VaultSave.Locked(it)) }, onUnavailable = { done(VaultSave.Unavailable(it)) },
                onCancel = { done(VaultSave.Declined) })
        }
    }
}

/**
 * 设 6 位校验码:输一遍、再输一遍,两次一致才交出([onPin] 拿到的数组由它清零)。可复用:密码箱首次建箱、老指纹箱补设,
 * 以及云端同步在新设备上恢复密码箱时(SyncKeyDialogs)都走这一个。[biometric] 为 true 时第二步下面给「同时允许用指纹」开关。
 */
@Composable
internal fun VaultPinSetup(
    busy: Boolean, onCancel: () -> Unit, onPin: (CharArray) -> Unit,
    biometric: Boolean = false, withFingerprint: Boolean = false, onFingerprint: (Boolean) -> Unit = {},
) {
    val pin = rememberChars(VaultLockout.PIN_LENGTH)
    val pin2 = rememberChars(VaultLockout.PIN_LENGTH)
    var again by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val d = if (again) pin2 else pin
    if (!again) Text(stringResource(R.string.vault_setup_body), Modifier.padding(bottom = 6.dp), style = HuangerType.Caption, color = HuangerTheme.colors.ink2)
    Prompt(stringResource(if (!again) R.string.vault_pin_new else R.string.vault_pin_repeat), "●".repeat(d.length).ifEmpty { " " }, error)
    Keypad(d, VaultCardFlow.keys(VaultKind.Digits), enabled = !busy)
    if (again && biometric) Row(Modifier.padding(top = 8.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.vault_fp_optional), Modifier.weight(1f), style = HuangerType.Caption, color = HuangerTheme.colors.ink2)
        HuangerSwitch(withFingerprint, onFingerprint, Modifier.testTag("vault-fp-switch"))
    }
    Buttons(onCancel = onCancel, primary = stringResource(if (!again) R.string.vault_next else R.string.vault_save),
        enabled = d.length == VaultLockout.PIN_LENGTH && !busy) {
        when {
            !again -> { error = null; again = true }
            !pin.same(pin2) -> { error = tr(R.string.vault_pin_mismatch); pin.wipe(); pin2.wipe(); again = false }
            else -> { val p = pin.copy(); pin.wipe(); pin2.wipe(); onPin(p) }
        }
    }
}

@Composable
private fun UseCard(vault: Vault, card: Vault.Card.Use) {
    // 聊天输入框:先核对收件人,确认后才验证
    var recipientOk by remember(card) { mutableStateOf(card.recipient == null) }
    val title = if (card.recipient != null) stringResource(R.string.vault_send_title, card.entry) else stringResource(R.string.vault_use_title, card.entry)
    CardFrame(title) {
        card.app?.let { Text(stringResource(R.string.vault_use_app, it), style = HuangerType.Body, color = HuangerTheme.colors.ink) }
        card.field?.let { Text(stringResource(R.string.vault_use_field, it), style = HuangerType.Body, color = HuangerTheme.colors.ink) }
        card.reason?.let { Text(stringResource(R.string.vault_use_for, it), style = HuangerType.Body, color = HuangerTheme.colors.ink) }
        if (!recipientOk) {
            RecipientBlock(card.recipient!!)
            Buttons(onCancel = { vault.answer(card, VaultUnlock.Declined) }, primary = stringResource(R.string.vault_send_confirm), enabled = true) {
                recipientOk = true
            }
            return@CardFrame
        }
        Box(Modifier.padding(top = 8.dp)) {
            VerifyStep(vault, card.fingerprint, card.pinRequired, tr(R.string.vault_fp_use, card.entry, card.app.orEmpty()),
                onKey = { k -> vault.answer(card, vault.openWith(k, card.entry)) },
                onLocked = { vault.answer(card, VaultUnlock.Locked(it)) },
                onUnavailable = { vault.answer(card, VaultUnlock.Unavailable(it)) },
                onCancel = { vault.answer(card, VaultUnlock.Declined) })
        }
    }
}

/** 聊天输入框那一页能读到的收件人线索,原样列出请用户核对。读不到时直说。 */
@Composable
private fun RecipientBlock(r: VaultRecipient) {
    val c = HuangerTheme.colors
    Column(Modifier.padding(top = 8.dp).fillMaxWidth().background(c.warnSoft, RoundedCornerShape(10.dp)).padding(10.dp).testTag("vault-recipient")) {
        Text(stringResource(R.string.vault_send_check), style = HuangerType.Caption, fontWeight = FontWeight.SemiBold, color = c.ink)
        val title = r.title
        if (title.isNullOrBlank()) Text(stringResource(R.string.vault_send_unknown), style = HuangerType.Body, color = c.bad)
        else Text(stringResource(if (r.group) R.string.vault_send_group else R.string.vault_send_to, title), style = HuangerType.BodyStrong, color = c.ink)
        r.details.forEach { Text(it, style = HuangerType.Caption, color = c.ink2) }
        if (r.recent.isNotEmpty()) {
            Text(stringResource(R.string.vault_send_recent), Modifier.padding(top = 4.dp), style = HuangerType.Caption, color = c.ink2)
            r.recent.forEach { Text("· $it", style = HuangerType.Caption, color = c.ink2) }
        }
        Text(stringResource(R.string.vault_send_note), Modifier.padding(top = 4.dp), style = HuangerType.Caption, color = c.ink3)
    }
}

/**
 * 验证一次拿到数据钥:6 位校验码(错误次数与冷却,卡片上写还剩几次)或用户另开的指纹。[onKey] 在后台线程调,拿到的钥匙由它清零。
 * [pinRequired] 为 false 只在 0.6.18 以前只用指纹建的箱。
 */
@Composable
internal fun VerifyStep(
    vault: Vault, fingerprint: Boolean, pinRequired: Boolean, fpSubtitle: String,
    onKey: (ByteArray) -> Unit, onLocked: (Long?) -> Unit, onUnavailable: (String) -> Unit, onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var remaining by remember { mutableStateOf<Int?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) { remaining = withContext(Dispatchers.IO) { runCatching { vault.store.pinRemaining() }.getOrNull() } }

    fun fingerprintNow() = scope.launch {
        busy = true
        try {
            val cipher = vault.bioUnlockCipher().getOrElse {
                // 系统作废了绑定指纹的钥匙(指纹变了)或钥匙没了:有 6 位校验码的照常用码;老指纹箱打不开了
                if (pinRequired) { error = tr(R.string.vault_fp_changed_pin); return@launch }
                onUnavailable("key_invalidated"); return@launch
            }
            when (val b = VaultKeys.authenticate(context, tr(R.string.vault_fp_title), fpSubtitle, tr(R.string.cancel), cipher)) {
                is VaultKeys.Bio.Ok -> withContext(Dispatchers.Default) { onKey(vault.store.unlockBiometric(b.cipher)) }
                VaultKeys.Bio.Cancelled -> Unit
                is VaultKeys.Bio.Error -> error = tr(R.string.vault_fp_failed)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { onUnavailable("unreadable") }
        finally { busy = false }
    }

    if (pinRequired) {
        val pin = rememberChars(VaultLockout.PIN_LENGTH)
        Prompt(stringResource(R.string.vault_pin_enter), "●".repeat(pin.length).ifEmpty { " " }, error)
        VaultCardFlow.remainingLine(remaining)?.let { Text(tr(R.string.vault_pin_left, it), style = HuangerType.Caption, color = HuangerTheme.colors.ink3) }
        Keypad(pin, VaultCardFlow.keys(VaultKind.Digits), enabled = !busy)
        if (fingerprint) HuangerButton(stringResource(R.string.vault_use_fingerprint), { fingerprintNow() }, Modifier.padding(top = 8.dp).fillMaxWidth().testTag("vault-fp"),
            kind = ButtonKind.Tonal, size = ButtonSize.Medium, enabled = !busy)
        Buttons(onCancel = onCancel, primary = stringResource(R.string.vault_allow), enabled = pin.length == VaultLockout.PIN_LENGTH && !busy) {
            val p = pin.copy()
            pin.wipe()
            scope.launch {
                busy = true
                try {
                    when (val r = withContext(Dispatchers.Default) { vault.store.unlockPin(p) }) {
                        is VaultStore.PinCheck.Ok -> withContext(Dispatchers.Default) { onKey(r.key) }
                        is VaultStore.PinCheck.Wrong -> { error = tr(R.string.vault_pin_wrong, r.remaining); remaining = r.remaining }
                        is VaultStore.PinCheck.Wait -> error = tr(R.string.vault_pin_wait, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.untilMs)))
                        VaultStore.PinCheck.Locked -> if (fingerprint) error = tr(R.string.vault_locked_fp) else onLocked(null)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { onUnavailable("unreadable") }
                finally { p.fill('\u0000'); busy = false }
            }
        }
    } else {
        error?.let { Text(it, Modifier.padding(bottom = 6.dp), style = HuangerType.Caption, color = HuangerTheme.colors.bad) }
        Buttons(onCancel = onCancel, primary = stringResource(R.string.vault_allow), enabled = !busy) { fingerprintNow() }
    }
}

/**
 * 设置里另开指纹:先输对 6 位校验码解开数据钥,再过一次系统指纹,用绑定指纹的钥匙另包一份(6 位校验码那份照旧在)。
 * [onDone] 交回开好没有。
 */
@Composable
internal fun VaultEnableFingerprint(vault: Vault, onDone: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    CardFrame(stringResource(R.string.vault_fp_setting)) {
        VerifyStep(vault, fingerprint = false, pinRequired = true, fpSubtitle = "",
            onKey = { k ->
                scope.launch {
                    val ok = try {
                        val cipher = withContext(Dispatchers.Default) { VaultKeys.setupCipher() }
                        val b = VaultKeys.authenticate(context, tr(R.string.vault_fp_title), tr(R.string.vault_fp_enable), tr(R.string.cancel), cipher)
                        b is VaultKeys.Bio.Ok && withContext(Dispatchers.Default) { runCatching { vault.store.enableBiometric(k, b.cipher) }.isSuccess }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false } finally { k.fill(0) }
                    onDone(ok)
                }
            },
            onLocked = { onDone(false) }, onUnavailable = { onDone(false) }, onCancel = { onDone(false) })
    }
}

/** 过去了的密码箱卡(存好、取消、超时):同一个卡框和标题,只写一句「已结束」,没有键盘和按钮,点了也不交任何东西。 */
@Composable
internal fun VaultDoneCard(title: String) {
    CardFrame(title) {
        Text(stringResource(R.string.vault_card_done),
            Modifier.testTag("vault-card-done"), style = HuangerType.Caption, color = HuangerTheme.colors.ink3)
    }
}

@Composable
private fun CardFrame(title: String, textInput: Boolean = false, body: @Composable () -> Unit) {
    val c = HuangerTheme.colors
    HuangerCard(Modifier.padding(top = 8.dp, bottom = 12.dp).testTag("vault-card")) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(c.warnSolid, CircleShape))
                Text(title, style = HuangerType.BodyStrong, color = c.ink)
            }
            // 醒目写明:只在这台手机上、不上传、看不到改不了;用系统输入法时另写输入法可能看到按键
            val note = listOfNotNull(stringResource(R.string.vault_note), stringResource(R.string.vault_ime_note).takeIf { textInput }).joinToString("\n")
            Text(note, Modifier.padding(top = 8.dp, bottom = 10.dp).fillMaxWidth()
                .background(c.warnSoft, RoundedCornerShape(10.dp)).padding(10.dp),
                style = HuangerType.Caption, fontWeight = FontWeight.SemiBold, color = c.ink)
            body()
        }
    }
}

@Composable
private fun Prompt(label: String, shown: String?, error: String?, hint: String? = null) {
    Text(label, style = HuangerType.Body, color = HuangerTheme.colors.ink)
    shown?.let { Text(it, Modifier.padding(vertical = 8.dp).testTag("vault-dots"), fontSize = 20.sp, letterSpacing = 4.sp, color = HuangerTheme.colors.ink) }
    hint?.let { Text(it, style = HuangerType.Caption, color = HuangerTheme.colors.ink3) }
    error?.let { Text(it, Modifier.padding(top = 4.dp), style = HuangerType.Caption, color = HuangerTheme.colors.bad) }
}

/**
 * 字母密码、账号、API Key 的系统输入框:密码输入类型(圆点、不联想)、IME_FLAG_NO_PERSONALIZED_LEARNING(输入法不学)、
 * 不参与自动填充。每次改动把字读进 [d] 后立刻清空输入框里的 Editable 之外的副本(Editable 本身随框销毁)。
 */
@Composable
private fun SystemSecretField(d: Chars, key: Any) {
    val c = HuangerTheme.colors
    AndroidView(
        factory = { ctx ->
            EditText(ctx).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
                importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                isSingleLine = true
                isSaveEnabled = false
                tag = "vault-text"
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: android.text.Editable?) {
                        val n = s?.length ?: 0
                        val buf = CharArray(n)
                        s?.getChars(0, n, buf, 0)
                        d.set(buf)
                        buf.fill('\u0000')
                    }
                })
            }
        },
        update = { v -> if (d.length == 0 && v.text.isNotEmpty()) v.text.clear() },
        onRelease = { v -> v.text.clear() },
        modifier = Modifier.padding(top = 8.dp).fillMaxWidth().background(c.greySoft, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp).testTag("vault-text-$key"),
    )
}

/** 卡片自带的键盘(不弹系统输入法,输入法 App 收不到这些字):[keys] 是 0–9,证件号多一个 X。 */
@Composable
private fun Keypad(d: Chars, keys: String, enabled: Boolean) {
    val rows = listOf("123", "456", "789")
    Column(Modifier.padding(top = 10.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                r.forEach { c -> HuangerButton("$c", { d.add(c) }, Modifier.weight(1f), kind = ButtonKind.Tonal, size = ButtonSize.Medium, enabled = enabled) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if ('X' in keys) HuangerButton("X", { d.add('X') }, Modifier.weight(1f), kind = ButtonKind.Tonal, size = ButtonSize.Medium, enabled = enabled)
            else Box(Modifier.weight(1f))
            HuangerButton("0", { d.add('0') }, Modifier.weight(1f), kind = ButtonKind.Tonal, size = ButtonSize.Medium, enabled = enabled)
            HuangerButton(stringResource(R.string.vault_backspace), { d.back() }, Modifier.weight(1f), kind = ButtonKind.Tonal, size = ButtonSize.Medium, enabled = enabled)
        }
    }
}

@Composable
private fun Buttons(onCancel: () -> Unit, primary: String, enabled: Boolean, cancel: String = stringResource(R.string.cancel), onPrimary: () -> Unit) {
    Row(Modifier.padding(top = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HuangerButton(cancel, onCancel, Modifier.weight(1f), kind = ButtonKind.Tonal, size = ButtonSize.Medium)
        HuangerButton(primary, onPrimary, Modifier.weight(1f).testTag("vault-primary"), kind = ButtonKind.Accent, size = ButtonSize.Medium, enabled = enabled)
    }
}

@Composable
private fun kindName(kind: VaultKind): String = stringResource(when (kind) {
    VaultKind.Digits -> R.string.vault_kind_digits
    VaultKind.Password -> R.string.vault_kind_password
    VaultKind.Account -> R.string.vault_kind_account
    VaultKind.IdNumber -> R.string.vault_kind_id
    VaultKind.CardNumber -> R.string.vault_kind_card
    VaultKind.ApiKey -> R.string.vault_kind_key
})

private fun hintOf(kind: VaultKind): Int = when (kind) {
    VaultKind.Digits -> R.string.vault_secret_hint
    VaultKind.IdNumber -> R.string.vault_hint_id
    VaultKind.CardNumber -> R.string.vault_hint_card
    VaultKind.Password, VaultKind.Account -> R.string.vault_hint_text
    VaultKind.ApiKey -> R.string.vault_hint_key
}

private fun invalidOf(kind: VaultKind): Int = when (kind) {
    VaultKind.Digits -> R.string.vault_bad_digits
    VaultKind.IdNumber -> R.string.vault_bad_id
    VaultKind.CardNumber -> R.string.vault_bad_card
    else -> R.string.vault_bad_text
}
