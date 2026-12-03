package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.account.E2eSync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 登录已加密的账号后要不要主动引导「输入恢复码或用旧手机授权」(0.7.0.3):
 * 云端同步开着、是会员、服务端有密钥包而这台手机没有同步钥匙([E2eSync.State.NeedsUnlock]),
 * 且这次登录还没提示过,就直接弹出解锁弹窗(里面有「输入恢复码」和「用旧手机授权」),不用自己去账号页找。
 * 点「改输恢复码」「取消」都算看过,同一个账号同一次启动不再弹;退出登录后重登会再引导一次。
 */
internal object SyncUnlockGuide {
    fun shouldPrompt(state: E2eSync.State, cloudEnabled: Boolean, member: Boolean, alreadyPrompted: Boolean): Boolean =
        !alreadyPrompted && cloudEnabled && member && state is E2eSync.State.NeedsUnlock

    private val prompted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun seen(accountId: String): Boolean = accountId in prompted
    fun markSeen(accountId: String) { prompted.add(accountId) }
    /** 退出登录:下次登录再引导。 */
    fun reset() { prompted.clear() }
}

@Composable
internal fun SyncUnlockPrompt() {
    val app = LocalContext.current.applicationContext as? HuangerApp ?: return
    val user by app.account.user.collectAsState()
    val member by app.account.syncPerk.collectAsState()
    val enabled by app.recordCloud.enabledFlow.collectAsState()
    val e2eState by app.e2eSync.state.collectAsState()
    var show by remember { mutableStateOf(false) }
    val accountId = user?.accountId

    // 云端开关、会员资格、密钥包状态都要和服务端对一次才准(刚登录时本机还不知道):对完再决定弹不弹
    LaunchedEffect(accountId) {
        if (accountId == null) { SyncUnlockGuide.reset(); show = false; return@LaunchedEffect }
        runCatching { app.recordCloud.reconcileSetting() }
        app.account.refreshPoints()
        if (app.recordCloud.enabledFlow.value && app.account.syncPerk.value) {
            runCatching { withContext(Dispatchers.IO) { app.e2eSync.refresh(accountId) } }
        }
    }
    LaunchedEffect(accountId, e2eState, enabled, member) {
        if (accountId == null) return@LaunchedEffect
        if (SyncUnlockGuide.shouldPrompt(e2eState, enabled, member, SyncUnlockGuide.seen(accountId))) {
            SyncUnlockGuide.markSeen(accountId)
            show = true
        }
    }
    if (show) SyncKeyDialogs(onDismiss = { show = false }, mode = SyncKeyMode.Unlock)
}
