package ai.xianhuang.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.theme.HuangerTheme

/**
 * 运行过程页底部「已上报问题」:标题一行;会话 ID 等宽小字、整段可选,按 [evenIdLines] 均匀折行不留孤尾;
 * 「复制」在右侧垂直居中;说明文字次要色另起一行。深浅色都用主题色。
 */
@Composable
internal fun ReportedProblemBlock(id: String, onCopy: () -> Unit) {
    val c = HuangerTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("devreport-reported"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.devreport_reported), color = c.ink, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
        Row(
            Modifier.fillMaxWidth().background(c.fill, RoundedCornerShape(10.dp)).padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.devreport_conversation_id_label), color = c.ink3, fontSize = 12.sp, lineHeight = 16.sp)
                SelectionContainer {
                    Text(
                        evenIdLines(id), Modifier.testTag("devreport-conversation-id"), color = c.ink2,
                        fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, softWrap = false,
                    )
                }
            }
            TextButton(onClick = onCopy, modifier = Modifier.testTag("devreport-copy-id")) {
                Text(stringResource(R.string.devreport_copy), color = c.accent)
            }
        }
        Text(stringResource(R.string.devreport_notify_hint), color = c.ink3, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

/**
 * 把会话 ID 折成至多 [maxPerLine] 字一行、行数最少、各行长度尽量相等(相差不超过 1):
 * 36 位 UUID 按 24 字上限折成 18+18,不会剩下「2d」孤零零一行。显示用换行,复制仍用原 ID。
 */
internal fun evenIdLines(id: String, maxPerLine: Int = 24): String {
    if (id.length <= maxPerLine) return id
    val lines = (id.length + maxPerLine - 1) / maxPerLine
    val base = id.length / lines
    val extra = id.length % lines
    val out = StringBuilder()
    var at = 0
    for (i in 0 until lines) {
        val len = base + if (i < extra) 1 else 0
        if (i > 0) out.append('\n')
        out.append(id, at, at + len)
        at += len
    }
    return out.toString()
}
