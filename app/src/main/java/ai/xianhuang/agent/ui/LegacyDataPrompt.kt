package ai.xianhuang.agent.ui

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch

/**
 * 0.6.10 升级上来时没登录、本机留着之前的记录,新账号第一次登录:问归入这个账号还是删除(需求「旧数据迁移」)。
 * 不选不消失;删除要再确认一次。
 */
@Composable
internal fun LegacyDataPrompt(app: HuangerApp) {
    val account by app.legacyPrompt.collectAsState()
    val id = account ?: return
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun done(action: ai.xianhuang.agent.core.account.AccountVault.AfterLogin) {
        app.legacyPrompt.value = null
        if (action == ai.xianhuang.agent.core.account.AccountVault.AfterLogin.Restart) app.restartForAccountData()
    }
    if (!confirmDelete) AlertDialog(
        onDismissRequest = {},
        title = { Text("本机有之前的记录") },
        text = { Text("这台手机上有登录前或其他账号留下的对话、记忆、定时任务等记录。归入这个账号后，只有登录这个账号才能看到；也可以删除。") },
        confirmButton = { TextButton({ scope.launch(kotlinx.coroutines.Dispatchers.IO) { done(ai.xianhuang.agent.account.AccountData.claim(app, id)) } }) { Text("归入这个账号") } },
        dismissButton = { TextButton({ confirmDelete = true }) { Text("删除") } },
    ) else AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("删除之前的记录？") },
        text = { Text("删除后不能恢复。") },
        confirmButton = { TextButton({ scope.launch(kotlinx.coroutines.Dispatchers.IO) { done(ai.xianhuang.agent.account.AccountData.discard(app, id)) } }) { Text("删除") } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("取消") } },
    )
}
