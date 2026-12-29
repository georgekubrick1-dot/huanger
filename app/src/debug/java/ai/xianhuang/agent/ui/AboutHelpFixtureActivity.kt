package ai.xianhuang.agent.ui

import ai.xianhuang.agent.about.UpdateState
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 只在 debug 包里有:关于页 / 帮助与支持页 / 浮层叠浮层,不用登录,给真机截图用。
 *   adb shell am start -n xianhuang.mobile.dev/ai.xianhuang.agent.ui.AboutHelpFixtureActivity --es page about|help|single|stack --ez dark false
 *   - stack:先开一个底部面板,再在上面开一个对话框(浮层叠浮层);--ez shared false 改用 material3 原件(0.6.17 的做法,蒙层叠两层)对比。
 */
@OptIn(ExperimentalMaterial3Api::class)
class AboutHelpFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val i = intent
        val dark = i.getBooleanExtra("dark", false)
        val page = i.getStringExtra("page") ?: "help"
        val shared = i.getBooleanExtra("shared", true)
        setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                when (page) {
                    "about" -> AboutScreen(
                        versionName = "0.6.18", build = "fixture", beta = false, update = UpdateState(), issueUrl = "",
                        onCheck = {}, onOpenUrl = {}, onBack = {}, onOpenHelp = {},
                    )
                    "single" -> {
                        HelpScreen(versionName = "0.6.18", onOpenUrl = {}, onBack = {})
                        ai.xianhuang.agent.ui.components.ModalBottomSheet(onDismissRequest = {}) { SheetBody() }
                    }
                    "stack" -> {
                        HelpScreen(versionName = "0.6.18", onOpenUrl = {}, onBack = {})
                        if (shared) {
                            ai.xianhuang.agent.ui.components.ModalBottomSheet(onDismissRequest = {}) { SheetBody() }
                            ai.xianhuang.agent.ui.components.AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text(TITLE) }, text = { Text(BODY) })
                        } else {
                            androidx.compose.material3.ModalBottomSheet(onDismissRequest = {}) { SheetBody() }
                            androidx.compose.material3.AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text(TITLE) }, text = { Text(BODY) })
                        }
                    }
                    else -> HelpScreen(versionName = "0.6.18", onOpenUrl = {}, onBack = {})
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun SheetBody() {
        Column(Modifier.fillMaxWidth().padding(24.dp).height(220.dp)) { Text("反馈问题") }
    }

    private companion object {
        const val TITLE = "给闲晃写反馈"
        const val BODY = "第二层浮层:蒙层应与只开一层时一样深。"
    }
}
