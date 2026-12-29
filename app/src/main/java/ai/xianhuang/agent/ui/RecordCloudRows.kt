package ai.xianhuang.agent.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.account.RecordCloud
import ai.xianhuang.agent.ui.components.ButtonKind
import ai.xianhuang.agent.ui.components.ButtonSize
import ai.xianhuang.agent.ui.components.HuangerButton
import ai.xianhuang.agent.ui.components.ListRow
import android.widget.Toast
import kotlinx.coroutines.launch

/**
 * 设置里的云端同步:开关(会话上传的两条路之一,另一条是运行过程页单次上传给开发者)、开关正下方的「立即同步」和删除云端副本。
 * 「立即同步」只在开关开着且是会员时可点;用户点了立刻显示「同步中」直到出结果;后台同步经 [SteadyBusy] 去抖
 * (短于 0.6 秒的不显示,显示了至少 1.5 秒),副标题固定不变,行高不随状态跳。完成后状态文字换成「最近同步：…」。
 */
@Composable
internal fun RecordCloudRows() {
    val app = LocalContext.current.applicationContext as HuangerApp
    val cloud = app.recordCloud
    val user by app.account.user.collectAsState()
    val status by cloud.status.collectAsState()
    val member by app.account.syncPerk.collectAsState()
    var memberNote by remember { mutableStateOf(false) }
    LaunchedEffect(user?.accountId) { if (user != null) app.account.refreshPoints() }
    val enabled by cloud.enabledFlow.collectAsState()
    // 打开这一页就和服务端对一次开关:另一台设备刚改过也能马上看到
    LaunchedEffect(user?.accountId) { if (user != null) runCatching { cloud.reconcileSetting() } }
    var confirm by remember(user?.accountId) { mutableStateOf(false) }
    var deleteConfirm by remember(user?.accountId) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val ask = { if (member) confirm = true else memberNote = true }
    val e2e by app.e2eSync.state.collectAsState()
    var keyDialog by remember { mutableStateOf<SyncKeyMode?>(null) }
    // 开着同步、是会员:账号还没建密钥包就请用户开通(设二次验证密码、保存恢复码);别的设备建过而本机没有 K 就请用户输入恢复码
    LaunchedEffect(user?.accountId, enabled, member) {
        if (user != null && enabled && member) runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.e2eSync.refresh(user!!.accountId) } }
    }
    // 状态单独一行(超长省略),固定说明放下面:以前「状态\n说明」拼在一起,状态长短不同换行数就变,下面整页跟着跳
    ListRow(null, "云端同步", if (member || enabled) status else RecordCloudCopy.MEMBER, first = true,
        detail = if (member || enabled) RecordCloudCopy.SUBTITLE else null,
        subtitleMaxLines = if (member || enabled) 1 else Int.MAX_VALUE,
        onClick = if (user == null) null else ({
            if (enabled) cloud.setEnabled(false) else ask()
        })) { Switch(enabled, onCheckedChange = if (user == null) null else ({ on ->
            if (on) ask() else cloud.setEnabled(false)
        })) }
    if (user != null && enabled && member) {
        RecordCloudCopy.keyRow(e2e)?.let { (title, sub, mode) ->
            ListRow(null, title, sub, onClick = { keyDialog = mode })
        }
    }
    keyDialog?.let { m -> SyncKeyDialogs(onDismiss = { keyDialog = null }, mode = m) }
    val syncing by cloud.syncing.collectAsState()
    val context = LocalContext.current
    // 用户自己点的立刻显示「同步中」直到结果出来;后台一阵一阵的短同步经 SteadyBusy 去抖,不再来回闪
    var manual by remember { mutableStateOf(false) }
    val showSyncing = manual || rememberSteadyBusy(syncing)
    val canSync = user != null && enabled && member && !syncing && !manual
    // 副标题固定一段文字:以前同步中换成一行「正在同步…」,行高一变下面整页跟着跳
    ListRow(null, "立即同步", RecordCloudCopy.SYNC_NOW_SUB) {
        HuangerButton(if (showSyncing) "同步中" else "立即同步", onClick = {
            manual = true
            scope.launch {
                val message = try {
                    when (val r = cloud.syncNow()) {
                        RecordCloud.SyncNowResult.UpToDate -> "已是最新"
                        is RecordCloud.SyncNowResult.Synced -> "已同步 ${r.count} 个对话"
                        is RecordCloud.SyncNowResult.Partial -> "${r.failed} 个对话同步未完成，稍后自动重试"
                        is RecordCloud.SyncNowResult.Unavailable -> r.message
                    }
                } finally { manual = false }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }, modifier = Modifier.widthIn(min = 88.dp).testTag("record-cloud-sync-now"),
            kind = ButtonKind.Secondary, size = ButtonSize.Small, enabled = canSync)
    }
    if (memberNote) AlertDialog(onDismissRequest = { memberNote = false }, title = { Text("高级会员功能") },
        text = { Text("云端同步是高级会员权益：开启后对话（最近 30 天）、记忆、个人技能、任务摘要、「以后都允许」和密码箱端到端加密同步，登录同一账号的另一台手机也能用。高级会员 99.9 元/月，目前由闲晃运营开通，请联系客服。") },
        confirmButton = { TextButton(onClick = { memberNote = false }) { Text("知道了") } })
    RecordCloudDeleteRow(signedIn = user != null, busy = busy, status = result, onClick = { deleteConfirm = true })
    if (deleteConfirm) AlertDialog(onDismissRequest = { deleteConfirm = false }, title = { Text("删除全部云端副本？") },
        text = { Text("仅删除本账号的云端同步副本，本机数据保留。其他设备若继续开着同步，可能再次上传。删除不能撤销。") },
        confirmButton = { TextButton(onClick = {
            deleteConfirm = false; busy = true; result = RecordCloudDeleteCopy.STARTING
            scope.launch {
                try { result = RecordCloudDeleteCopy.done(cloud.deleteRemote("backups") { done, total -> result = RecordCloudDeleteCopy.progress(done, total) }) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { result = RecordCloudDeleteCopy.failed(e.message) }
                finally { busy = false }
            }
        }) { Text("确认删除") } }, dismissButton = { TextButton(onClick = { deleteConfirm = false }) { Text("取消") } })
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("开启云端同步？") },
        text = {
            Text(RecordCloudCopy.CONSENT)
        },
        confirmButton = { TextButton(onClick = {
            cloud.setEnabled(true)
            confirm = false
            if (app.e2eSync.state.value == ai.xianhuang.agent.account.E2eSync.State.NeedsSetup) keyDialog = SyncKeyMode.Setup
        }) { Text("同意并开启") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
}

/** 「云端同步」开关的文案(ADR 0048)。 */
internal object RecordCloudCopy {
    const val SUBTITLE = "同步对话、记忆、技能、任务摘要和密码箱。端到端加密，服务器和开发者都无法解密；恢复码丢了又没有旧手机，云端数据无法恢复。"
    const val MEMBER = "高级会员功能：对话、记忆、技能和密码箱端到端加密同步，换手机也能接着用"
    /** 「立即同步」行的副标题;同步中也不换(换成一行「正在同步…」会让行高变化、整页下面的内容跟着跳)。 */
    const val SYNC_NOW_SUB = "对话停止或 30 秒无新变化时自动同步，也可现在同步一次"
    const val CONSENT = "开启后，本机属于当前账号的对话及工作记录（正文、应用提示词、工具调用和画面）、记忆、个人技能、跨对话任务摘要、「以后都允许」和密码箱，会在手机上加密后再上传，服务器和开发者都无法解密。开通时先设 6 位二次验证密码（只在这台手机上用，也是密码箱的二次验证密码），再保存一串 24 位恢复码；换手机或重装时输入恢复码才能解开。恢复码丢了又没有已登录的旧手机，云端内容无法恢复，我们也帮不了。只同步最近 30 天动过的对话，云端超过 30 天没更新的对话副本自动删除；记忆、技能、任务摘要和密码箱不过期。关闭后停止后续上传，现有副本不会自动删除。单个对话上限 64 MiB，账号空间 512 MiB；空间满了会自动替换最早的对话备份。晃儿办事时发给模型的内容不在端到端加密的范围内。"
}

/**
 * 「云端同步」下面那一行钥匙入口:还没开通 → 开通;本机没有钥匙 → 输入恢复码;已开通 → 重新生成恢复码。
 * 返回 (标题, 副标题, 点了打开的流程);状态未知或后端没上为 null。
 */
internal fun RecordCloudCopy.keyRow(state: ai.xianhuang.agent.account.E2eSync.State): Triple<String, String, SyncKeyMode>? = when (state) {
    is ai.xianhuang.agent.account.E2eSync.State.Ready -> Triple("重新生成恢复码", "已开通端到端加密。恢复码找不到了可以换一串，旧的随即作废", SyncKeyMode.Rotate)
    ai.xianhuang.agent.account.E2eSync.State.NeedsSetup -> Triple("开通端到端加密", "设二次验证密码、保存恢复码后才会加密上传", SyncKeyMode.Setup)
    is ai.xianhuang.agent.account.E2eSync.State.NeedsUnlock -> Triple("输入恢复码", "这个账号的云端同步已加密，输入恢复码或用旧手机授权后才会同步", SyncKeyMode.Unlock)
    else -> null
}

/** 删除云端副本这一行的文案:进行中、完成、失败都显示在这一行的副标题位置。 */
internal object RecordCloudDeleteCopy {
    const val TITLE = "删除本账号云端副本"
    const val SUBTITLE = "关闭云端同步并删除云端副本，不删除本机对话。"
    const val SIGNED_OUT = "登录后可开启云端同步；未登录仍可导出文件。"
    const val STARTING = "正在删除…"
    fun progress(done: Int, total: Int) = "正在删除 $done/$total"
    fun done(count: Int) = "已删除 $count 份云端记录"
    fun failed(message: String?) = "删除未完成：${message.orEmpty()}"
}

/**
 * 「删除本账号云端副本」一行。删除进度和结果放在这一行的副标题位置(同「立即同步」的「正在同步…」),
 * 跟着行的内边距走、和副标题左对齐;以前是卡片里一个裸 [Text],没有行的左右内边距,贴着卡片边、被圆角裁掉。
 * 未登录的提示放在说明下面一行小字([ListRow] 的 detail)。删除中整行不可点。
 */
@Composable
internal fun RecordCloudDeleteRow(signedIn: Boolean, busy: Boolean, status: String?, onClick: () -> Unit) {
    Box(Modifier.testTag("record-cloud-delete")) {
        ListRow(
            null, RecordCloudDeleteCopy.TITLE, status ?: RecordCloudDeleteCopy.SUBTITLE,
            detail = if (signedIn) null else RecordCloudDeleteCopy.SIGNED_OUT,
            onClick = if (!signedIn || busy) null else onClick,
        )
    }
}
