package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.inquiry.Inquiry
import ai.xianhuang.agent.core.inquiry.InquiryAction
import ai.xianhuang.agent.ui.theme.HuangerIcons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource

/**
 * 询问卡里「跳到 App 里某一页」的去处(target 见 [InquiryAction.TARGETS]);由主界面提供,没提供时只回话不跳。
 */
val LocalInquiryNavigator = compositionLocalOf<(String) -> Unit> { {} }

/** 询问卡按钮点下去做什么(纯逻辑,便于测试):先跳页(有的话),再把回话交给等着的任务(有的话)。 */
internal object InquiryPress {
    data class Effect(val navigate: String?, val reply: String?)

    fun of(action: InquiryAction): Effect = Effect(
        navigate = action.target.takeIf { action.kind == InquiryAction.NAVIGATE },
        reply = action.answer,
    )
}

/**
 * 「询问卡」(0.7.2.7):外观就是决策卡([DecisionCard]),卡头写「询问」,一点即生效——每个按钮的字和动作都来自 [inquiry]
 * (第一个是主按钮,画在最右),不出选项小卡和「提交决定」。[onReply] 把按钮的回话交给等着的任务;
 * 下面还有一个「其他」框可以自己写,写了字按钮换成「发送」,走 [onFree]。
 */
@Composable
internal fun InquiryDecision(
    prompt: String,
    inquiry: Inquiry,
    taskName: String?,
    onReply: (String) -> Unit,
    onPause: (() -> Unit)? = null,
    /** 在「其他」框里自己写的回答(如目的地);和底部输入框的回答同一条路。 */
    onFree: (String) -> Unit = onReply,
    modifier: Modifier = Modifier,
) {
    val navigate = LocalInquiryNavigator.current
    val (title, detail) = InquiryCopy.split(prompt)
    DecisionCard(listOf(DecisionItem(
        kind = DecisionCardCopy.kind(stringResource(R.string.inquiry_kind), taskName),
        question = title,
        detail = detail,
        options = inquiry.labels,
        onPick = { label ->
            val action = inquiry.action(label) ?: return@DecisionItem
            val effect = InquiryPress.of(action)
            effect.navigate?.let(navigate)
            effect.reply?.let(onReply)
        },
        onFree = onFree,
        onPause = onPause,
        // 0.7.3.1:询问卡也能自己写(「其他」一个框,写了字按钮换成「发送」)
        freeForm = true,
        showNote = false,
        oneTap = true,
        // 按钮的字来自任务、各语言长短不一(「去开通手机操作」「Turn on phone control」):放不下让宽、折行,不截字
        fitActions = true,
        icon = HuangerIcons.Info,
        stateKey = "inquiry-$prompt",
    )), modifier.testTag("inquiry-card"))
}

/** 已答过 / 过去了的询问卡:同一张卡、只读,点过的那个按钮的字照样标出。 */
@Composable
internal fun InquiryDecided(prompt: String, inquiry: Inquiry, answer: String?, taskName: String?, closedLabel: String?, modifier: Modifier = Modifier) {
    val (title, detail) = InquiryCopy.split(prompt)
    val picked = InquiryCopy.picked(inquiry, answer)
    DecisionCard(
        listOf(DecisionItem(
            kind = DecisionCardCopy.kind(stringResource(R.string.inquiry_kind), taskName),
            question = title, detail = detail, options = inquiry.labels,
            onPick = {}, onFree = {}, freeForm = false, readOnly = true, closedLabel = closedLabel, oneTap = true, icon = HuangerIcons.Info,
            submitLabel = stringResource(R.string.inquiry_done),
        )),
        modifier.testTag("inquiry-decided"),
        states = listOf(DecisionCardState(setOfNotNull(picked), "", "", false)),
    )
}

internal object InquiryCopy {
    /** 第一行是问题(卡上粗体),后面的是说明(灰字)。 */
    fun split(prompt: String): Pair<String, String?> {
        val lines = prompt.trim().lines()
        val head = lines.firstOrNull().orEmpty()
        val rest = lines.drop(1).joinToString("\n").trim().takeIf { it.isNotEmpty() }
        return head to rest
    }

    /** 回答对应第几个按钮(按回话或按钮字);对不上为 null。 */
    fun picked(inquiry: Inquiry, answer: String?): Int? {
        val a = answer?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return inquiry.actions.indexOfFirst { it.label == a || it.answer == a }.takeIf { it >= 0 }
    }
}
