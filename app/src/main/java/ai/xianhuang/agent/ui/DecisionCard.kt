package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.ui.theme.HuangerIcons
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag

/**
 * 提问卡的「先选再交」:选中哪个、自由回答和备注怎么拼成发出去的那一句。纯逻辑,单测见 DecisionAnswerTest。
 */
object DecisionAnswer {
    /** 选项文字的第一行是选项名,其余行是副标题(只用来显示;选中后发出去的仍是完整的选项文字)。 */
    fun split(option: String): Pair<String, String?> {
        val head = option.substringBefore('\n').trim()
        val rest = option.substringAfter('\n', "").trim()
        return head to rest.ifEmpty { null }
    }

    /** 发出的回答。[free] 为 true 表示走自由回答(和底部输入框发出的回答一样),false 表示点选项作答。 */
    data class Reply(val text: String, val free: Boolean)

    /**
     * 自由回答写了就用它,否则用选中的选项;备注写了就用 [withNote] 拼在后面。都没有时为 null(「提交决定」不可点)。
     */
    fun reply(picked: String?, other: String, note: String, withNote: (String, String) -> String): Reply? {
        val free = other.trim()
        val base = free.ifEmpty { picked?.trim().orEmpty() }
        if (base.isEmpty()) return null
        val n = note.trim()
        return Reply(if (n.isEmpty()) base else withNote(base, n), free.isNotEmpty())
    }

    /**
     * 卡片上显示的是打码后的选项 [shownOptions],但提交给任务层时要映射回原始选项 [rawOptions](好让 PhoneFillGuard 认出用户点中的完整号码);
     * 带了用户自己填的备注时,备注保持用户原话不打码。
     */
    fun resolvePicked(rawOptions: List<String>, shownOptions: List<String>, replyText: String, withNote: (String, String) -> String): String {
        val trimmed = replyText.trim()
        shownOptions.indexOfFirst { it.trim() == trimmed }.takeIf { it >= 0 && it in rawOptions.indices }?.let { return rawOptions[it].trim() }
        val mark = "\u0000"
        shownOptions.forEachIndexed { i, shown ->
            if (i !in rawOptions.indices) return@forEachIndexed
            val parts = withNote(shown.trim(), mark).split(mark)
            if (parts.size == 2 && parts[0].isNotEmpty() && trimmed.startsWith(parts[0]) && trimmed.endsWith(parts[1]) && trimmed.length > parts[0].length + parts[1].length) {
                val note = trimmed.substring(parts[0].length, trimmed.length - parts[1].length).trim()
                return withNote(rawOptions[i].trim(), note)
            }
        }
        return replyText
    }
}

/**
 * 决策卡标题行文字(组件库 11-17:「决策卡·订明晚杭州的酒店」):[label]·[taskName],「·」后面是动态内容——
 * 决策卡写这一轮的任务名,接管卡写具体原因 / 需要(付款、权限等);后者为空时只写 [label]。
 */
object DecisionCardCopy {
    fun kind(label: String, taskName: String?): String =
        clean(taskName)?.let { "$label·$it" } ?: label

    /** 同 [kind],但「·」后为空(无任务名 / 无原因)时回退到 [fallback](「请你选择」「请你处理」),不写成固定文案。 */
    fun kind(label: String, taskName: String?, fallback: String): String = kind(label, clean(taskName) ?: fallback)

    private fun clean(s: String?): String? = s?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }

    /**
     * 主按钮写什么。作废 / 被替换([closed])的卡保留原来的文案(「提交决定」或这张卡自己的 [custom]),
     * 不写「已作废」「已更新」——作废只靠整卡变灰、不可点表达(0.6.18);交过的只读卡写 [submitted]「已提交」。
     */
    fun submitLabel(closed: Boolean, readOnly: Boolean, replied: Boolean, custom: String?, submit: String, submitted: String): String = when {
        closed -> custom ?: submit
        readOnly && replied -> submitted
        else -> custom ?: submit
    }
}

/**
 * 任务没做完(没完成 / 已停止)时那张决策卡的两个选项:「从断点继续(推荐)」在前、「重新开始」在后。
 * 行为和原来两个按钮一样:前者 recover(true),后者 recover(false)。纯逻辑,单测见 DecisionCardCopyTest。
 */
object RecoveryChoice {
    fun options(resume: String, restart: String): List<String> = listOf(resume, restart)

    /** 提交的是哪一项:从断点继续为 true、重新开始为 false;不是这两项(不会发生)为 null。 */
    fun resume(options: List<String>, picked: String): Boolean? = when (picked.trim()) {
        options.getOrNull(0)?.trim() -> true
        options.getOrNull(1)?.trim() -> false
        else -> null
    }
}

/**
 * 任务在跑时来了一件新事那张决策卡的两个选项:「做完当前再做(推荐)」在前、「停掉当前去做这个」在后。
 * 行为和原来两个按钮一样:前者 resolveSwitch(false),后者 resolveSwitch(true)。纯逻辑,单测见 DecisionCardCopyTest。
 */
object SwitchChoice {
    fun options(later: String, stop: String): List<String> = listOf(later, stop)

    /** 提交的是哪一项:停掉当前为 true、做完当前再做为 false;不是这两项(不会发生)为 null。 */
    fun stopCurrent(options: List<String>, picked: String): Boolean? = when (picked.trim()) {
        options.getOrNull(0)?.trim() -> false
        options.getOrNull(1)?.trim() -> true
        else -> null
    }
}

/**
 * 花钱的操作要你同意那张卡(对话页的决策卡、胶囊的小号决策卡)的两个选项:「允许这一次」在前、「拒绝」在后,不标推荐。
 * 只认这两个去向(没有「稍后」「其他」「备注」);提交时带上这次申报的 key,旧卡上的选择不会落到新的一次申报上。
 * 纯逻辑,单测见 DecisionCardCopyTest。
 */
object ConfirmChoice {
    fun options(allowOnce: String, refuse: String): List<String> = listOf(allowOnce, refuse)

    /** 能「本次任务内都允许」的确认([forTask] 不为 null):这一项排在「允许这一次」和「拒绝」中间。 */
    fun options(allowOnce: String, refuse: String, forTask: String?): List<String> =
        if (forTask == null) options(allowOnce, refuse) else listOf(allowOnce, forTask, refuse)

    /** 提交的是哪一项(两项或三项都认);不是这几项(不会发生)为 null。 */
    fun choice(options: List<String>, picked: String): ai.xianhuang.agent.core.action.ConfirmChoice? {
        val p = picked.trim()
        return when {
            p == options.firstOrNull()?.trim() -> ai.xianhuang.agent.core.action.ConfirmChoice.Once
            p == options.lastOrNull()?.trim() -> ai.xianhuang.agent.core.action.ConfirmChoice.Deny
            options.size == 3 && p == options[1].trim() -> ai.xianhuang.agent.core.action.ConfirmChoice.Task
            else -> null
        }
    }

    /** 提交的是哪一项:允许这一次为 true、拒绝为 false;不是这两项(不会发生)为 null。 */
    fun approve(options: List<String>, picked: String): Boolean? = when (picked.trim()) {
        options.getOrNull(0)?.trim() -> true
        options.getOrNull(1)?.trim() -> false
        else -> null
    }
}

/** 决策卡的类型(稿子「类型」属性):单选、多选、仅备注(没有预设选项,只有「其他」和备注两个框)。 */
internal enum class DecisionKind { Single, Multi, NoteOnly }

/**
 * 一条待决策:类型行文字、问题、选项,以及选项作答 / 自由回答两种发出方式。
 * [type] 不给时按选项定:有选项是单选,没有是仅备注。多选只有界面(ask_user 还不支持多选,真实提问不会走到)。
 * [onSkip] 给了才显示「跳过」;[onPause] 给了才显示「暂停」。按钮数量来自真实状态,宽度自动等分。
 * [freeForm] 为 false 时只能选预设选项(没有「其他」和备注)。
 */
internal class DecisionItem(
    val kind: String,
    val question: String,
    val options: List<String>,
    val onPick: (String) -> Unit,
    val onFree: (String) -> Unit,
    type: DecisionKind? = null,
    val onSkip: (() -> Unit)? = null,
    val showSubmit: Boolean = true,
    /**
     * 「暂停」(0.7.1.2,原「稍后」只收起卡片、任务照样占着并行名额干等):只给任务正等你回答的卡(提问、确认、付款确认),
     * 点了停下任务、放出名额,对话里留断点续跑卡(见 ChatViewModel.pause)。无人值守 / 远程的、已答的、已结束的不给。
     */
    val onPause: (() -> Unit)? = null,
    /** 问题下面的说明(原话、金额等),灰字;不给不显示。 */
    val detail: String? = null,
    /**
     * 为 false 时没有「其他」自由回答和备注两个框,只能在选项里选(换任务、花钱确认这类只认预设去向的)。
     * 一点即生效的卡([oneTap],询问卡)为 true 时只多一个「其他」框(没有备注),写了字按钮换成「发送」,走 [onFree]。
     */
    val freeForm: Boolean = true,
    /** 操作区上面那行说明;不给时有「暂停」是「等待你明确提交；点暂停会先停下任务…」,没有是「等待你明确提交。」。 */
    val note: String? = null,
    /** 记住选择用的键:换了一件事(比如新的一次确认)就重来;不给时按问题和选项。 */
    val stateKey: Any? = null,
    /** 「跳过」那个文字按钮的字;不给时写「跳过」(比如密码箱写「取消」)。 */
    val skipLabel: String? = null,
    /** 选项上面的一段说明(提醒、出错原因);不给不占位。 */
    val notice: String? = null,
    /** 选项下面卡片里多放的东西(比如「以后自动分享」的勾选);不给不占位。 */
    val extra: (@Composable () -> Unit)? = null,
    /** 问题下面、选项上面的一块(付款卡的金额、店、商品、支付方式);不给不占位。 */
    val header: (@Composable () -> Unit)? = null,
    /** 「提交决定」按钮上的字;不给时写「提交决定」。 */
    val submitLabel: String? = null,
    /** 正在处理(提交了、等结果):按钮都不能点。 */
    val busy: Boolean = false,
    /** 操作区上面那行说明显不显示:没有「稍后」、也不是在等你回答的卡(选解锁方式、要不要分享)不显示。 */
    val showNote: Boolean = true,
    /**
     * 已经决定(或没作答就过去了)的卡:还是这张卡、同样的选项框和按钮位置,只是只读——选项不能再选、按钮都不能按。
     * 选了什么由 [DecisionCard] 的 states 给(见 [DecidedCard]);没写的「其他」「备注」框和「等待你提交」那行不显示。
     */
    val readOnly: Boolean = false,
    /**
     * 决策卡被作废或被新卡替换(0.6.17):整张卡变灰,不能再点;提示行写这句(「已作废」「已更新」),
     * 按钮保留原来的文案(0.6.18 起不再写这句,见 [DecisionCardCopy.submitLabel]);
     * 为 null 时是普通的只读(已提交 / 没作答)。只在 [readOnly] 时有用。
     */
    val closedLabel: String? = null,
    /** 类型行的图标;不给时是决策卡图标(付款卡给付款图标)。 */
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    /**
     * 一点即生效(付款卡,0.7.2.0):不出选项小卡和「提交决定」,每个选项直接是一颗按钮——第一项主按钮(最右),其余次按钮;
     * 点哪个就把那一项交给 [onPick]。「暂停」照旧放最左(次要位置)。
     */
    val oneTap: Boolean = false,
    /**
     * 一点即生效卡([oneTap])的动作按钮字放不下时让宽、再把主按钮折到下一行,不截成省略号(询问卡,0.7.3.5,见 [OneTapActions])。
     * 付款卡的按钮字短,不开,还是原来那一行。
     */
    val fitActions: Boolean = false,
) {
    val type: DecisionKind = if (options.isEmpty()) DecisionKind.NoteOnly else type ?: DecisionKind.Single
}

/**
 * 「09 · 决策卡」(组件集 4448:1540):提问时的整张卡。标题区(决策图标 + 类型、分页条、问题)、内容区(提示行、
 * 单选/多选项、「其他」自由回答、备注)、操作区(说明 + 「提交决定」「稍后」「跳过」,按需显示、宽度等分)。
 * 卡片按内容长高、自己不滚动(没有最高限制):内容多就整张变高,由外面的对话列表滚。
 * [items] 是当前对话里等你决定的事;多于一条时类型行右边显示「1 / 3 · 下一页」,只有一条时不显示也不占位。
 * (ask_user 一次只问一个问题,当前对话恒为一条;不把别的对话的决策拉到这里回答。)
 * 点选项只改选中态;点「提交决定」才发出:写了「其他」走 onFree(同底部输入框的回答),否则走 onPick。
 * 「暂停」调 [DecisionItem.onPause](停下任务、留断点续跑卡,不作答)。「跳过」调 [DecisionItem.onSkip]。
 * [states] 不给时每条决策各自记住选择;截图测试可传入固定的选择。
 */
/** 作废、被替换的决策卡整张变灰的不透明度。 */
internal const val CLOSED_ALPHA = 0.45f

@Composable
internal fun DecisionCard(
    items: List<DecisionItem>,
    modifier: Modifier = Modifier,
    startPage: Int = 0,
    states: List<DecisionCardState>? = null,
) {
    if (items.isEmpty()) return
    val p = decisionPalette
    val context = LocalContext.current
    var page by rememberSaveable(items.size) { mutableStateOf(startPage.coerceIn(0, items.lastIndex)) }
    val item = items[page.coerceIn(0, items.lastIndex)]
    val state = states?.getOrNull(page) ?: rememberDecisionCardState(item.question, item.options, item.stateKey)
    val options = item.options
    val multi = item.type == DecisionKind.Multi
    // 多选把选中的几项按原顺序用「；」连成一句;单选就是选中的那一项
    val chosen = state.picks.sorted().mapNotNull(options::getOrNull).takeIf { it.isNotEmpty() }?.joinToString("；")
    val reply = DecisionAnswer.reply(chosen, state.other, state.note) { a, n ->
        context.getString(R.string.decision_answer_with_note, a, n)
    }
    // 稿子「已选择」「自由回答」两态里所有选项标题都是 14/700
    val strong = state.picks.isNotEmpty() || state.other.isNotEmpty()
    val pager: (@Composable () -> Unit)? = if (items.size > 1) ({
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.decision_page, page + 1, items.size), style = DecisionType.Body, color = p.body)
            Text(
                stringResource(R.string.decision_next_page),
                Modifier.clickable(role = Role.Button) { page = (page + 1) % items.size },
                style = DecisionType.Option, color = LightDecisionAccent,
            )
        }
    }) else null
    val readOnly = item.readOnly
    val closedLabel = item.closedLabel?.takeIf { readOnly }
    // 只读卡只有已决定 / 作废两种(0.6.18):没作答结束的由调用方按作废给 closedLabel,这里不再写「没有作答」
    val decidedLabel = closedLabel ?: stringResource(if (reply != null) R.string.decision_hint_decided else R.string.decision_card_voided)
    Column(
        modifier.padding(top = 8.dp, bottom = 12.dp).fillMaxWidth()
            .then(if (closedLabel != null) Modifier.alpha(CLOSED_ALPHA).testTag("decision-closed") else Modifier)
            .then(if (readOnly) Modifier.semantics { stateDescription = decidedLabel } else Modifier)
            .decisionPanel().padding(16.dp),
    ) {
        if (state.collapsed && !readOnly) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KindRow(item.kind, Modifier.weight(1f), icon = item.icon ?: HuangerIcons.Decision)
                Text(
                    stringResource(R.string.decision_expand),
                    Modifier.clickable(role = Role.Button) { state.collapsed = false }.padding(4.dp),
                    style = DecisionType.Option, color = p.picked,
                )
            }
            Text(item.question, Modifier.padding(top = 8.dp), style = DecisionType.Title, color = p.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            return@Column
        }
        // 标题区:类型行 20 高(右边分页条),问题 14/20 粗体,两行隔 8
        // 类型行最矮 20:系统字体调大时跟着长高,不把字裁掉(0.7.3.5 红米回归 R17:1.5 倍起 12/18 的字高过 20,上下被裁)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KindRow(item.kind, Modifier.weight(1f), icon = item.icon ?: HuangerIcons.Decision)
                pager?.invoke()
            }
            Text(item.question, style = DecisionType.Title, color = p.title)
            item.detail?.takeIf { it.isNotBlank() }?.let { Text(it, style = DecisionType.Body, color = p.body) }
            item.header?.invoke()
        }
        // 内容区:和标题区隔 12,各块隔 8;按内容高,不在卡片里滚
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val hint = when (item.type) {
                DecisionKind.Single -> if (item.freeForm) R.string.decision_hint_single else R.string.decision_hint_single_only
                DecisionKind.Multi -> R.string.decision_hint_multi
                DecisionKind.NoteOnly -> R.string.decision_hint_note
            }
            // 提示行最矮 20;字多折行时跟着长高(只读时写「已决定」/「没有作答」)。一点即生效的卡没有「请选择」一行
            if (!item.oneTap || readOnly) Box(Modifier.heightIn(min = 20.dp).testTag(DECISION_HINT), contentAlignment = Alignment.CenterStart) {
                Text(if (readOnly) decidedLabel else stringResource(hint), style = DecisionType.Body, color = p.body)
            }
            item.notice?.let { Text(it, style = DecisionType.Body, color = p.title) }
            if (options.isNotEmpty() && (!item.oneTap || readOnly)) {
                Column(if (multi) Modifier else Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEachIndexed { i, o ->
                        val (head, detail) = DecisionAnswer.split(o)
                        DecisionOption(head, picked = i in state.picks, detail = detail, multi = multi, strong = strong, enabled = !readOnly, onSelect = {
                            state.picks = if (!multi) setOf(i) else if (i in state.picks) state.picks - i else state.picks + i
                            state.other = ""
                        })
                    }
                }
            }
            item.extra?.invoke()
            if (item.freeForm && !readOnly) {
                // 一点即生效的卡(询问卡)也能自己写:只有「其他」一个框,没有备注(0.7.3)
                DecisionField(state.other, { state.other = it; if (it.isNotEmpty()) state.picks = emptySet() },
                    stringResource(if (item.oneTap) R.string.inquiry_other_hint else R.string.decision_other_hint), DecisionType.Option,
                    modifier = Modifier.testTag(DECISION_OTHER))
                if (!item.oneTap) DecisionField(state.note, { state.note = it }, stringResource(R.string.decision_note_hint), DecisionType.Body)
            } else if (readOnly) {
                // 只读:写过的「其他」「备注」原样留在同一种框里(不能改);没写的不留一个打不了字的空框
                if (state.other.isNotEmpty()) DecisionField(state.other, {}, stringResource(R.string.decision_other_hint), DecisionType.Option, enabled = false)
                if (state.note.isNotEmpty()) DecisionField(state.note, {}, stringResource(R.string.decision_note_hint), DecisionType.Body, enabled = false)
            }
        }
        // 固定操作区:说明一行(20 高)、按钮一行(31 高,按钮竖直居中),隔 8;和上面隔 12
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item.showNote && !readOnly) Box(Modifier.fillMaxWidth().heightIn(min = 20.dp), contentAlignment = Alignment.CenterStart) {
                Text(item.note ?: stringResource(if (item.onPause != null) R.string.no_answer_note else R.string.decision_wait_note), style = DecisionType.Note, color = p.body)
            }
            // 询问卡([DecisionItem.fitActions])还没自己写字时:动作按钮交给 OneTapActions 排,字放不下先让宽、再折行,不截成「去开通手机操…」
            if (item.fitActions && item.oneTap && !readOnly && !(item.freeForm && state.other.isNotBlank())) OneTapActions(options, item.busy, item.onPick) {
                item.onSkip?.let { DecisionTextButton(item.skipLabel ?: stringResource(R.string.decision_skip), enabled = !item.busy, onClick = it) }
                item.onPause?.let { DecisionTextButton(stringResource(R.string.decision_later), enabled = !item.busy, onClick = it) }
            } else Row(Modifier.fillMaxWidth().height(DecisionButtonRowHeight), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // 只读:按钮还在原位,都不能按;交过的那张主按钮写「已提交」;作废/被替换的保留原文案,只靠整卡变灰
                val submit = DecisionCardCopy.submitLabel(
                    closed = closedLabel != null, readOnly = readOnly, replied = reply != null, custom = item.submitLabel,
                    submit = stringResource(R.string.decision_submit), submitted = stringResource(R.string.decision_submitted),
                )
                // 重要性从左到右递增(0.6.18.2):「跳过」最左,「暂停」居中,主按钮「提交决定」在最右
                item.onSkip?.let { DecisionTextButton(item.skipLabel ?: stringResource(R.string.decision_skip), enabled = !item.busy && !readOnly, onClick = it) }
                // 只读(已答、作废、任务已结束)的卡不留「暂停」
                // 一点即生效的卡(付款卡):「暂停」降成最左的文字按钮,两颗动作按钮在右
                if (item.onPause != null && !readOnly) {
                    if (item.oneTap) DecisionTextButton(stringResource(R.string.decision_later), enabled = !item.busy) { item.onPause.invoke() }
                    else DecisionButton(stringResource(R.string.decision_later), enabled = !item.busy) { item.onPause.invoke() }
                }
                val typed = state.other.trim()
                if (item.oneTap && !readOnly && item.freeForm && typed.isNotEmpty()) {
                    // 询问卡里自己写了:选项按钮换成一颗「发送」,写的话和底部输入框的回答同一条路(onFree)
                    DecisionButton(stringResource(R.string.inquiry_send), primary = true, enabled = !item.busy, loading = item.busy,
                        modifier = Modifier.testTag(DECISION_SEND)) { item.onFree(typed) }
                } else if (item.oneTap && !readOnly) {
                    // 次选项在左、第一项(主按钮)在最右;点了直接交,不用先选再提交
                    options.drop(1).forEachIndexed { i, o ->
                        DecisionButton(DecisionAnswer.split(o).first, enabled = !item.busy, modifier = Modifier.testTag("$DECISION_ACTION-${i + 1}")) { item.onPick(o) }
                    }
                    options.firstOrNull()?.let { o ->
                        DecisionButton(DecisionAnswer.split(o).first, primary = true, enabled = !item.busy, loading = item.busy, modifier = Modifier.testTag("$DECISION_ACTION-0")) { item.onPick(o) }
                    }
                } else if (item.showSubmit) DecisionButton(submit, primary = true,
                    enabled = reply != null && !item.busy && !readOnly, loading = item.busy && !readOnly) {
                    reply?.let { if (it.free) item.onFree(it.text) else item.onPick(it.text) }
                }
            }
        }
    }
}

/** 决策卡里提示行、每个选项框的测试标签。 */
internal const val DECISION_HINT = "decision-hint"
internal const val DECISION_OPTION = "decision-option"
/** 一点即生效卡上的动作按钮:「decision-action-<选项序号>」,0 是主按钮。 */
internal const val DECISION_ACTION = "decision-action"
/** 「其他」自由回答框;一点即生效卡上写了字后出现的「发送」按钮。 */
internal const val DECISION_OTHER = "decision-other"
internal const val DECISION_SEND = "decision-send"

/** 稿子里「下一页」浅深都是 #FD6715。 */
private val LightDecisionAccent = androidx.compose.ui.graphics.Color(0xFFFD6715)

/**
 * 类型行:18dp 决策图标 + 12/18 粗体棕色字,隔 5。决策卡里是一行(「决策 · 任务名」,长了省略);
 * 接管卡、暂停卡的标题就是要你做的事,[wrap] 为 true 时字多折行、卡片跟着长高,不截成省略号(图标对着第一行)。
 */
@Composable
internal fun KindRow(kind: String, modifier: Modifier = Modifier, wrap: Boolean = false, icon: androidx.compose.ui.graphics.vector.ImageVector = HuangerIcons.Decision) {
    val p = decisionPalette
    Row(modifier, verticalAlignment = if (wrap) Alignment.Top else Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = p.kind)
        Text(kind, style = DecisionType.Kind, color = p.kind, maxLines = if (wrap) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 决策卡上用户还没交的选择:选中哪几个(单选至多一个)、「其他」和备注写了什么、是否点了「稍后」收起。 */
internal class DecisionCardState(picks: Set<Int>, other: String, note: String, collapsed: Boolean) {
    constructor(picked: Int?, other: String, note: String, collapsed: Boolean) : this(setOfNotNull(picked), other, note, collapsed)
    var picks by mutableStateOf(picks)
    var other by mutableStateOf(other)
    var note by mutableStateOf(note)
    var collapsed by mutableStateOf(collapsed)
}

/** 按问题和选项记住(换了一问就重来);转屏、进出页面不丢。 */
@Composable
internal fun rememberDecisionCardState(question: String, options: List<String>, key: Any? = null): DecisionCardState =
    rememberSaveable(question, options, key?.toString(), saver = DecisionCardStateSaver) { DecisionCardState(emptySet(), "", "", false) }

private val DecisionCardStateSaver = androidx.compose.runtime.saveable.listSaver<DecisionCardState, Any>(
    save = { listOf(ArrayList(it.picks.sorted()), it.other, it.note, it.collapsed) },
    restore = { @Suppress("UNCHECKED_CAST") DecisionCardState((it[0] as List<Int>).toSet(), it[1] as String, it[2] as String, it[3] as Boolean) },
)

/**
 * 决策卡的小号版(悬浮胶囊里用,胶囊放不下整张大卡):单选项(和决策卡同一种选项小卡,最矮 44,字多折行就长高)+ 一行按钮。
 * 自己不滚动:选项多、字长时整块变高,胶囊卡片里放不下由卡片中间那段对话一起滚(见 CapsuleCardContent 的 PinFit)。
 * 交互和对话页一致:点选项只选中,点 [submit](默认「提交决定」)才把选中的那一项交给 [onSubmit]。
 * [stateKey] 换了(新的一问、新的一次确认)选择就重来。没有「其他」「备注」「稍后」:胶囊里的自由回答走底下的输入框。
 */
@Composable
internal fun CompactDecision(
    options: List<String>,
    stateKey: Any?,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
    submit: String = stringResource(R.string.decision_submit),
    /** 已有结果的只读态(同一种选项小卡和按钮):记下选了哪项、自己写了什么;选项不能再选,按钮不能按。 */
    decided: DecidedAnswer.Shown? = null,
) {
    if (options.isEmpty()) return
    var chosen by rememberSaveable(options, stateKey?.toString()) { mutableStateOf<Int?>(null) }
    val readOnly = decided != null
    val picked = if (decided != null) decided.picked else chosen
    val decidedLabel = stringResource(if (decided?.answered == true) R.string.decision_hint_decided else R.string.decision_card_voided)
    val closed = decided != null && !decided.answered
    Column(
        modifier.fillMaxWidth().testTag(if (readOnly) "compact-decision-decided" else "compact-decision")
            // 没作答就结束的:同大卡的作废样式,整块变灰
            .then(if (closed) Modifier.alpha(CLOSED_ALPHA).testTag("decision-closed") else Modifier)
            .then(if (readOnly) Modifier.semantics { stateDescription = decidedLabel } else Modifier),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { i, o ->
                DecisionOption(DecisionAnswer.split(o).first, picked = picked == i, onSelect = { chosen = i },
                    strong = picked != null || decided?.other?.isNotEmpty() == true, compact = true, enabled = !readOnly)
            }
        }
        // 只读:不是点选项、是自己打字回答的,原样留在同一种框里
        if (decided != null && decided.other.isNotEmpty()) DecisionField(decided.other, {}, "", DecisionType.Option, enabled = false)
        Row(Modifier.fillMaxWidth().height(DecisionButtonRowHeight), verticalAlignment = Alignment.CenterVertically) {
            DecisionButton(if (decided?.answered == true) stringResource(R.string.decision_submitted) else submit, primary = true, enabled = !readOnly && picked != null) {
                if (!readOnly) picked?.let { options.getOrNull(it) }?.let(onSubmit)
            }
        }
    }
}

/** 一点即生效的一行按钮(胶囊里的付款卡):第一项主按钮在最右,其余次按钮在左;点了直接交 [onPick]。 */
@Composable
internal fun OneTapButtons(options: List<String>, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    if (options.isEmpty()) return
    Row(modifier.fillMaxWidth().height(DecisionButtonRowHeight), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        options.drop(1).forEachIndexed { i, o -> DecisionButton(DecisionAnswer.split(o).first, modifier = Modifier.testTag("$DECISION_ACTION-${i + 1}")) { onPick(o) } }
        DecisionButton(DecisionAnswer.split(options.first()).first, primary = true, modifier = Modifier.testTag("$DECISION_ACTION-0")) { onPick(options.first()) }
    }
}

/** 先问用户卡(ADR 0030)的字:标题和说明分开,第一项标「推荐」,选中的显示字换回原来的选项字再交给任务。 */
object AskFirstChoiceCopy {
    fun split(prompt: String): Pair<String, String?> {
        val title = prompt.substringBefore('\n').trim()
        return title to prompt.substringAfter('\n', "").trim().takeIf { it.isNotEmpty() }
    }

    /**
     * 卡上显示的选项:有「以后都允许」那一项的卡(三项:授权框、系统开关、删提醒;验证卡同)头一项标推荐;
     * 只有「允许这一次 / 不允许」两项的,是每次都要你本人定的事(清数据、停用和卸载 App、打电话、登录、安装……),都不标,
     * 和花钱确认、单个任务询问那两张卡一样(0.7.3.20:停用 App 的卡上「允许这一次」标着推荐)。
     */
    inline fun shown(options: List<String>, recommended: (String) -> String): List<String> =
        options.mapIndexed { i, o -> if (i == 0 && options.size > 2) recommended(o) else o }

    fun answer(options: List<String>, shown: List<String>, picked: String): String? =
        shown.indexOfFirst { it.trim() == picked.trim() }.takeIf { it >= 0 }?.let { options[it] }

    /**
     * 记下的一问是不是先问用户卡:两项(付款、发验证码没有「以后都允许」)或三项,头一项是「允许这一次」、末一项是「不允许」(见 AskFirstCard)。
     * 决定后据此照这种卡的样子只读显示(标题、说明分开,推荐标记同 [shown])。
     */
    fun isAskFirst(options: List<String>, once: String, deny: String): Boolean =
        (options.size == 2 || options.size == 3) && options.first().trim() == once.trim() && options.last().trim() == deny.trim()

    /**
     * 是不是「单个任务询问」的 App 那张卡(ADR 0063):只有两项,头一项是「同意」、末一项是「不同意」那两句(见 AskFirstCard.appAgree)。
     * 这张卡两项都不标推荐(同意管到任务结束,不替用户挑),说明行也用它自己的;决定后照同一种卡只读显示。
     */
    fun isAppAsk(options: List<String>, agree: String, decline: String): Boolean =
        options.size == 2 && options.first().trim() == agree.trim() && options.last().trim() == decline.trim()

    /**
     * 卡上有没有「以后都允许〈类别〉」那一项(中间那项)。只有「允许这一次 / 不允许」两项的(清数据、停用和卸载 App、打电话、登录、安装……)
     * 每次都问,卡底下不写「以后都允许可在应用权限关掉」那句:这张卡上没有这一项,那一页也没有它。
     */
    fun offersAlways(options: List<String>): Boolean = options.size > 2

    /**
     * 是不是应用访问禁用 / 尚未授权那张卡(BlockedAppCard):
     * - 尚未授权(defaultDeny):「授权该应用 / 授权全部应用 / 取消」(或 2 项无全部);
     * - 被禁用:「开启权限 / 不开，别用它」。
     * 这张卡只认预设选项,不提供「其他」自由输入;在底部输入框发非选项文字时按插话(steer)交回任务,避免吞话卡死(APP-8)。
     */
    fun isBlockedAppAsk(
        options: List<String>,
        allow: String,
        decline: String,
        allowOne: String,
        allowAll: String,
        cancel: String,
    ): Boolean {
        val trimmed = options.map { it.trim() }
        val disabledCard = trimmed.size == 2 && trimmed[0] == allow.trim() && trimmed[1] == decline.trim()
        val newCard3 = trimmed.size == 3 && trimmed[0] == allowOne.trim() && trimmed[1] == allowAll.trim() && trimmed[2] == cancel.trim()
        val newCard2 = trimmed.size == 2 && trimmed[0] == allowOne.trim() && trimmed[1] == cancel.trim()
        return disabledCard || newCard3 || newCard2
    }
}
