package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.KickPreview
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import ai.xianhuang.agent.ui.components.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 登录前预检(0.6.17 B5 后半):账号同时在线已满,这次登录会让别的手机下线。先列出那几台(机型、最近活跃),
 * 用户点「继续登录」才凭票据完成登录;「取消」不登录,那台手机照常用。
 */
@Composable
fun KickConfirmDialog(preview: KickPreview, busy: Boolean, onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text("登录后，另一台手机会下线") },
        text = {
            Column(Modifier.testTag("kick-confirm")) {
                Text(KickCopy.intro(preview))
                preview.devices.forEach { d ->
                    Text("· " + KickCopy.line(d), Modifier.padding(top = 8.dp).testTag("kick-device"))
                }
            }
        },
        confirmButton = {
            TextButton(onConfirm, enabled = !busy, modifier = Modifier.testTag("kick-confirm-ok")) {
                Text(if (busy) "请稍候…" else "继续登录")
            }
        },
        dismissButton = {
            TextButton(onCancel, enabled = !busy, modifier = Modifier.testTag("kick-confirm-cancel")) { Text("取消") }
        },
    )
}

/** 弹窗文案(纯函数,单测用)。时间按北京时间写。 */
object KickCopy {
    fun intro(p: KickPreview): String {
        val n = p.devices.size
        val limit = if (p.limit > 0) "这个账号最多同时在 ${p.limit} 台手机上登录。" else "这个账号同时登录的手机已满。"
        return limit + (if (n == 1) "继续登录会让下面这台手机下线：" else "继续登录会让下面 $n 台手机下线：")
    }

    fun line(d: KickPreview.Device, now: Long = System.currentTimeMillis()): String =
        (d.name ?: "一台未知型号的手机") + "，" + lastActive(d.lastActiveAt, now)

    fun lastActive(at: Long, now: Long = System.currentTimeMillis()): String {
        if (at <= 0) return "最近活跃时间不详"
        val gap = now - at
        if (gap in 0 until 60_000L) return "刚刚还在用"
        if (gap in 0 until 3_600_000L) return "${gap / 60_000L} 分钟前用过"
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        fun fmt(p: String, t: Long) = SimpleDateFormat(p, Locale.CHINA).apply { timeZone = tz }.format(Date(t))
        val day = fmt("yyyy-MM-dd", at)
        return when (day) {
            fmt("yyyy-MM-dd", now) -> "今天 ${fmt("HH:mm", at)} 用过"
            fmt("yyyy-MM-dd", now - 86_400_000L) -> "昨天 ${fmt("HH:mm", at)} 用过"
            else -> "${fmt("M月d日 HH:mm", at)} 用过"
        }
    }
}
