package ai.xianhuang.agent.ui

import ai.xianhuang.agent.about.ApkDownloadState
import ai.xianhuang.agent.account.PayChannel
import ai.xianhuang.agent.about.DownloadPhase
import ai.xianhuang.agent.about.ReleaseInfo
import ai.xianhuang.agent.about.ReleaseSheet
import ai.xianhuang.agent.realtime.RealtimeEvent
import ai.xianhuang.agent.realtime.ReleaseNotifier
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier

/**
 * 只在 debug 包里有:版本更新浮层的固定数据页 + 新版本通知的测试替身(0.6.17 截图验收用,不连后端、不下载)。
 *
 *   adb shell am start -n xianhuang.mobile/ai.xianhuang.agent.ui.ReleaseSheetFixtureActivity \
 *     --ez dark false --ez force false --es phase update|checking|downloading|ready|failed|uptodate --ez notifyOff false --ez motion false
 *   发一条测试通知(走真实的 ReleaseNotifier:高重要程度频道,有权限时横幅弹出;点它拉起浮层):
 *   adb shell am start -n xianhuang.mobile/ai.xianhuang.agent.ui.ReleaseSheetFixtureActivity --ez notify true --ez force false
 *   对比用:画 App 现有的收银台浮层(会员开通),和版本浮层并排看风格:--es compare pay --ez dark false
 */
class ReleaseSheetFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        val force = i.getBooleanExtra("force", false)
        if (i.getBooleanExtra("notify", false)) {
            val ok = ReleaseNotifier(this).show(RealtimeEvent.AppRelease("0.6.17", 98, NOTES, force))
            Log.i("ReleaseFixture", "test release notification shown=$ok")
            finish()
            return
        }
        val dark = i.getBooleanExtra("dark", false)
        if (i.getStringExtra("compare") == "pay") {
            setContent {
                HuangerTheme(dark = dark, reduceMotion = true) {
                    Box(Modifier.fillMaxSize().background(HuangerTheme.colors.bg)) {
                        MemberPaySheet(PAY_ITEM, listOf(PayChannel.Wechat, PayChannel.Alipay), wechatInstalled = true, channel = PayChannel.Wechat,
                            paying = false, outcome = null, onChannel = {}, onPay = {}, onRetry = {}, onDismiss = {})
                    }
                }
            }
            return
        }
        val phase = i.getStringExtra("phase") ?: "update"
        val release = ReleaseInfo("0.6.17", "0.6.17", NOTES, "2026-11-15", "https://xianhuang.fun/huanger", "https://example.invalid/xianhuang-0.6.17.apk",
            apkSize = 181_000_000L)
        val action = when (phase) {
            "checking" -> ReleaseSheet.Action.Checking
            "uptodate" -> ReleaseSheet.Action.UpToDate
            else -> ReleaseSheet.Action.Update(release)
        }
        val state = when (phase) {
            "downloading" -> ApkDownloadState(DownloadPhase.Downloading, 62, 100)
            "ready" -> ApkDownloadState(DownloadPhase.Ready, 100, 100)
            "failed" -> ApkDownloadState(DownloadPhase.Failed)
            else -> ApkDownloadState()
        }
        val download = ApkDownload(state, false, null, {}, {}, {})
        setContent {
            HuangerTheme(dark = dark, reduceMotion = !i.getBooleanExtra("motion", false)) {
                Box(Modifier.fillMaxSize().background(HuangerTheme.colors.bg)) {
                    ReleaseUpdateSheet(
                        ReleaseSheet.Resolved(if (phase == "uptodate") "0.6.16.1" else "0.6.17", NOTES, "2026-11-15", force && phase != "uptodate", action),
                        "0.6.16.1", onDismiss = {}, download = download,
                        notificationsOff = i.getBooleanExtra("notifyOff", false),
                    )
                }
            }
        }
    }

    companion object {
        internal val PAY_ITEM = CheckoutItem(
            key = "member-1", title = "开通轻享会员", priceYuan = 9.9, line = "9.9 元 / 月，每月到账 3,000 点。",
            rules = "到期后不自动续费。点数在会员有效期内可用。", doneTitle = "轻享会员已开通", doneLine = "",
            pendingTitle = "支付成功，正在开通", pendingLine = "",
        )
        val NOTES = """
            ## 新功能
            - 新版本推送改用系统横幅通知，后台也能第一时间看到
            - 晃儿通知里点「闲晃有新版本」直接打开更新浮层
            - 按住说话：品牌渐变流光 + 声波
            ## 体验优化
            - 底栏收起动效更顺滑，不再一节一节
            - 安排页通知跳转更准
            ## 修复
            - 修复部分机型下载进度不刷新的问题
        """.trimIndent()
    }
}
