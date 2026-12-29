package ai.xianhuang.agent.ui

import ai.xianhuang.agent.capsule.CapsuleCard
import ai.xianhuang.agent.capsule.CapsuleCards
import ai.xianhuang.agent.capsule.CapsuleKind
import ai.xianhuang.agent.capsule.CapsuleRun
import ai.xianhuang.agent.capsule.CapsuleThreads
import ai.xianhuang.agent.capsule.CardActions
import ai.xianhuang.agent.capsule.CardRun
import ai.xianhuang.agent.capsule.CardView
import ai.xianhuang.agent.core.agent.TaskState
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/**
 * 「卡片高度随文案」的固定数据:每种卡在三种文案下的样子,断言([CardFitTest])和截图([CardFitShotTest])共用。
 * - [Scenario.Single]:选项都只有一行;
 * - [Scenario.Mixed]:一行的和两行的(带副标题,或字多折行)混在同一张卡里;
 * - [Scenario.Long]:问题、说明、选项都是超长文案。
 * 选项写死的卡(断点继续、换任务、分享路书、密码箱、先问用户)在 Mixed / Long 下用加长的字,模拟别的语言里折行的情况;
 * 花钱确认、换任务用真实组件(选项是资源里的字,只有标题和说明跟着变)。
 */
internal object CardFitCases {
    enum class Scenario(val id: String, val label: String) {
        Single("single", "全单行选项"), Mixed("mixed", "单行 + 两行混合"), Long("long", "超长文案")
    }

    private const val TAIL = "，这一条故意写得很长，用来看字多折成两三行的时候选项框是不是跟着长高、有没有被截掉"

    fun askOptions(s: Scenario): List<String> = when (s) {
        Scenario.Single -> listOf("先暂停", "同意花费，继续跑", "取消 rb4")
        Scenario.Mixed -> listOf("先暂停\n暂停 Harness；先复跑通勤和日历题。", "同意花费，继续跑", "取消 rb4\n这一轮不做，只保留摘要评测。")
        Scenario.Long -> listOf(
            "先暂停这一轮评测，等我把线上模型的预算和上个月的账单逐项核对清楚之后，再决定要不要接着往下跑\n暂停 Harness；先复跑通勤和日历题，把失败的几道题的日志都导出来给我看，准备好了再继续。",
            "同意花费，继续跑",
            "取消 rb4$TAIL",
        )
    }

    fun question(s: Scenario): String =
        if (s == Scenario.Long) "rb4 评测的线上模型费用要继续花吗？这一轮预计还要跑四十多道题，按上一轮的单价估下来大概是三百多块，超过了你上周定的预算上限。" else "rb4 评测的线上模型费用要继续花吗？"

    fun detail(s: Scenario): String =
        if (s == Scenario.Long) "在 美团\n对象:茶百道(望京 SOHO 店)\n内容:杨枝甘露 ×2、芋泥波波奶茶 ×1、珍珠奶茶(少糖去冰)×3，备注放前台快递架，到了不用打电话，另外多拿两根吸管和一个袋子\n金额:¥86.00" else "在 美团\n对象:茶百道\n金额:¥36.00"

    /** 选项写死的卡:Single 用真实的字;Mixed 第二项加长到折行;Long 两项都加长。 */
    private fun fixed(s: Scenario, vararg real: String): List<String> = when (s) {
        Scenario.Single -> real.toList()
        Scenario.Mixed -> real.mapIndexed { i, o -> if (i == 1) o + TAIL else o }
        Scenario.Long -> real.map { it + TAIL }
    }

    private const val KIND = "决策卡·订明晚杭州的酒店"

    class Case(val id: String, val label: String, val content: @Composable (Scenario) -> Unit)

    private fun decision(id: String, label: String, item: (Scenario) -> DecisionItem) =
        Case(id, label) { s -> DecisionCard(listOf(item(s))) }

    /** 对话页正文里的卡。 */
    val body: List<Case> = listOf(
        decision("ask", "提问") { s -> DecisionItem(KIND, question(s), askOptions(s), onPick = {}, onFree = {}) },
        Case("confirm", "花钱确认") { s ->
            ConfirmDecision(if (s == Scenario.Long) "要你同意：付款(这是今天第三次在同一家店下单，金额比前两次都高)" else "要你同意：付款", detail(s), 7, "买奶茶", approve = {}, decline = {})
        },
        decision("recover", "断点继续") { s ->
            DecisionItem(KIND, "这一轮没做完，接下来怎么办？", fixed(s, "从断点继续（推荐）", "重新开始"), onPick = {}, onFree = {})
        },
        Case("switch", "换任务") { s ->
            SwitchCard(RelationAsk("1", if (s == Scenario.Long) "帮我把上个月所有的外卖订单都导出来，按店铺汇总一下金额，再看看哪几家可以开发票，能开的都帮我开成公司抬头" else "帮我订明早的闹钟"), onPick = {})
        },
        decision("share", "分享路书") { s ->
            DecisionItem("决策", "要分享这条路书吗？", fixed(s, "分享路书", "不分享"), onPick = {}, onFree = {},
                freeForm = false, showNote = false,
                notice = if (s == Scenario.Long) "上次分享没成功：网络不太稳，服务器没有回应，已经保留了预览，你可以再试一次，或者先不分享、之后到「我的路书」里再分享。" else null)
        },
        decision("vault", "密码箱解锁方式") { s ->
            DecisionItem("决策 · 保存「美团」的密码", "选一种验证方式：以后晃儿每次要用存下的密码，都先请你这样验证。", fixed(s, "系统指纹", "6 位数字"),
                onPick = {}, onFree = {}, onSkip = {}, freeForm = false, showNote = false, skipLabel = "取消",
                notice = "密码只加密保存在这台手机上，不会上传到云端，闲晃里也看不到、改不了。")
        },
        decision("askfirst", "先问用户") { s ->
            DecisionItem(KIND, if (s == Scenario.Long) "要打开「勿扰模式」这个系统开关吗？打开之后今晚十点到明早七点的来电和通知都不会响。" else "要点「允许」这个系统权限框吗？",
                fixed(s, "允许这一次（推荐）", "以后都允许系统权限框", "不允许"), onPick = {}, onFree = {},
                freeForm = false, note = "这类操作晃儿会先问你。",
                detail = if (s == Scenario.Single) null else "美团想要读取你的位置，用来选最近的门店。")
        },
        Case("askfirst-decided", "先问用户 · 已决定") { s ->
            DecidedCard(ai.xianhuang.agent.core.agent.Interaction("ask",
                (if (s == Scenario.Long) "要打开「勿扰模式」这个系统开关吗？打开之后今晚十点到明早七点的来电和通知都不会响。" else "要点「允许」这个系统权限框吗？") + "\n美团想要读取你的位置。",
                fixed(s, "允许这一次", "以后都允许系统权限框", "不允许"), answer = fixed(s, "允许这一次", "以后都允许系统权限框", "不允许")[0]), "rb4 评测")
        },
        Case("ask-decided", "提问 · 已决定") { s ->
            DecidedCard(ai.xianhuang.agent.core.agent.Interaction("ask", question(s), askOptions(s), answer = askOptions(s)[1]), "rb4 评测")
        },
        Case("switch-decided", "换任务 · 已决定") { s ->
            SwitchCardRow(CardRecord("switch-1", "c", "switch", 1L, question = "帮我订明早的闹钟", picked = 0, closed = true), live = false, onPick = {})
        },
        Case("paused-done", "暂停卡 · 已过去") { s ->
            PausedCard("已暂停", "等你打开定位", PausedCardModel.Primary.Resume, onResume = {}, onCancel = {}, enabled = false)
        },
        Case("takeover", "Agent 接管卡") { s ->
            AgentTakeoverCard(
                if (s == Scenario.Long) "需要你：在美团收银台输入支付密码完成这一单茶百道的付款，付完点「已完成，交回」" else "需要你：付款",
                when (s) {
                    Scenario.Single -> "请输入支付密码"
                    Scenario.Mixed -> "茶百道的订单已经提交，停在美团收银台，请你输入支付密码完成付款。"
                    Scenario.Long -> "美团首页弹出了拼图人机验证（「请拖动下方滑块完成拼图」），这个我做不了。麻烦您在屏幕上把滑块拖到缺口位置完成验证，验证通过后告诉我，我继续去茶百道下单。\n杨枝甘露 ×2 · ¥36.00\n望京 SOHO T3 12 层"
                },
                TakeoverCardModel.Phase.Waiting,
            )
        },
        Case("paused", "暂停卡") { s ->
            PausedCard(
                if (s == Scenario.Long) "已暂停：等你在手机上把定位权限、通知权限和悬浮窗权限都打开之后再继续" else "已暂停",
                when (s) {
                    Scenario.Single -> "等你打开定位"
                    Scenario.Mixed -> "App 已挪到主屏，打完字点交回；交回后晃儿接着往下做。"
                    Scenario.Long -> "等你在手机上确认登录：美团要求用短信验证码登录，验证码发到了尾号 1234 的手机上，请你在主屏上输入验证码并点登录，登录成功后回到这里点「继续」，晃儿会接着去茶百道下单。"
                },
                PausedCardModel.Primary.Resume, onResume = {}, onCancel = {},
            )
        },
    )

    val quietActions = object : CardActions {
        override fun collapse() {}
        override fun stop(runKey: String) {}
        override fun takeOver(runKey: String) {}
        override fun handControl(runKey: String, on: Boolean) {}
        override fun resume(runKey: String) {}
        override fun answer(runKey: String, text: String) {}
        override fun approve(runKey: String, requestKey: Int) {}
        override fun decline(runKey: String, requestKey: Int) {}
        override fun openHuanger(conversationId: String?) {}
        override fun zoom(on: Boolean) {}
        override fun openInput() {}
        override fun draft(text: String) {}
        override fun send() {}
        override fun freshChat(fresh: Boolean) {}
        override fun loadEarlier() {}
        override fun captureScreen() {}
        override fun dropScreen() {}
    }

    fun capsuleQuestion(s: Scenario) = CardRun(
        CapsuleRun("a", "c-a", TaskState.WaitingInput(question(s), askOptions(s).map { it.substringBefore('\n') }), goal = "跑 rb4 评测"),
        CapsuleKind.NeedAnswer, "晃儿问你", System.currentTimeMillis() - 83_000L,
    )

    /** 悬浮胶囊放大卡里的卡:任务卡片(没有来回)和对话卡片(来回里)各一种提问,再加花钱确认。 */
    fun capsule(actions: CardActions = quietActions): List<Case> = listOf(
        Case("capsule-task-ask", "胶囊任务卡 · 提问") { s ->
            val r = capsuleQuestion(s)
            CapsuleCard(CardView.Detail(r, CapsuleCards.content(r)), null, false, actions, { if (it == null) null else "1:23" }, height = 520.dp)
        },
        Case("capsule-chat-ask", "胶囊对话卡 · 提问") { s ->
            val r = capsuleQuestion(s)
            CapsuleCard(CardView.Chat("c-a", r, CapsuleCards.content(r)), null, false, actions, { if (it == null) null else "1:23" },
                thread = CapsuleThreads.build(emptyList(), CapsuleThreads.PAGE, listOf(r)), height = 520.dp)
        },
    )
}
