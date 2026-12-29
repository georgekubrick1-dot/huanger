package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.takeover.Takeover
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * 接管卡三个按钮在任务各阶段的样子和去向。纯逻辑,单测见 TakeoverCardModelTest。
 * - 等待中([Phase.Waiting]):「我来操作」接手;「已完成，交回」= 我自己做完了;「跳过」。三个都可点。
 * - 接手中([Phase.HandedOver]):App 已在主屏/网页已交给你,卡片仍是「可操作」态(不变淡)。「我来操作」显示成已按下
 *   (对勾 + 「我来操作」、不透明但不可再点);「已完成，交回」= 处理好了(Agent 读屏核实后继续);「跳过」照常可点。
 * - 已处理([Phase.Handled]):用户点过「我来操作」接手、之后交回或任务收尾,卡片作为历史留在对话里。「✓  我来操作」,三个按钮都 48% 透明、不可点。
 * - 已结束([Phase.Ended]):用户没接手就过去了(跳过、自己做完、点了停止、任务结束或被新的接管顶掉)。和已处理一样整张不可点、
 *   48% 透明,但「我来操作」不打对勾:用户没按过它,不能画成按下过(0.7.1.2 13R 回归:停止后显示「✓我来操作」)。
 * 点「我来操作」到任务真的进入接手中之间,主按钮显示加载反馈(转圈)。
 */
internal object TakeoverCardModel {
    enum class Phase { Waiting, HandedOver, Handled, Ended }
    enum class Act { TakeOver, FinishedMyself, HandBack, Skip }

    data class Spec(
        /** 主按钮显示成已按下(文字前加「✓」、48% 透明、不可点)。 */
        val primaryPressed: Boolean,
        /** 主按钮能不能点。 */
        val primaryEnabled: Boolean,
        /** 主按钮按稿子「不可点击」画成 48% 透明(只有已处理态;接手中虽不可点但不变淡)。 */
        val primaryDim: Boolean,
        val secondaryEnabled: Boolean,
        val skipEnabled: Boolean,
        /** 三个按钮各自点了做什么;不可点的为 null。 */
        val primary: Act?,
        val secondary: Act?,
        val skip: Act?,
    )

    fun phase(stage: Takeover.Stage): Phase = if (stage == Takeover.Stage.HandedOver) Phase.HandedOver else Phase.Waiting

    /**
     * 正文里那张接管卡此刻是哪一态:[live](最后一轮)正停在接管上([ExchangeStatus.NeedsTakeover] 或接管还没收尾)、
     * 且是这一轮最新的那张接管时按 [stage] 可点;其余(已交回、早先的接管)都是已处理。
     * 以前接手中它被画成已处理,上面的「已完成，交回」点了没反应(0.6.14 荣耀 X60 GT)。
     */
    fun bodyPhase(ex: Exchange, index: Int, stage: Takeover.Stage, live: Boolean, handControl: Boolean = false): Phase {
        val q = ex.interactions.getOrNull(index) ?: return Phase.Handled
        val closed = closedPhase(q)
        if (!live || q.kind != "takeover" || ex.interactions.indexOfLast { it.kind == "takeover" } != index) return closed
        // 已经交回、自己做完或跳过(回答不是「我来操作」):历史
        if (q.answer != null && q.answer != ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER) return closed
        // 前台胶囊/小窗里亲手操作中(记了「我来操作」,任务没停在接管上):交回同样可点
        if (handControl && q.answer == ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER && ex.live) return Phase.HandedOver
        if (ex.status !is ExchangeStatus.NeedsTakeover && stage == Takeover.Stage.None) return closed
        return phase(stage)
    }

    /**
     * 不再等你的接管卡画成哪种终态:用户点过「我来操作」(回答是 [ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER],
     * 或接手后交回 [ai.xianhuang.agent.task.TakeoverNotes.HAND_BACK])是 [Phase.Handled](「✓ 我来操作」);
     * 没接手就过去的(没回答 —— 停止、超时、任务结束、被顶掉;或跳过、自己做完)是 [Phase.Ended],「我来操作」不打对勾。
     */
    fun closedPhase(q: ai.xianhuang.agent.core.agent.Interaction): Phase = when (q.answer) {
        ai.xianhuang.agent.task.TakeoverNotes.TAKE_OVER, ai.xianhuang.agent.task.TakeoverNotes.HAND_BACK -> Phase.Handled
        else -> Phase.Ended
    }

    fun spec(phase: Phase): Spec = when (phase) {
        Phase.Waiting -> Spec(false, true, false, true, true, Act.TakeOver, Act.FinishedMyself, Act.Skip)
        Phase.HandedOver -> Spec(true, false, false, true, true, null, Act.HandBack, Act.Skip)
        Phase.Handled -> Spec(true, false, true, false, false, null, null, null)
        Phase.Ended -> Spec(false, false, true, false, false, null, null, null)
    }

    /**
     * 付款接管(交给用户刷指纹 / 输支付密码):「已完成，交回」写成「已付款」(0.7.0.3,用户 11-19)。点了照旧交回晃儿,
     * 晃儿读屏核对付款结果;系统在副屏上自己看到付款成功时照旧自动收尾,不用点。去向和别的接管一样。
     */
    fun paidButton(reason: String?): Boolean = reason == "payment"

    /** 主要按钮文字前的对勾和空格。 */
    val CheckRoom = 15.dp
}

/**
 * 「Agent接管卡 AgentTakeoverCard」(Figma 组件集 4545:6997):标题行(决策图标 18 + 请求标题)、可隐藏的接管说明、
 * 操作区(主要 / 次要 / 文字按钮,按需显示,主次按钮等分剩下的宽度,文字按钮固定 85:三个 105/105/85,两个 152/152,一个 311)。
 * 底板内边距左右 16、上下 17,块间隔 12;说明隐藏、标题一行时卡高 96。标题和说明字多就折行,卡片按内容长高,自己不滚动。
 * 按钮的样子和去向见 [TakeoverCardModel];[onAct] 收到点了哪个动作。
 * [scrollText] 为 true 时标题和说明在卡里自己滚(外面限了高时用),按钮行固定在下面。
 * [showPrimary] / [showSecondary] / [showSkip] 只给 fixture 画稿子的 1/2 个按钮示例用,真实任务恒为三个。按钮恒为一行,不换行。
 */
@Composable
internal fun AgentTakeoverCard(
    title: String,
    description: String?,
    phase: TakeoverCardModel.Phase,
    modifier: Modifier = Modifier,
    onAct: (TakeoverCardModel.Act) -> Unit = {},
    showPrimary: Boolean = true,
    showSecondary: Boolean = true,
    showSkip: Boolean = true,
    loading: Boolean? = null,
    scrollText: Boolean = false,
    /** 付款接管:次要按钮写「已付款」(见 [TakeoverCardModel.paidButton])。 */
    paid: Boolean = false,
) {
    val p = decisionPalette
    val spec = TakeoverCardModel.spec(phase)
    // 点了「我来操作」、还没进接手中:主按钮转圈;阶段一变(或卡片换了)就收起
    var pressed by remember(phase) { mutableStateOf(false) }
    val spinning = loading ?: (pressed && phase == TakeoverCardModel.Phase.Waiting)
    val takeOver = stringResource(R.string.takeover_card_take_over)
    Column(
        modifier.padding(top = 8.dp, bottom = 12.dp).fillMaxWidth().takeoverPanel().padding(horizontal = 16.dp, vertical = 17.dp)
            .testTag("takeover-card-${phase.name.lowercase()}"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // [scrollText]:卡片被外面限了高(悬浮大窗)时,标题和说明在卡里自己滚,底下一行按钮不跟着滚、始终看得见
        if (scrollText) Column(
            Modifier.weight(1f, fill = false).testTag(TAKEOVER_TEXT_SCROLL).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            KindRow(title, Modifier.heightIn(min = 18.dp), wrap = true)
            if (!description.isNullOrBlank()) Text(description, style = DecisionType.Option, color = p.title)
        } else {
            KindRow(title, Modifier.heightIn(min = 18.dp), wrap = true)
            if (!description.isNullOrBlank()) Text(description, style = DecisionType.Option, color = p.title)
        }
        if (showPrimary || showSecondary || showSkip) {
            val handBack = stringResource(if (paid) R.string.takeover_card_paid else R.string.takeover_card_hand_back)
            val skip = stringResource(R.string.decision_skip)
            // 按钮固定一行(组件库 11-17):跳过 85 固定宽,主次按钮等分剩下的宽,不换行
            run {
                val primaryButton: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                    DecisionButton(
                        takeOver,
                        primary = true, enabled = spec.primaryEnabled, dim = spec.primaryDim, loading = spinning, check = spec.primaryPressed,
                    ) { spec.primary?.let { pressed = true; onAct(it) } }
                }
                // 重要性从左到右递增(0.6.18.2):「跳过」在最左,「已完成，交回」居中,主按钮「我来操作」在最右
                val rest: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                    if (showSkip) DecisionTextButton(skip, enabled = spec.skipEnabled) { spec.skip?.let(onAct) }
                    if (showSecondary) DecisionButton(handBack, enabled = spec.secondaryEnabled) { spec.secondary?.let(onAct) }
                }
                Row(Modifier.fillMaxWidth().height(DecisionButtonHeight).testTag(TAKEOVER_BUTTONS_ONE_ROW), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    rest()
                    if (showPrimary) primaryButton()
                }
            }
        }
    }
}

internal const val TAKEOVER_BUTTONS_ONE_ROW = "takeover-buttons-one-row"
internal const val TAKEOVER_TEXT_SCROLL = "takeover-text-scroll"

/**
 * 暂停卡的按钮怎么排(纯逻辑,单测见 TakeoverCardModelTest):能继续时主要按钮是「继续」,为打字或拉到主屏挪过去的是
 * 「做好了，交回」(点了把 App 挪回副屏,和原来一样走 resume);不能继续时没有主要按钮。[cancel] 为 true 时次要按钮是「取消任务」。
 */
internal object PausedCardModel {
    enum class Primary { Resume, HandBack }

    fun primary(resumable: Boolean, handsBack: Boolean): Primary? = when {
        !resumable -> null
        handsBack -> Primary.HandBack
        else -> Primary.Resume
    }
}

/**
 * 暂停卡,用「Agent接管卡」的母版(底板、标题行、说明、按钮一行):标题「已暂停」/「等你处理」,说明是暂停原因;
 * 按钮是主要「继续」(或「做好了，交回」,见 [PausedCardModel])和次要「取消任务」([onCancel] 为 null 时没有)。行为和原来一样。
 */
@Composable
internal fun PausedCard(
    title: String,
    description: String?,
    primary: PausedCardModel.Primary?,
    onResume: () -> Unit,
    onCancel: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** 已经过去的暂停(点过继续/取消,或任务已不停在这里):同一张卡,按钮还在原位但都不能按。 */
    enabled: Boolean = true,
) {
    val p = decisionPalette
    Column(
        modifier.padding(top = 8.dp, bottom = 12.dp).fillMaxWidth().takeoverPanel().padding(horizontal = 16.dp, vertical = 17.dp)
            .testTag("paused-card"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        KindRow(title, Modifier.heightIn(min = 18.dp), wrap = true)
        if (!description.isNullOrBlank()) Text(description, style = DecisionType.Option, color = p.title)
        PausedButtons(primary, onResume, onCancel, enabled = enabled)
    }
}

/** 暂停卡的按钮一行(接管卡母版的主要 / 次要按钮,等分);悬浮胶囊里只用这一行。 */
@Composable
internal fun PausedButtons(primary: PausedCardModel.Primary?, onResume: () -> Unit, onCancel: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    if (primary == null && onCancel == null) return
    Row(modifier.fillMaxWidth().height(DecisionButtonHeight), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        // 主按钮在右(0.6.18.2):次要「取消任务」在左
        if (onCancel != null) DecisionButton(stringResource(R.string.action_cancel_task), enabled = enabled, onClick = onCancel)
        if (primary != null) DecisionButton(
            stringResource(if (primary == PausedCardModel.Primary.HandBack) R.string.capsule_hand_back_done else R.string.chat_continue),
            primary = true, enabled = enabled, onClick = onResume,
        )
    }
}

/**
 * 「你在操作，晃儿已暂停」那张开着的卡(见 [TakeoverPause]):主要「继续」= 交回、晃儿接着做,次要「取消任务」,两个都随时能点。
 */
@Composable
internal fun TakeoverPausedCard(onResume: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Box(modifier.testTag(TAKEOVER_PAUSED_LIVE)) {
        PausedCard(
            DecisionCardCopy.kind(stringResource(R.string.takeover_kind), stringResource(R.string.chat_paused)), stringResource(R.string.gate_user_on_page),
            PausedCardModel.Primary.Resume, onResume = onResume, onCancel = onCancel,
        )
    }
}

/** 交回之后暂停卡收起成的那一行:「你已交回，晃儿继续」。 */
@Composable
internal fun HandedBackLine(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.gate_user_handed_back),
        modifier.fillMaxWidth().padding(vertical = 6.dp).testTag(TAKEOVER_HANDED_BACK_LINE),
        style = ai.xianhuang.agent.ui.theme.HuangerType.Caption,
        color = ai.xianhuang.agent.ui.theme.HuangerTheme.colors.ink3,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/** 晃儿没发接管卡、你自己抢了屏时对话里的那一行:「你已接管<App名>，等待交回」(见 [ai.xianhuang.agent.task.TakeoverNotes.SELF_KIND])。 */
@Composable
internal fun SelfTakeoverLine(q: ai.xianhuang.agent.core.agent.Interaction, modifier: Modifier = Modifier) {
    val fallback = stringResource(R.string.takeover_self_app_fallback)
    Text(
        stringResource(R.string.takeover_self_line, q.question.trim().ifEmpty { fallback }),
        modifier.fillMaxWidth().padding(vertical = 6.dp).testTag(TAKEOVER_SELF_LINE),
        style = ai.xianhuang.agent.ui.theme.HuangerType.Caption,
        color = ai.xianhuang.agent.ui.theme.HuangerTheme.colors.ink3,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

internal const val TAKEOVER_SELF_LINE = "takeover-self-line"
internal const val TAKEOVER_PAUSED_LIVE = "takeover-paused-live"
internal const val TAKEOVER_HANDED_BACK_LINE = "takeover-handed-back-line"
