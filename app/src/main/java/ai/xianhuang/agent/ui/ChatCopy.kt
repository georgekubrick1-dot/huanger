package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.i18n.trPlural

/** 对话页上按状态算出来的文字;不碰界面,单测直接测。 */
object ChatCopy {
    /** 空对话的问候,按时段。 */
    fun greeting(hour: Int): String = when (hour) {
        in 5..10 -> tr(R.string.chat_greeting_morning)
        in 11..12 -> tr(R.string.chat_greeting_noon)
        in 13..17 -> tr(R.string.chat_greeting_afternoon)
        in 18..22 -> tr(R.string.chat_greeting_evening)
        else -> tr(R.string.chat_greeting_night)
    }

    /** 空对话的引导语;应用商店精简包只聊天,问「想聊点什么」而不是「想让晃儿做什么」。 */
    val EMPTY_PROMPT get() = tr(if (ai.xianhuang.agent.BuildConfig.STORE) R.string.chat_store_empty_prompt else R.string.chat_empty_prompt)

    /** 空对话里的示例;点一下填进输入框,用户改好了再发。[kind] 决定配哪个线条图标。 */
    enum class ExampleKind { App, Web, File, Schedule, Device }
    /** [id] 是运营后台的示例编号(回报点了哪条);内置示例用 builtin-* 。 */
    data class Example(val kind: ExampleKind, val text: String, val id: String = "", val title: String? = null)

    /**
     * 内置示例(拉不到运营后台配置时用),按产品的几个用户故事:越用越懂你的外卖、一句话叫车、跟着探店博主吃一座城、
     * 记住重要日子的陪伴、比价省钱、定时简报。
     */
    val examples get() = if (ai.xianhuang.agent.BuildConfig.STORE) storeExamples else listOf(
        Example(ExampleKind.App, tr(R.string.chat_example_message), "builtin-lunch"),
        Example(ExampleKind.App, tr(R.string.chat_example_group_summary), "builtin-taxi"),
        Example(ExampleKind.App, tr(R.string.chat_example_jobs), "builtin-food-tour"),
        Example(ExampleKind.Device, tr(R.string.chat_example_music), "builtin-care"),
        Example(ExampleKind.Web, tr(R.string.chat_example_creator), "builtin-save"),
        Example(ExampleKind.Schedule, tr(R.string.chat_example_alarms), "builtin-daily"),
    )

    /**
     * 应用商店精简包的内置示例:只聊天能做到的(讲知识、写文字、排行程、联网查、出主意、聊心事)。编号和完整包内置的一样用 builtin-* 。
     */
    val storeExamples get() = listOf(
        Example(ExampleKind.File, tr(R.string.chat_store_example_1), "builtin-store-explain"),
        Example(ExampleKind.File, tr(R.string.chat_store_example_2), "builtin-store-write"),
        Example(ExampleKind.Schedule, tr(R.string.chat_store_example_3), "builtin-store-trip"),
        Example(ExampleKind.Web, tr(R.string.chat_store_example_4), "builtin-store-search"),
        Example(ExampleKind.File, tr(R.string.chat_store_example_5), "builtin-store-cook"),
        Example(ExampleKind.File, tr(R.string.chat_store_example_6), "builtin-store-sleep"),
    )

    /**
     * 运营后台配了示例就用它的,否则用内置的。图标按标签猜:定时类用钟,省钱比价用地球,陪伴用闹钟,其余用 App。
     * 应用商店精简包不用后台的(那边配的是替你办事的示例,精简包做不到),一律用 [storeExamples]。
     */
    fun examplesFrom(remote: List<ai.xianhuang.agent.account.Starter>): List<Example> =
        if (ai.xianhuang.agent.BuildConfig.STORE || remote.isEmpty()) examples else remote.map { s ->
            val kind = when {
                listOf("定时", "每天", "提醒").any { it in s.tag } -> ExampleKind.Schedule
                listOf("省钱", "比价").any { it in s.tag } -> ExampleKind.Web
                listOf("陪伴", "关怀").any { it in s.tag } -> ExampleKind.Device
                else -> ExampleKind.App
            }
            Example(kind, s.text, s.id, s.title)
        }

    /** 对话页顶栏的标题:固定是 App 名;副标题说此刻在做什么。 */
    const val APP_TITLE = "闲晃"

    /** 对话的名字:第一句话(只取第一行,附件那几行不算;只发了屏幕时是「你此刻的屏幕」);空对话为空。侧栏里用它称呼对话。 */
    fun title(exchanges: List<Exchange>): String =
        exchanges.firstOrNull { it.goal.isNotBlank() }?.goal?.let(::plainTitle).orEmpty()

    /**
     * 一句用户的话当标题怎么写:去掉网页说明([AttachedPage])、引用([QuoteMessage])、附件那几行(只发了附件时是「照片」「合同.pdf」之类)和屏幕那一行(只发了屏幕时是「你此刻的屏幕」),
     * 只取第一行。
     */
    fun plainTitle(text: String): String =
        ScreenCopy.plain(AttachmentMessage.plain(QuoteMessage.words(AttachedPage.words(text)))).lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    /**
     * 分支的标题:源标题(或第一句话)后面加本地化后缀,总长不超过 [max] 字。
     * 截的是源标题,后缀留着;按码点截,不会把 emoji 截成半个。
     */
    fun branchTitle(base: String, suffix: String, max: Int = 24): String {
        val room = (max - suffix.length).coerceAtLeast(0)
        var end = 0
        var taken = 0
        while (end < base.length && taken < room) {
            end += Character.charCount(base.codePointAt(end))
            taken++
        }
        return base.substring(0, end).trimEnd() + suffix
    }

    /** [Done]:最后一轮已结束(灰点),见 [WorkPanel.endedTitleStatus]。 */
    enum class Tone { Accent, Warn, Ok, Done }

    /** 顶栏副标题:这个对话留着一页在后台运行(没有任务在跑时)。 */
    val KEPT_PAGE: String get() = tr(R.string.kept_chat_sub)

    /** 顶栏副标题:正在做什么(强调色)或等你(橙色);没有任务在跑时为 null。[place] 是正在操作的 App 或网站。 */
    fun subtitle(ex: Exchange?, place: String?): Pair<String, Tone>? = when (ex?.status) {
        null -> null
        // 点了停止、还在收尾:写「正在停止…」,不再说正在处理(和吊顶进度行、晃儿的停止形象一致)
        ExchangeStatus.Working -> (if (ex.stopping) tr(R.string.task_stopping)
            else if (place.isNullOrBlank()) tr(R.string.chat_working) else tr(R.string.chat_working_on, place)) to Tone.Accent
        ExchangeStatus.WaitingUnlock -> tr(R.string.chat_wait_unlock) to Tone.Warn
        is ExchangeStatus.Queued -> tr(R.string.chat_queued) to Tone.Accent
        is ExchangeStatus.NeedsTakeover, is ExchangeStatus.NeedsInput,
        is ExchangeStatus.NeedsConfirmation, is ExchangeStatus.Paused -> tr(R.string.chat_waiting_for_you) to Tone.Warn
        else -> null
    }

    /** 进度那一行:在跑时是此刻的进展,停下来等你时是「已暂停」。 */
    fun progressLine(ex: Exchange): String =
        if (paused(ex.status)) tr(R.string.chat_paused) else liveLine(ex) ?: tr(R.string.chat_working)

    /** 任务停下来等你(要你处理、回答、同意、解锁、点继续)。 */
    fun paused(status: ExchangeStatus): Boolean =
        status is ExchangeStatus.NeedsTakeover || status is ExchangeStatus.NeedsInput ||
            status is ExchangeStatus.NeedsConfirmation || status is ExchangeStatus.Paused || status == ExchangeStatus.WaitingUnlock

    /** 进度行右边的用时:「0:24」「12:05」「1:02:03」。 */
    fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = s % 3600 / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    /** 在跑时步骤只列最近这几步,前面的收成一行「前面还有 n 步」,点开看全部。 */
    const val VISIBLE_STEPS = 5

    fun earlierSteps(n: Int) = trPlural(R.plurals.chat_earlier_steps, n)

    /** 在后台操作手机时步骤下面那行小字。 */
    val BACKGROUND_NOTE get() = tr(R.string.chat_background_note)

    /**
     * 一个动作的结果(记录里的 effect 代号 → 给人看的一句话)。错误码只对开发有意义,
     * 没做成的按错误码说具体情况(界面变了、没找到、等了没反应),不说「没成功」「出错」。运行过程页用的是同一份说法。
     */
    fun effectLabel(effect: String?): String = when (effect) {
        "changed", "done", "place_changed" -> tr(R.string.result_effective)
        "small_change" -> tr(R.string.effect_small_change)
        "unchanged", "no_effect" -> tr(R.string.result_unchanged)
        "completed" -> tr(R.string.result_completed)
        // F3/E B6:派发了没核实、部分做成(f3.status_text=on 时活动记录才会写),不显示成失败
        "dispatched" -> tr(R.string.effect_dispatched)
        "partial" -> tr(R.string.effect_partial)
        null, "" -> ""
        else -> failedLabel(effect)
    }

    /**
     * 没做成的一个动作给人看的说法:按错误码说具体情况;认不出的错误码说「页面没按预期变化」。从不为空。
     *
     * 先问你的卡(应用访问的「单个任务询问」、付款、发验证码这些先问)没得到同意而没做的那一步,原因在卡上、不在页面上:
     * 没人回答(卡过期作废)、你不同意、问不到你,各说各的,不写「页面没按预期变化」(0.7.3.4 小米回归 mi-R2-37)。
     * 「请你处理」被跳过、等到超时也一样照实写。
     */
    fun failedLabel(code: String?): String = when (code) {
        "ask_first_unconfirmed" -> tr(R.string.err_ask_unanswered)
        "ask_first_expired" -> tr(R.string.err_confirm_timed_out)
        "ask_first_declined" -> tr(R.string.err_confirm_declined)
        "ask_first_unavailable", "takeover_unavailable" -> tr(R.string.err_ask_unavailable)
        "takeover_skipped" -> tr(R.string.err_takeover_skipped)
        "takeover_timeout" -> tr(R.string.err_takeover_timed_out)
        "ref_expired" -> tr(R.string.err_ref_expired)
        "element_not_found", "not_found" -> tr(R.string.effect_not_found)
        "element_ambiguous" -> tr(R.string.effect_ambiguous)
        "timeout", "app_wait_timed_out" -> tr(R.string.effect_timeout)
        "unchanged", "no_effect" -> tr(R.string.result_unchanged)
        "action_not_applied" -> tr(R.string.err_not_applied)
        else -> tr(R.string.step_failed)
    }

    /** 点开一步后每件事一行:做了什么 · 对什么 · 结果(结果为空时不写)。 */
    fun actionLine(a: StepAction): String =
        listOfNotNull(a.label, a.target?.takeIf(String::isNotBlank), effectLabel(a.effect).takeIf(String::isNotBlank)).joinToString(" · ")

    fun placeholder(mode: ComposerMode, hasHistory: Boolean): String = when (mode) {
        ComposerMode.Busy -> tr(R.string.chat_placeholder_busy)
        ComposerMode.Answer -> tr(R.string.chat_placeholder_answer)
        ComposerMode.Idle -> if (hasHistory) tr(R.string.chat_placeholder_more) else EMPTY_PROMPT
    }

    /**
     * 首页唯一输入栏的灰字:等你回答(ask_user / 询问卡)时用回答态,其余按空闲态(任务在跑时插话的说法不进灰字,保持原样)。
     * 应用商店精简包没有语音输入,用只说打字的那套。
     */
    fun composerHint(mode: ComposerMode, store: Boolean): String {
        val m = if (mode == ComposerMode.Answer) ComposerMode.Answer else ComposerMode.Idle
        return if (store) placeholder(m, hasHistory = true) else voicePlaceholder(m)
    }

    /** 能按住说话时的灰字(前面配一个小话筒):告诉人能按住说、点一下打字;任务在跑时说的就是插话。 */
    fun voicePlaceholder(mode: ComposerMode): String = when (mode) {
        ComposerMode.Busy -> tr(R.string.voice_placeholder_busy)
        ComposerMode.Answer -> tr(R.string.voice_placeholder_answer)
        ComposerMode.Idle -> tr(R.string.voice_placeholder_idle)
    }
}
