package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * 只在 debug 包里有:顶栏晃儿形象([HuangerFace])的样张。左列浅色、右列深色,每行一种 [HuangerMood] 并排放,
 * 每个都在对话页同一张 [HomeBackground] 上,按顶栏实际尺寸(52×32)和放大 2.5 倍各画一个。
 *
 *   adb shell am start -n xianhuang.mobile/ai.xianhuang.agent.ui.HuangerFaceFixtureActivity [--ez reduce true] [--es cycle true]
 *   - reduce:true 按系统「移除动画」画(只有静态形象)。
 *   - cycle:true 时下面多一个大号的,按顺序每 2.4 秒换一个状态,看切换时的过渡(录屏用)。
 */
class HuangerFaceFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val reduce = intent.getBooleanExtra("reduce", false)
        val cycle = intent.getStringExtra("cycle") == "true" || intent.getBooleanExtra("cycle", false)
        val only = intent.getStringExtra("mood")?.let { n -> HuangerMood.entries.firstOrNull { it.name.equals(n, true) } }
        setContent {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f)) {
                    for (dark in listOf(false, true)) {
                        HuangerTheme(dark = dark, reduceMotion = reduce) {
                            HomeBackground(Modifier.weight(1f).fillMaxSize()) {
                                Column(Modifier.statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp).testTag("faces-${if (dark) "dark" else "light"}"),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(if (dark) "深色" else "浅色", fontSize = 11.sp, color = ChatPalette.current.ink)
                                    if (cycle) Cycling(dark, reduce, only)
                                    else for (m in HuangerMood.entries) Sample(m, dark, reduce)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Sample(m: HuangerMood, dark: Boolean, reduce: Boolean) {
        Row(Modifier.fillMaxWidth().height(62.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(54.dp)) {
                Text(LABELS.getValue(m), fontSize = 10.sp, color = ChatPalette.current.ink, maxLines = 1)
                Spacer(Modifier.height(2.dp))
                HuangerFace(m, dark, reduce)
            }
            HuangerFace(m, dark, reduce, size = 92.dp)
        }
    }

    /** 一个大号的按顺序换状态:看切换时轮廓不动、五官淡入淡出,完成/出错/停止的一次性动画。 */
    @Composable
    private fun Cycling(dark: Boolean, reduce: Boolean, only: HuangerMood?) {
        var i by remember { mutableStateOf(0) }
        LaunchedEffect(only) { if (only == null) while (true) { delay(2400); i = (i + 1) % HuangerMood.entries.size } }
        val m = only ?: HuangerMood.entries[i]
        Spacer(Modifier.height(40.dp))
        Text(LABELS.getValue(m), fontSize = 16.sp, color = ChatPalette.current.ink, modifier = Modifier.testTag("cycle-label"))
        Spacer(Modifier.height(12.dp))
        HuangerFace(m, dark, reduce, size = 160.dp)
        Spacer(Modifier.height(24.dp))
        Column(Modifier.background(androidx.compose.ui.graphics.Color.Transparent)) { HuangerFace(m, dark, reduce) }
    }

    companion object {
        internal val LABELS = mapOf(
            HuangerMood.Idle to "空闲待命", HuangerMood.Listening to "听你说", HuangerMood.Thinking to "思考中",
            HuangerMood.Speaking to "输出回答", HuangerMood.Operating to "操作手机", HuangerMood.Asking to "等你决定",
            HuangerMood.Done to "完成", HuangerMood.Failed to "出错", HuangerMood.Stopped to "已停止", HuangerMood.Offline to "无网络",
        )
    }
}
