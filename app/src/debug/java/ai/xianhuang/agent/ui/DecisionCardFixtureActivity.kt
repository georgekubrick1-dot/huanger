package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * 只在 debug 包里有:按 Figma「02 · Components」的原文画决策卡 / Agent接管卡,给真机截图和设计稿逐像素对比用。
 * 不接任务、不发回答(点按钮都只在这个页面里生效)。
 *
 * 决策卡(组件集 4448:1540,18 个母版):
 *   adb shell am start -n xianhuang.mobile/ai.xianhuang.agent.ui.DecisionCardFixtureActivity \
 *     --es card decision --es type single|multi|note --es state empty|picked|free --ei buttons 3 --ez dark false
 *   - state:empty 未选择;picked 已选择(单选选第 1 个,多选选第 1、2 个,稿子同);free 自由回答(「其他」里填稿子那句)。
 *   - buttons:1 只有「提交决定」,2 加「稍后」,3 再加「跳过」。pages:>1 时出「1 / N · 下一页」(默认 3,同稿)。
 *   - task:标题「决策卡·」后的任务名(默认 [TASK]);传空串看回退「决策卡·请你选择」,传长串看单行省略。
 * 接管卡(组件集 4545:6997):
 *   ... --es card takeover --es phase waiting|handed|handled --ei buttons 3 --ez desc true --ez payment false --ez dark false
 *   - phase:waiting 等待中(稿「可操作」);handed 接手中;handled 已处理(稿「已处理」)。
 *   - buttons:1/2/3(稿子状态示例);desc:false 隐藏说明(卡高 96);payment:true 按付款原因拼说明(标题、商品、金额、地址)。
 *   - loading:true 时主按钮显示加载反馈。
 *   - reason:标题「决策卡·」后的原因,盖过 payment 的原因;都没有时回退「决策卡·请你处理」。
 * 已收起的决策卡(对话流里答过 / 作废的那张,三种样式之二、之三):
 *   ... --es card closed --es closed chosen|voided|superseded|ended --ez dark false
 *   - chosen 已决定(显示所选);voided 已作废;superseded 已更新;ended 旧记录 state 为空、所在轮已结束仍没作答(按作废画)。
 * 决策卡「暂停」(0.7.1.2)截图:
 *   ... --es card paused --ez dark false   暂停后留在对话里的断点续跑卡(停在第 7 步、等你回答的那一问,「从断点继续」)
 *   ... --es card reask --ez dark false    点了「从断点继续」后:断点卡只读(选了继续),同一问重新出一张可答的决策卡
 *   暂停前用 card=decision --ei buttons 2(「提交决定」+「暂停」)。
 * 语音停止按钮:决策卡参数后加 --ez voice true(假语音来源),再点「其他」里的话筒;--ez motion true 打开呼吸动效。
 * 通用:dark 深色;blur:false 时按安卓 12 以下的画法(不模糊)。卡片宽 343dp,离屏幕顶 [TOP]+8 dp,左右居中;
 * 卡片后面是对话页同一张 [HomeBackground](05 验收的暖光窗影),和真实对话页一样。
 */
class DecisionCardFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        val dark = i.getBooleanExtra("dark", false)
        val blur = i.getBooleanExtra("blur", ai.xianhuang.agent.ui.components.GlassBlurSupported)
        val buttons = i.getIntExtra("buttons", 3).coerceIn(0, 3)
        // voice=true:换成假的语音来源(不录音、不要登录),点话筒就开转写浮层并一直「在听」,给停止按钮截图用
        val voiceHost = if (i.getBooleanExtra("voice", false)) CardVoiceHost(FixtureVoice, micGranted = { true }) else null
        setContent {
            HuangerTheme(dark = dark, reduceMotion = !i.getBooleanExtra("motion", false)) {
                // 0.7.2.0 副屏交付款验证:放大的副屏(这里用深色底代替副屏画面)上盖提示条和「完成 / 取消」
                if (i.getStringExtra("card") == "payonpip") {
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF1C1C1E)).testTag("decision-fixture")) {
                        PayOnPipBar(onDone = {}, onCancel = {})
                    }
                    return@HuangerTheme
                }
                CompositionLocalProvider(LocalDecisionBlur provides blur, LocalCardVoice provides voiceHost) { HomeBackground {
                    Box(Modifier.align(Alignment.TopCenter).padding(top = TOP.dp).width(343.dp).testTag("decision-fixture")) {
                        if (i.getStringExtra("card") == "pay") Pay(i.getStringExtra("method") ?: "免密支付", i.getBooleanExtra("repeat", false))
                        else if (i.getStringExtra("card") == "paused") Paused()
                        else if (i.getStringExtra("card") == "reask") Reask()
                        else if (i.getStringExtra("card") == "closed") Closed(i.getStringExtra("closed"))
                        else if (i.getStringExtra("card") == "takeover") Takeover(i.getStringExtra("phase"), buttons,
                            i.getBooleanExtra("desc", true), i.getBooleanExtra("payment", false),
                            if (i.hasExtra("loading")) i.getBooleanExtra("loading", false) else null, i.getStringExtra("reason"))
                        else Decision(i.getStringExtra("type"), i.getStringExtra("state"), buttons, i.getIntExtra("pages", 3).coerceAtLeast(1),
                            legacyPicked = i.getIntExtra("picked", -2), task = if (i.hasExtra("task")) i.getStringExtra("task") else TASK)
                    }
                } }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Decision(type: String?, state: String?, buttons: Int, pages: Int, legacyPicked: Int, task: String? = TASK) {
        val head = DecisionCardCopy.kind(androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.decision_kind),
            task, androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.decision_choose))
        val kind = when (type) { "multi" -> DecisionKind.Multi; "note" -> DecisionKind.NoteOnly; else -> DecisionKind.Single }
        val options = if (kind == DecisionKind.NoteOnly) emptyList() else OPTIONS
        // 旧参数 picked(rb5 的六张图)仍认:-1 未选,0 选第一个
        val st = if (legacyPicked > -2) (if (legacyPicked >= 0) "picked" else "empty") else state
        val picks = when {
            st != "picked" || options.isEmpty() -> emptySet()
            kind == DecisionKind.Multi -> setOf(0, 1)
            else -> setOf(0)
        }
        val other = if (st == "free") FREE else ""
        DecisionCard(
            List(pages) {
                DecisionItem(head, QUESTION, options, onPick = {}, onFree = {}, type = kind,
                    onSkip = if (buttons >= 3) ({}) else null, onPause = if (buttons >= 2) ({}) else null)
            },
            states = List(pages) { DecisionCardState(picks, other, "", false) },
        )
    }

    /** 付款卡(0.7.2.0):免密 / 先用后付等直接扣款前弹的那张;repeat=true 是「这次已付过一笔」的再付卡。 */
    @androidx.compose.runtime.Composable
    private fun Pay(method: String, repeat: Boolean) {
        val card = ai.xianhuang.agent.core.action.PayCard(merchant = "茶百道(望京SOHO店)", items = listOf(PAY_ITEM), amount = PAY_AMOUNT,
            method = method, paidBefore = if (repeat) "¥18.00" else null)
        PayCardDecision(card, "美团", listOf(androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.pay_card_confirm),
            androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.pay_card_deny)), PAY_TASK, onPick = {}, onPause = {})
    }

    @androidx.compose.runtime.Composable
    private fun Paused() {
        RecoveryActions("fixture-run", recover = {}, taskName = TASK, paused = PausedCheckpoint(PAUSED_STEP, QUESTION))
    }

    @androidx.compose.runtime.Composable
    private fun Reask() {
        androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            RecoveryDecided(0, TASK, pausedDetail(PausedCheckpoint(PAUSED_STEP, QUESTION)))
            Decision("single", "empty", buttons = 2, pages = 1, legacyPicked = -2)
        }
    }

    @androidx.compose.runtime.Composable
    private fun Closed(closed: String?) {
        val (state, answer) = when (closed) {
            "chosen" -> "chosen" to OPTIONS[1].substringBefore('\n')
            "voided" -> "voided" to null
            "superseded" -> "superseded" to null
            else -> null to null
        }
        DecidedCard(
            ai.xianhuang.agent.core.agent.Interaction("ask", QUESTION, OPTIONS, answer, cardId = "c1", state = state),
            "rb4 评测",
        )
    }

    @androidx.compose.runtime.Composable
    private fun Takeover(phase: String?, buttons: Int, desc: Boolean, payment: Boolean, loading: Boolean?, reason: String? = null) {
        val ph = when (phase) { "handed" -> TakeoverCardModel.Phase.HandedOver; "handled" -> TakeoverCardModel.Phase.Handled; else -> TakeoverCardModel.Phase.Waiting }
        val title = if (payment) androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.takeover_title_reason,
            androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.takeover_reason_payment))
        else androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.takeover_card_title)
        // 付款:和对话页同一种拼法(说明 + 商品/金额/地址 + 付款提示)
        val body = if (!payment) TAKEOVER_TEXT else listOfNotNull(
            PAY_TEXT, StatusCopy.paymentLines(PAY_ITEM, PAY_AMOUNT, PAY_ADDRESS), StatusCopy.paymentNote("payment"),
        ).joinToString("\n")
        // 和对话页一样:「决策卡·」后写具体原因(付款等),没有原因回退「请你处理」
        val head = DecisionCardCopy.kind(androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.decision_kind),
            reason ?: title.takeIf { payment }, androidx.compose.ui.res.stringResource(ai.xianhuang.agent.R.string.takeover_card_title))
        AgentTakeoverCard(head, body.takeIf { desc }, ph,
            showPrimary = buttons >= 1, showSecondary = buttons >= 2, showSkip = buttons >= 3, loading = loading)
    }

    companion object {
        /** 卡片外边距(上 8dp)以上的距离:卡片本身离内容区顶 120dp,和稿子里卡片离屏幕顶一样。 */
        const val TOP = 112
        const val PAUSED_STEP = 7
        const val TASK = "订明晚杭州的酒店"
        const val KIND = "决策卡·$TASK"
        const val QUESTION = "rb4 评测的线上模型费用要继续花吗？"
        const val FREE = "先暂停，等我确认预算后再跑。"
        val OPTIONS = listOf(
            "先暂停\n暂停 Harness；先复跑通勤和日历题，准备好再继续。",
            "同意花费，继续跑\nrb4 照常跑完，复跑排在它后面。",
            "取消 rb4\n这一轮不做，只保留摘要评测。",
        )
        const val TAKEOVER_TEXT = "美团首页弹出了拼图人机验证（「请拖动下方滑块完成拼图」），这个我做不了。麻烦您在屏幕上把滑块拖到缺口位置完成验证，验证通过后告诉我，我继续去茶百道下单。"
        const val PAY_TEXT = "茶百道的订单已经提交，停在美团收银台，请你输入支付密码完成付款。"
        const val PAY_ITEM = "杨枝甘露 ×2"
        /** 付款卡 fixture 的任务名:和商户(茶百道)、商品(杨枝甘露 ×2)是同一件事。 */
        const val PAY_TASK = "点两杯杨枝甘露"
        const val PAY_AMOUNT = "¥36.00"
        const val PAY_ADDRESS = "望京 SOHO T3 12 层"
    }

    /** 假语音来源:会话一直开着、不出字,只为让浮层停在「在听」。 */
    private object FixtureVoice : ai.xianhuang.agent.voice.VoiceSource {
        override fun spec() = ai.xianhuang.agent.voice.SpeechEngineSpec.System(onDevice = true)
        override fun start(language: String?) = object : ai.xianhuang.agent.voice.SpeechSession {
            override val events: kotlinx.coroutines.flow.Flow<ai.xianhuang.agent.voice.SpeechEvent> = kotlinx.coroutines.flow.flow { kotlinx.coroutines.awaitCancellation() }
            override val live = true
            override fun release() {}
            override fun cancel() {}
        }
    }
}
