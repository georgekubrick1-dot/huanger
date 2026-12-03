package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.account.E2eCodec
import ai.xianhuang.agent.account.E2eSync
import ai.xianhuang.agent.account.HandoffCodec
import ai.xianhuang.agent.account.HandoffQr
import ai.xianhuang.agent.account.SyncKeyActions
import ai.xianhuang.agent.account.SyncKeyPackage
import ai.xianhuang.agent.realtime.RealtimeEvent
import ai.xianhuang.agent.realtime.SyncHandoffNotifier
import ai.xianhuang.agent.ui.components.AlertDialog
import ai.xianhuang.agent.vault.Vault
import ai.xianhuang.agent.vault.VaultKeys
import android.os.Build
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 云端同步的钥匙流程(ADR 0048「16:04 修订」)。只有一个 6 位「二次验证密码」(密码箱的那个,只在本机用),没有同步密码:
 * - [SyncKeyMode.Setup] 开通:没设二次验证密码先用 [VaultPinSetup] 设一个(设过就输对一次)→ 生成 24 位恢复码 → 展示、请用户截图/抄写/存到别处 →
 *   用户确认已保存 → 建密钥包,K 用二次验证密码包在本机;
 * - [SyncKeyMode.Unlock] 新设备或重装:输入恢复码或选「用旧手机授权」→ 验证(或新设)二次验证密码 → 包好本机钥匙后才同步;不输就不同步,也不覆盖云端;
 *   忘了恢复码可以「重置」:清空云端、生成新钥和新恢复码;
 * - [SyncKeyMode.Rotate] 重新生成恢复码:输对二次验证密码 → 新恢复码 → 用户确认已保存 → 覆盖服务端的恢复码包装,旧恢复码作废。
 * 设、验二次验证密码复用密码箱卡片([VaultPinSetup]、[VerifyStep]),不另做一套。
 */
@Composable
internal fun SyncKeyDialogs(onDismiss: () -> Unit, mode: SyncKeyMode) {
    val app = LocalContext.current.applicationContext as HuangerApp
    val account = app.account.user.collectAsState().value?.accountId ?: return
    val vault = remember { Vault.get(app) }
    val actions = remember { SyncKeyActions(app.e2eSync, vault.store) }
    val scope = rememberCoroutineScope()
    val hasPin = remember { runCatching { vault.store.hasPin() }.getOrDefault(false) }
    val legacyBio = remember { runCatching { vault.store.mode() == ai.xianhuang.agent.vault.VaultStore.Mode.Biometric && !vault.store.hasPin() }.getOrDefault(false) }
    val fingerprint = remember { runCatching { vault.fingerprintOn() }.getOrDefault(false) && VaultKeys.biometricReady(app) }
    var step by remember { mutableStateOf(SyncKeyFlow.first(mode, hasPin, legacyBio)) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    /** 开通、重置时生成好、还没上传的密钥包和恢复码。 */
    var prepared by remember { mutableStateOf<Triple<SyncKeyPackage, SyncKeyPackage.Unwrapped, String>?>(null) }
    /** 恢复码或旧手机授权解开、还没用二次验证密码包好的钥。 */
    var unlocked by remember { mutableStateOf<SyncKeyPackage.Unwrapped?>(null) }
    /** 重新生成恢复码时的新恢复码。 */
    var rotated by remember { mutableStateOf<String?>(null) }
    /** 新手机发起配对后的会话(含临时 X25519 密钥对,退出或解开后清零)。 */
    var handoff by remember { mutableStateOf<E2eSync.HandoffSession?>(null) }
    var handoffTry by remember { mutableIntStateOf(0) }
    var handoffLeftSec by remember { mutableIntStateOf(0) }
    var handoffDone by remember { mutableStateOf(false) }
    /** 这一次输对(或刚设好)二次验证密码解开的密码箱数据钥。 */
    var localKey by remember { mutableStateOf<ByteArray?>(null) }
    DisposableEffect(Unit) { onDispose { prepared?.second?.wipe(); unlocked?.wipe(); handoff?.wipe(); localKey?.fill(0) } }
    // 恢复码在屏上时不让截屏进最近任务、录屏(用户要截图保存时系统截屏同样被挡,所以文案主推抄写和存到别处)

    fun finish() { prepared?.second?.wipe(); unlocked?.wipe(); handoff?.wipe(); handoff = null; localKey?.fill(0); onDismiss() }
    fun fail(prefix: String, e: Throwable?) { error = prefix + (e?.message?.let { "：$it" }.orEmpty()) }

    /** 拿到本机数据钥之后接着走。 */
    fun withKey(k: ByteArray) {
        localKey?.fill(0); localKey = k; error = null
        when (step) {
            SyncStep.SetPin, SyncStep.VerifyPin -> when (mode) {
                SyncKeyMode.Setup -> scope.launch {
                    busy = true
                    prepared = withContext(Dispatchers.Default) { actions.prepare(account) }
                    busy = false; step = SyncStep.ShowCode
                }
                SyncKeyMode.Rotate -> { rotated = actions.newRecoveryCode(); step = SyncStep.ShowCode }
                SyncKeyMode.Unlock -> scope.launch {
                    val keys = unlocked ?: return@launch
                    unlocked = null; busy = true
                    val r = withContext(Dispatchers.IO) { runCatching { actions.finishUnlock(account, k, keys) } }
                    busy = false
                    if (r.getOrNull() == true) { app.recordCloud.onSyncKeyReady(); pushVault(app); finish() } else fail("接上云端同步失败", r.exceptionOrNull())
                }
            }
            SyncStep.ResetVerifyPin -> scope.launch {
                busy = true
                prepared = withContext(Dispatchers.Default) { actions.prepare(account) }
                busy = false; step = SyncStep.ShowCode
            }
            else -> Unit
        }
    }

    if (step == SyncStep.HandoffWait) {
        LaunchedEffect(handoffTry) {
            handoff?.wipe(); handoff = null; handoffDone = false; error = null; busy = true
            val modelName = listOfNotNull(Build.MANUFACTURER?.trim(), Build.MODEL?.trim())
                .distinct().joinToString(" ").trim().ifEmpty { null }
            val created = withContext(Dispatchers.IO) { runCatching { actions.startHandoff(modelName) } }
            busy = false
            val session = created.getOrNull()
            if (session == null) {
                handoffDone = true
                fail("发起配对失败", created.exceptionOrNull())
                return@LaunchedEffect
            }
            handoff = session
            handoffLeftSec = ((session.expiresAt - System.currentTimeMillis() + 999) / 1000).toInt().coerceAtLeast(0)
            val nudge = Channel<Unit>(Channel.CONFLATED)
            val watchJob = launch {
                app.realtime.events.collect { e ->
                    if (e is RealtimeEvent.SyncHandoff && e.id == session.id && (e.action == "approved" || e.action == "rejected")) nudge.trySend(Unit)
                }
            }
            val tickJob = launch {
                while (!handoffDone) {
                    val left = ((session.expiresAt - System.currentTimeMillis() + 999) / 1000).toInt().coerceAtLeast(0)
                    handoffLeftSec = left
                    if (left <= 0) break
                    delay(1_000)
                }
            }
            try {
                while (!handoffDone) {
                    val poll = withContext(Dispatchers.IO) { runCatching { actions.pollHandoff(account, session) } }
                    when (val res = poll.getOrNull()) {
                        is E2eSync.HandoffPoll.Approved -> {
                            session.wipe(); handoff = null; handoffDone = true
                            unlocked?.wipe(); unlocked = res.keys; error = null
                            step = SyncKeyFlow.pinStep(
                                reset = false,
                                hasPin = runCatching { vault.store.hasPin() }.getOrDefault(false),
                                legacyFingerprint = legacyBio,
                            )
                            return@LaunchedEffect
                        }
                        is E2eSync.HandoffPoll.Pending -> {
                            handoffLeftSec = ((res.expiresAt - System.currentTimeMillis() + 999) / 1000).toInt().coerceAtLeast(0)
                        }
                        E2eSync.HandoffPoll.Expired -> {
                            session.wipe(); handoffDone = true
                            error = "配对请求已过期，请重新获取配对码"
                            return@LaunchedEffect
                        }
                        E2eSync.HandoffPoll.Rejected -> {
                            session.wipe(); handoffDone = true
                            error = SyncKeyCopy.HANDOFF_REJECTED
                            return@LaunchedEffect
                        }
                        E2eSync.HandoffPoll.Used -> {
                            session.wipe(); handoffDone = true
                            error = "配对请求已被使用，请重新获取配对码"
                            return@LaunchedEffect
                        }
                        E2eSync.HandoffPoll.Corrupt -> {
                            session.wipe(); handoffDone = true
                            error = "收到的授权数据校验失败，请重新发起配对"
                            return@LaunchedEffect
                        }
                        null -> Unit // 短暂网络波动继续等
                    }
                    withTimeoutOrNull(2_000) { nudge.receive() }
                }
            } finally {
                watchJob.cancel()
                tickJob.cancel()
            }
        }
    }

    val title: String
    val body: @Composable () -> Unit
    var confirm: String? = null
    var onConfirm: () -> Unit = {}
    var dismissText = "取消"
    var onDismissBtn: () -> Unit = { finish() }
    when (step) {
        SyncStep.LegacyFingerprint -> {
            title = "先补设二次验证密码"
            body = { Text(SyncKeyCopy.LEGACY) }
            confirm = "知道了"; onConfirm = { finish() }
        }
        SyncStep.SetPin -> {
            title = "设置二次验证密码"
            body = { Column {
                Text(SyncKeyCopy.PIN_WHY)
                VaultPinSetup(busy = busy, onCancel = { finish() }, onPin = { p ->
                    scope.launch {
                        busy = true
                        val r = withContext(Dispatchers.Default) { runCatching { VaultKeys.deleteBioKey(); vault.store.setupPin(p) } }
                        p.fill('\u0000'); busy = false
                        r.getOrNull()?.let(::withKey) ?: fail("设置失败", r.exceptionOrNull())
                    }
                })
            } }
        }
        SyncStep.VerifyPin, SyncStep.ResetVerifyPin -> {
            title = "输入二次验证密码"
            body = { Column {
                Text(if (mode == SyncKeyMode.Rotate) SyncKeyCopy.ROTATE_VERIFY else SyncKeyCopy.PIN_WHY)
                VerifyStep(vault, fingerprint, pinRequired = true, fpSubtitle = "云端同步",
                    onKey = { k -> scope.launch { withKey(k) } },
                    onLocked = { error = "二次验证密码已锁定，只能在安全中心清空密码箱后重设" },
                    onUnavailable = { error = "读不出这台手机的密码箱，请在安全中心清空后重设" },
                    onCancel = { finish() })
            } }
        }
        SyncStep.ShowCode -> {
            val shown = SyncKeyFlow.codeOf(mode, prepared?.third, rotated)
            title = if (mode == SyncKeyMode.Rotate) "新的恢复码" else "保存恢复码"
            body = { Column {
                Text(when {
                    mode == SyncKeyMode.Rotate -> SyncKeyCopy.ROTATE_SHOW
                    step == SyncStep.ShowCode && mode == SyncKeyMode.Unlock -> SyncKeyCopy.RESET_SHOW
                    else -> SyncKeyCopy.SETUP_SHOW
                })
                Spacer(Modifier.height(8.dp))
                Text(shown.orEmpty(), Modifier.testTag("sync-recovery-code"), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(SyncKeyCopy.KEEP_IT)
            } }
            confirm = "我已保存"
            onConfirm = { error = null; step = SyncStep.ConfirmSaved }
        }
        SyncStep.ConfirmSaved -> {
            title = "确认已保存恢复码？"
            body = { Column {
                Text(SyncKeyCopy.CONFIRM)
                error?.let { Text(it, Modifier.padding(top = 6.dp)) }
            } }
            confirm = if (busy) "正在保存…" else "确认，已保存"
            dismissText = "回去再看"; onDismissBtn = { step = SyncStep.ShowCode }
            onConfirm = onConfirm@{
                if (busy) return@onConfirm
                val k = localKey ?: return@onConfirm finish()
                busy = true
                scope.launch {
                    when (mode) {
                        SyncKeyMode.Setup -> {
                            val p = prepared ?: return@launch
                            prepared = null
                            val r = withContext(Dispatchers.IO) { runCatching { actions.commitSetup(account, k, p) } }
                            busy = false
                            when (r.getOrNull()) {
                                is E2eSync.Commit.Ok -> { app.recordCloud.onSyncKeyReady(); pushVault(app); finish() }
                                // 另一台手机抢先开通:改走输入恢复码
                                E2eSync.Commit.Conflict -> { error = null; code = ""; step = SyncStep.EnterCode }
                                null -> { fail("开通失败", r.exceptionOrNull()); prepared = actions.prepare(account); step = SyncStep.ShowCode }
                            }
                        }
                        SyncKeyMode.Rotate -> {
                            val c = rotated ?: return@launch
                            val r = withContext(Dispatchers.IO) { runCatching { actions.rotateRecovery(account, k, c) } }
                            busy = false
                            when (r.getOrNull()) {
                                SyncKeyActions.Rotate.Ok -> { app.recordCloud.onSyncKeyReady(); finish() }
                                SyncKeyActions.Rotate.NoLocalCopy -> error = "这台手机没有保存同步钥匙，请在已开通的手机上重新生成，或重置"
                                SyncKeyActions.Rotate.KeyChanged -> error = "云端同步已在别的设备上重置，请输入新的恢复码"
                                SyncKeyActions.Rotate.Conflict -> error = "云端刚有变化，请稍后再试"
                                null -> fail("重新生成失败，旧恢复码仍然有效", r.exceptionOrNull())
                            }
                        }
                        SyncKeyMode.Unlock -> {
                            // 重置
                            val p = prepared ?: return@launch
                            prepared = null
                            val r = withContext(Dispatchers.IO) { runCatching { actions.reset(account, k, p) } }
                            busy = false
                            if (r.getOrNull() == true) { app.recordCloud.onSyncKeyReady(); pushVault(app); finish() }
                            else { fail("重置失败，云端没有改动", r.exceptionOrNull()); prepared = actions.prepare(account); step = SyncStep.ShowCode }
                        }
                    }
                }
            }
        }
        SyncStep.EnterCode -> {
            title = "输入恢复码"
            body = { Column {
                Text(SyncKeyCopy.UNLOCK)
                Spacer(Modifier.height(8.dp))
                NoLearningField(code, { code = it }, "24 位恢复码", password = false)
                error?.let { Text(it) }
                TextButton(
                    onClick = { error = null; step = SyncStep.HandoffWait },
                    modifier = Modifier.testTag("sync-use-old-phone"),
                ) { Text("用旧手机授权") }
                TextButton(onClick = { error = null; step = SyncStep.ResetConfirm }) { Text("恢复码丢了，重置") }
            } }
            confirm = if (busy) "正在解开…" else "解开"
            dismissText = "暂不同步"
            onConfirm = onConfirm@{
                val wait = UnlockLimiter.waitMs(account)
                if (wait > 0) { error = "试错太多次，请 ${(wait + 999) / 1000} 秒后再试"; return@onConfirm }
                if (E2eCodec.normalizeRecovery(code) == null) { error = "恢复码是 24 位字母和数字，请对照再输一次"; return@onConfirm }
                if (busy) return@onConfirm
                busy = true
                scope.launch {
                    val r = withContext(Dispatchers.Default) { runCatching { actions.unlock(account, code) } }
                    busy = false
                    when (val u = r.getOrNull()) {
                        is SyncKeyPackage.Unlock.Ok -> {
                            UnlockLimiter.ok(account); unlocked?.wipe(); unlocked = u.keys; code = ""; error = null
                            step = SyncKeyFlow.pinStep(reset = false, hasPin = runCatching { vault.store.hasPin() }.getOrDefault(false), legacyFingerprint = legacyBio)
                        }
                        SyncKeyPackage.Unlock.Wrong -> { UnlockLimiter.fail(account); error = "恢复码不对" }
                        SyncKeyPackage.Unlock.Unsupported -> error = "云端用了更新的加密方式，请先把闲晃更新到最新版本"
                        SyncKeyPackage.Unlock.Corrupt -> error = "云端的密钥包损坏，可以重置后重新上传"
                        null -> fail("解开失败", r.exceptionOrNull())
                    }
                }
            }
        }
        SyncStep.HandoffWait -> {
            val s = handoff
            title = "用旧手机授权"
            body = { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(SyncKeyCopy.HANDOFF_WAIT, Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                if (busy && s == null) {
                    Text("正在生成临时密钥并发起配对…", style = MaterialTheme.typography.bodyMedium)
                } else if (s != null) {
                    Text(
                        HandoffCodec.formatCode(s.code),
                        Modifier.testTag("sync-handoff-code"),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.height(10.dp))
                    HandoffQrBox(s.qrPayload)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "配对 ID：${s.id.take(8)}…${s.id.takeLast(8)}\n公钥指纹：${s.fingerprint.take(16)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (!handoffDone && handoffLeftSec > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text("等待旧手机确认（${handoffLeftSec / 60}:%02d 后过期）".format(handoffLeftSec % 60), style = MaterialTheme.typography.bodySmall)
                    }
                }
                error?.let { Text(it, Modifier.padding(top = 8.dp).fillMaxWidth(), color = MaterialTheme.colorScheme.error) }
            } }
            if (handoffDone) {
                confirm = "重新获取配对码"
                onConfirm = { handoffTry++ }
            }
            dismissText = "改输恢复码"
            onDismissBtn = { handoff?.wipe(); handoff = null; error = null; step = SyncStep.EnterCode }
        }
        SyncStep.ResetConfirm -> {
            title = "重置云端同步？"
            body = { Text(SyncKeyCopy.RESET) }
            confirm = "删除并重置"
            dismissText = "返回"; onDismissBtn = { step = SyncStep.EnterCode }
            onConfirm = { error = null; step = SyncKeyFlow.pinStep(reset = true, hasPin = runCatching { vault.store.hasPin() }.getOrDefault(false), legacyFingerprint = legacyBio) }
        }
        SyncStep.ResetSetPin -> {
            title = "设置二次验证密码"
            body = { Column {
                Text(SyncKeyCopy.PIN_WHY)
                VaultPinSetup(busy = busy, onCancel = { finish() }, onPin = { p ->
                    scope.launch {
                        busy = true
                        val r = withContext(Dispatchers.Default) { runCatching { VaultKeys.deleteBioKey(); vault.store.setupPin(p) } }
                        p.fill('\u0000'); busy = false
                        val k = r.getOrNull() ?: return@launch fail("设置失败", r.exceptionOrNull())
                        localKey?.fill(0); localKey = k
                        prepared = withContext(Dispatchers.Default) { actions.prepare(account) }
                        step = SyncStep.ShowCode
                    }
                })
            } }
        }
    }
    val showButtons = step !in SyncKeyFlow.CARD_STEPS
    AlertDialog(onDismissRequest = {}, title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { body(); if (!showButtons) error?.let { Text(it, Modifier.padding(top = 6.dp)) } } },
        confirmButton = { if (showButtons && confirm != null) TextButton(onClick = onConfirm, enabled = !busy) { Text(confirm) } },
        dismissButton = { if (showButtons) TextButton(onClick = onDismissBtn, enabled = !busy) { Text(dismissText) } })
}

/**
 * 旧手机授权新手机的弹窗:
 * 第一步请用户核对新手机屏幕上的 6 位配对码(并展示设备名与公钥指纹摘要),点「允许」后进入第二步输入本机 6 位二次验证密码解开 K‖VSK,
 * 用新手机公钥做 ECDH 加密上传。
 */
@Composable
internal fun HandoffApproveDialog(
    pending: E2eSync.PendingHandoff,
    onDismiss: () -> Unit,
    onApproved: () -> Unit,
    /** 核对时点了「取消」、请求已发出拒绝之后。 */
    onRejected: () -> Unit = onDismiss,
) {
    val app = LocalContext.current.applicationContext as HuangerApp
    val account = app.account.user.collectAsState().value?.accountId ?: return
    val vault = remember { Vault.get(app) }
    val actions = remember { SyncKeyActions(app.e2eSync, vault.store) }
    val fingerprint = remember { runCatching { vault.fingerprintOn() }.getOrDefault(false) && VaultKeys.biometricReady(app) }
    val scope = rememberCoroutineScope()
    var confirmedCode by remember(pending.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun approveWithKey(localKey: ByteArray) {
        scope.launch {
            busy = true; error = null
            val r = withContext(Dispatchers.IO) {
                try {
                    runCatching { actions.approveHandoff(account, localKey, pending) }
                } finally {
                    localKey.fill(0)
                }
            }
            busy = false
            when (r.getOrNull()) {
                SyncKeyActions.HandoffApprove.Ok -> {
                    SyncHandoffNotifier(app).cancel()
                    onApproved()
                }
                SyncKeyActions.HandoffApprove.NoLocalCopy -> error = "这台手机没有保存同步钥匙，无法给新手机授权"
                SyncKeyActions.HandoffApprove.Expired -> error = "配对请求已过期，请在新手机上重新获取配对码"
                SyncKeyActions.HandoffApprove.Used -> error = "该配对请求已处理过"
                SyncKeyActions.HandoffApprove.KeyChanged -> error = "云端同步钥匙已变化，请刷新后再试"
                null -> error = "授权上传失败" + (r.exceptionOrNull()?.message?.let { "：$it" }.orEmpty())
            }
        }
    }

    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (!confirmedCode) "允许新手机同步？" else "输入二次验证密码") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!confirmedCode) {
                    val who = pending.deviceName?.let { "「$it」" } ?: "另一台手机"
                    Text("${who}正在请求迁移当前账号的云端同步钥匙。请核对新手机屏幕上的 6 位配对码是否完全一致：")
                    Spacer(Modifier.height(10.dp))
                    Text(
                        HandoffCodec.formatCode(pending.code),
                        Modifier.testTag("handoff-approve-code"),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "配对 ID：${pending.id.take(8)}…${pending.id.takeLast(8)}\n公钥指纹：${pending.fingerprint.take(16)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(SyncKeyCopy.HANDOFF_APPROVE_NOTE, style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error) }
                } else {
                    Text("输入这台手机的 6 位二次验证密码，解开同步钥匙并加密传给新手机。")
                    VerifyStep(
                        vault = vault,
                        fingerprint = fingerprint,
                        pinRequired = true,
                        fpSubtitle = "授权新手机同步",
                        onKey = { k -> approveWithKey(k) },
                        onLocked = { error = "二次验证密码已锁定，暂时无法授权" },
                        onUnavailable = { error = "读不出这台手机的密码箱，无法授权" },
                        onCancel = onDismiss,
                    )
                    error?.let { Text(it, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            if (!confirmedCode) {
                TextButton(onClick = { error = null; confirmedCode = true }, enabled = !busy, modifier = Modifier.testTag("handoff-approve-allow")) {
                    Text("一致，允许")
                }
            }
        },
        dismissButton = {
            if (!confirmedCode) {
                // 点「取消」要真的拒绝这次请求:新手机马上看到「对方已拒绝」并停止倒计时;拒绝没送达也照样关弹窗(请求 5 分钟自己过期)
                TextButton(onClick = {
                    scope.launch {
                        busy = true
                        withContext(Dispatchers.IO) { runCatching { actions.rejectHandoff(pending) } }
                        busy = false
                        SyncHandoffNotifier(app).cancel()
                        onRejected()
                    }
                }, enabled = !busy, modifier = Modifier.testTag("handoff-approve-reject")) { Text("取消") }
            }
        },
    )
}

@Composable
private fun HandoffQrBox(payload: String) {
    val matrix = remember(payload) { runCatching { HandoffQr.encode(payload) }.getOrNull() } ?: return
    Box(
        Modifier
            .size(164.dp)
            .background(Color.White, RoundedCornerShape(8.dp))
            .padding(10.dp)
            .testTag("sync-handoff-qr"),
    ) {
        Canvas(Modifier.size(144.dp)) {
            val n = matrix.size
            val cell = size.width / n
            for (y in 0 until n) for (x in 0 until n) {
                if (matrix.get(x, y)) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(x * cell, y * cell),
                        size = Size(cell + 0.4f, cell + 0.4f),
                    )
                }
            }
        }
    }
}

private fun pushVault(app: HuangerApp) {
    kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { runCatching { app.cloudSync.pushSealed("vault") } }
}

internal enum class SyncKeyMode { Setup, Unlock, Rotate }

internal enum class SyncStep { LegacyFingerprint, SetPin, VerifyPin, ShowCode, ConfirmSaved, EnterCode, HandoffWait, ResetConfirm, ResetSetPin, ResetVerifyPin }

/** 步骤的走法(纯逻辑,单测见 SyncKeyFlowTest)。 */
internal object SyncKeyFlow {
    /** 用密码箱卡片自带按钮的步骤(对话框不另给按钮)。 */
    val CARD_STEPS = setOf(SyncStep.SetPin, SyncStep.VerifyPin, SyncStep.ResetSetPin, SyncStep.ResetVerifyPin)

    /** 开通:没设二次验证密码先设,设过就输对;新设备先输恢复码;换恢复码先输对二次验证密码。 */
    fun first(mode: SyncKeyMode, hasPin: Boolean, legacyFingerprint: Boolean = false): SyncStep = when {
        // 0.6.18 以前只用指纹建的密码箱:先在密码箱里补设二次验证密码(存一项时会提示),不在这里重建,免得丢条目
        legacyFingerprint && mode != SyncKeyMode.Unlock -> SyncStep.LegacyFingerprint
        else -> firstFor(mode, hasPin)
    }

    private fun firstFor(mode: SyncKeyMode, hasPin: Boolean): SyncStep = when (mode) {
        SyncKeyMode.Setup -> if (hasPin) SyncStep.VerifyPin else SyncStep.SetPin
        SyncKeyMode.Unlock -> SyncStep.EnterCode
        SyncKeyMode.Rotate -> SyncStep.VerifyPin
    }

    /** 拿二次验证密码那一步:设过就输对,没设就设;老指纹箱先去补设(不在这里重建,免得丢条目)。 */
    fun pinStep(reset: Boolean, hasPin: Boolean, legacyFingerprint: Boolean): SyncStep = when {
        legacyFingerprint -> SyncStep.LegacyFingerprint
        hasPin -> if (reset) SyncStep.ResetVerifyPin else SyncStep.VerifyPin
        else -> if (reset) SyncStep.ResetSetPin else SyncStep.SetPin
    }

    fun codeOf(mode: SyncKeyMode, prepared: String?, rotated: String?): String? = if (mode == SyncKeyMode.Rotate) rotated else prepared
}

/** 云端同步钥匙流程的文案(ADR 0048「16:04 修订」)。 */
internal object SyncKeyCopy {
    const val PIN_WHY = "云端同步用你的 6 位二次验证密码保护这台手机上的同步钥匙，也是密码箱的二次验证密码。它只在这台手机上用，不上传。"
    const val SETUP_SHOW = "这是你的恢复码。换手机或重装闲晃时，要用它解开云端内容。"
    const val RESET_SHOW = "云端同步已准备重置。这是新的恢复码，确认保存后才会删除云端旧内容。"
    const val ROTATE_SHOW = "这是新的恢复码。确认保存后旧恢复码立即作废，其他已登录的手机不受影响。"
    const val ROTATE_VERIFY = "输入二次验证密码，重新生成恢复码。"
    const val KEEP_IT = "请截图、抄在纸上，或存到密码管理器等别的地方。服务器和开发者都无法解密你的云端内容，也帮不了你找回：恢复码丢了又没有已登录的旧手机，云端数据就解不开。"
    const val CONFIRM = "恢复码只显示这一次。确认你已经把它截图、抄写或存到了别处。"
    const val LEGACY = "这台手机的密码箱以前只用指纹。请先让晃儿往密码箱存一项，按提示补设 6 位二次验证密码，再回来开通云端同步。"
    const val UNLOCK = "这个账号的云端同步已加密。输入开通时保存的 24 位恢复码，或用已登录的旧手机授权，这台手机才会同步；不操作就不同步，也不会覆盖云端。"
    const val HANDOFF_WAIT = "请打开旧手机上的闲晃，点通知或进入「安全中心」，核对下面的 6 位配对码后点「允许」。配对请求 5 分钟内有效，仅可使用一次。"
    const val HANDOFF_REJECTED = "对方已拒绝这次授权。如果是你自己在操作，请重新获取配对码，或改输恢复码。"
    const val HANDOFF_APPROVE_NOTE = "同步钥匙会用新手机的临时公钥端到端加密后传输，服务器只转发一次密文，无法解密。如果不是你本人操作，请直接点取消。"
    const val RESET = "云端已存的对话、记忆、技能、任务摘要和密码箱会全部删除且无法恢复，然后用这台手机上的内容重新上传，并生成新的恢复码。其他已登录的手机需要输入新的恢复码。"
}

/** 输错恢复码的本机限速(契约 6.3):5 次后每次等 30 秒,10 次后等 10 分钟。只在进程内存里。 */
internal object UnlockLimiter {
    private val fails = HashMap<String, Pair<Int, Long>>()
    @Synchronized fun fail(account: String) { val n = (fails[account]?.first ?: 0) + 1; fails[account] = n to System.currentTimeMillis() }
    @Synchronized fun ok(account: String) { fails.remove(account) }
    @Synchronized fun waitMs(account: String, now: Long = System.currentTimeMillis()): Long {
        val (n, at) = fails[account] ?: return 0
        val gap = delayFor(n)
        return (at + gap - now).coerceAtLeast(0)
    }
    fun delayFor(failures: Int): Long = when { failures >= 10 -> 600_000L; failures >= 5 -> 30_000L; else -> 0L }
}

/**
 * 系统输入框的安全版本(恢复码):无建议、`IME_FLAG_NO_PERSONALIZED_LEARNING`、不参与自动填充。
 * Compose 的 TextField 设不了 imeOptions 的这个标志,用原生 EditText。
 */
@Composable
internal fun NoLearningField(value: String, onChange: (String) -> Unit, label: String, password: Boolean) {
    val current by rememberUpdatedState(onChange)
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = Modifier.padding(vertical = 4.dp).testTag("sync-recovery-input"),
        factory = { ctx ->
            android.widget.EditText(ctx).apply {
                hint = label
                isSingleLine = true
                inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: android.text.Editable?) { current(s?.toString().orEmpty()) }
                })
            }
        },
        update = { v -> if (v.text.toString() != value) v.setText(value) },
    )
}
