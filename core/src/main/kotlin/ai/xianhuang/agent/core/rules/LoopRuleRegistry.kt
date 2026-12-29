package ai.xianhuang.agent.core.rules

/**
 * 主循环规则登记表(0.7.2.12,小明 拍板第 6 项 A;标准见 docs/dev/rule-standard.md 第四节)。
 *
 * 覆盖 r2 普查列出的 106 条主循环规则:AgentLoop、ActionExecutor、
 * IrreversibleDetector、RuleTakeover 和它们调用的词表、正则判定。一条一行,只是数据,不改任何判定。
 *
 * 字段:
 * - [key] 规则键(`Rules.fires/hit` 用它,服务端 `loopRules.tiers` 也按它下发档位);
 * - [r2] r2 编号;[where] 判定所在文件(相对 core/.../core/);[origin] 来历(首次加入的提交,r1 已核实的附原因);
 * - [owner] 负责人;[counter] 至少一条反例(不该命中的原句或输入,出处是现有单测或源码注释);补不出为 null,进待清理清单;
 * - [switch] 开关名;[removeWhen] 满足什么条件可以删;[tier] 默认档位;[safety] 付款、删除、发送、下单这类安全边界:档位固定 on,服务端降档无效。
 * - [trial] 试用规则(0.7.3.6 TM-5):默认档 on、行为不变,但判定点已接 `Rules.fires`,可按账号或全局降到 shadow / off,
 *   数「影子会怎样」;评估有效的去掉这个标(转正),无效的删代码。见 [shadowDemoted]。
 *
 * 现有规则一律 on(行为不变)。新规则必须登记,非安全边界的默认 [Tier.Shadow] 或 [Tier.Off]。
 * 默认档不是 on 的、标了 [LoopRule.trial] 的,判定点必须接 `Rules.fires`(LoopRuleRegistryTest 扫源码守着),否则降档没有效果、也数不到。
 * 待清理清单(counter 为 null 的条数)只许减不许增,见 LoopRuleRegistryTest 和 src/test/resources/loop-rules/pending-baseline.txt。
 */
data class LoopRule(
    val r2: String,
    val key: String,
    val where: String,
    val origin: String,
    val counter: String?,
    val removeWhen: String,
    val tier: Tier = Tier.On,
    val safety: Boolean = false,
    val owner: String = OWNER,
    val trial: Boolean = false,
) {
    val switch: String get() = if (safety) "无(安全边界,档位固定 on)" else "loopRules.tiers:$key"

    companion object { const val OWNER = "小明(客户端主循环)" }
}

object LoopRuleRegistry {
    private const val RM_WORDS = "影子运行两周,看板上 shadow 期任务结局不劣于 on 期,且模型侧或 E 记账对账已能兜住同类情形"
    private const val RM_SAFE = "只有写 ADR、换成按动作对象的程序门禁后才能删;不因影子数据删"
    private const val RM_CTX = "上文改由结构化账本(做成的写操作、卡片答案)带上后删"
    private const val RM_GATE = "确认关卡改按动作对象核对(ADR)后合并删去"
    private const val RM_LIMIT = "改成按进度自适应的上限,且回放集步数不升后删"
    private const val RM_TOOL = "F3(ok 只表示已核实)与 E(记账对账)落地后删"
    /** M7-05:整份 tools.md / loop.md 的指令文字,没有单一判定点,接不出能比的影子(0.7.3.6 TM-5)。 */
    private const val RM_PROMPT = "逐节审提示词(F3/E 已改掉的不再算),不走影子评估;r2 举的例子已分到 M8-01、M8-03 和安全边界 M2-22"

    private fun r(
        r2: String,
        key: String,
        where: String,
        origin: String,
        counter: String?,
        removeWhen: String,
        safety: Boolean = false,
        tier: Tier = Tier.On,
        trial: Boolean = false,
    ) = LoopRule(r2, key, where, origin, counter, removeWhen, if (safety) Tier.On else tier, safety, trial = trial && !safety)

    val all: List<LoopRule> = listOf(
        // ── 机制 1:正则解析、改写、补充用户原话 ──
        r("M1-01", "reminder.relative_time", "agent/RelativeTime.kt", "5d97390d7 相对时间算给了时间(11-13)", "「定个闹钟」不算相对时间(ReminderRoutingTest)", RM_WORDS),
        r("M1-02", "reminder.instant_route", "agent/ReminderRouting.kt InstantReminder", "70dee1427 线上 c0a46013 即时提醒走闹钟(11-21)", "「40分钟后提醒我，记到日程里」不走闹钟(ReminderRoutingTest)", RM_WORDS),
        r("M1-03", "reminder.time_carry", "agent/ReminderRouting.kt TimeCarry", "70dee1427 同上", "前几轮没说时间时「定个闹钟」不沿用(ReminderRoutingTest)", RM_WORDS),
        r("M1-04", "reminder.time_question", "agent/AlarmTimeContract.kt、ReminderTimeContract.kt", "48f411a97 / 52da4f309 缺时间先问(0.6.14 S4)", "「36分钟之后提醒我关火」不追问几点(ReminderTimeContractTest)", RM_WORDS),
        r("M1-05", "purchase.budget", "action/PurchaseBudget.kt", "65e729117 预算硬上限(11-12)", "「设一个15点闹钟」不当成预算(PurchaseBudgetTest)", RM_SAFE, safety = true),
        r("M1-06", "purchase.intent", "action/PurchaseIntent.kt", "fde22f06a 没说要买先问(11-10)", null, RM_SAFE, safety = true),
        r("M1-07", "purchase.ban", "action/PurchaseBan.kt", "a012cbfc6 不买/只看看禁购(11-13)", "「帮我订个座」不禁购(SubmitTruthTest)", RM_SAFE, safety = true),
        r("M1-08", "purchase.user_asked", "action/UserAsked.kt", "85fbf5c63 加购/收藏须用户说过(11-13)", "「购物车」入口不算加购类按钮(UserAskedTest)", RM_SAFE, safety = true),
        r("M1-09", "purchase.routine_order", "action/RoutineOrder.kt", "db8c74487 常点的单免确认(11-19)", "结算页有「免密支付」不算常点单(RoutineOrderTest)", RM_SAFE, safety = true),
        r("M1-10", "purchase.reorder_check", "action/ReorderCheck.kt", "02e7cec9f 再买一单比对规格(11-16)", "规格「浮光玫瑰-清爽款」与上次不同不算同一单(PaymentAskTest)", RM_SAFE, safety = true),
        r("M1-11", "task.segments", "agent/TaskSegments.kt", "3c6c1b281 路书分段取(11-20)", "没有知识库时「先在美团查火锅再用滴滴打车」不切段(TaskSegmentsTest)", RM_WORDS),
        r("M1-12", "flow.intent_infer", "cap/phone/pagerule/FlowIntent.kt(RuleTakeover 调用)", "c2b8e24a9 规则引擎推意图(11-19)", "在高德里「从当前位置打车到上海虹桥火车站」不推出打车流(EngineTakeoverTest)", RM_WORDS),
        r("M1-13", "compare.parallel_redirect", "cap/phone/PhoneCapability.kt PRICE_COMPARE", "2d9354cd0 初始导入", null, RM_WORDS),
        r("M1-14", "tools.system_action_offer", "cap/phone/PhoneCapability.kt systemActionTools", "2d9354cd0 初始导入", null, RM_WORDS),
        r("M1-15", "task.spec_tier", "agent/TaskSpec.kt COLLECTING/NAMED_APP_NOW", "b2888553f 五步工作流(11-07)", null, RM_WORDS),
        r("M1-16", "alarm.set_args", "cap/phone/SystemActionTools.kt alarm_wrong_day", "100c67f2a 0.7.2.1 回归 P1(11-22)", null, RM_WORDS),
        r("M1-17", "reply.limit_wording", "agent/LimitWording.kt", "38e110a1e 预算说法改步数(11-10)", null, RM_WORDS),
        r("M1-18", "card.matched_option", "agent/DecisionCards.kt matchedOption", "0f0839c3c 回归:大莲花 11-14 序列", null, RM_WORDS),
        r("M1-19", "place.whereabouts", "general/Whereabouts.kt", "6bf8c6420 先看上下文推城市(0.6.18.1,ADR 0043)", "没有行程、定位时「点外卖」不推断城市(WhereaboutsTest)", RM_WORDS),
        r("M1-20", "app.copy_request", "cap/phone/AppCopyRequest.kt", "a012cbfc6 分身 App(11-13)", "「打开B站看看首页推荐第二个视频叫什么」不算要分身(AppCopyRequestTest)", RM_WORDS),
        r("M1-21", "memory.remember_request", "memory/RememberRequest.kt", "bb762cd8b 说记住了却没存(0.6.16.1)", "「好的，已经帮你叫车」不算说记住了(RememberRequestTest)", RM_WORDS),
        r("M1-22", "memory.extract_gate", "memory/MemoryExtractor.kt", "2d9354cd0 初始导入", "「默认浏览器设置为 Chrome」不存成记忆(MemoryExtractorTest)", RM_WORDS),
        r("M1-23", "vault.intake", "vault/VaultIntake.kt", "c190ab683 密码类问题改密码箱卡(11-17)", "「短信验证码是多少？」不转密码箱(VaultTextTest)", RM_SAFE, safety = true),
        // ── 机制 2:关键词拦截、关键词归类 ──
        r("M2-01", "irrev.strong_words", "gate/IrreversibleDetector.kt STRONG", "2d9354cd0 初始导入", "按钮「订座须知」不算不可逆(SubmitTruthTest)", RM_SAFE, safety = true),
        r("M2-02", "irrev.pay_words", "gate/IrreversibleDetector.kt EXACT_PAY/RED_PACKET", "2d9354cd0 初始导入", null, RM_SAFE, safety = true),
        r("M2-03", "irrev.send_words", "gate/IrreversibleDetector.kt 发送/发布/清空", "2d9354cd0 初始导入", null, RM_SAFE, safety = true),
        r("M2-04", "irrev.submit_words", "gate/IrreversibleDetector.kt 预约/提交/联系", "2d9354cd0 初始导入", "「在线订座」入口不算提交(SubmitTruthTest)", RM_SAFE, safety = true),
        r("M2-05", "irrev.amount_confirm", "gate/IrreversibleDetector.kt 泛确认+金额", "2d9354cd0 初始导入", null, RM_SAFE, safety = true),
        r("M2-06", "irrev.enter_send", "gate/IrreversibleDetector.kt enterHit", "2d9354cd0 初始导入", "开票表单里填邮箱后回车不算发送(源码 invoiceForm 注释)", RM_SAFE, safety = true),
        r("M2-07", "irrev.swipe_delete", "gate/IrreversibleDetector.kt swipeHit", "2d9354cd0 初始导入", "美柚记录页日历 CalendarViewPager 横滑翻月不算删除(源码注释 farm pld-meiyou-4)", RM_SAFE, safety = true),
        r("M2-08", "irrev.tap_declared_words", "gate/IrreversibleDetector.kt tapHit 用 target/text/seen", "2d9354cd0 初始导入", "键盘右下删除键(⊠)不算删除(源码注释 farm s23-t1-r12306)", RM_SAFE, safety = true),
        r("M2-09", "pay.dispatch_boundary", "action/PurchaseDispatchBoundary.kt", "495923296 操作边界(11-12)", "「weixin://dl/chat」不算支付链接(PurchasePaymentBoundaryTest)", RM_SAFE, safety = true),
        r("M2-10", "pay.deferred", "action/DeferredPay.kt", "cf0490efa 先用后付(11-06)", "同屏「不使用先用后付」不拦(DeferredPayTest)", RM_SAFE, safety = true),
        r("M2-11", "pay.fee_check", "action/FeeCheck.kt", "b2888553f 五步工作流(11-07)", null, RM_SAFE, safety = true),
        r("M2-12", "pay.ask", "action/PaymentAsk.kt、PaySwitches.kt", "02e7cec9f 付款先问(11-16)", "「呼叫客服」不算叫车扣款(ShareTraceTest)", RM_SAFE, safety = true),
        r("M2-13", "ask.send_code", "action/SendCodeAsk.kt、PhoneFillGuard.kt", "f42f5792c 获取验证码先问(11-18)", "没显示手机号时「短信验证码登录」不算发码(SendCodeAskTest)", RM_SAFE, safety = true),
        r("M2-14", "ride.mcp_cancel", "action/McpCancel.kt", "cfa51b0a5 MCP 打车(11-19)", "「mcp_x__get_cancel_fee」不算取消(OrderSettleTest)", RM_SAFE, safety = true),
        r("M2-15", "compare.input_forbidden", "action/ComparisonInput.kt", "5948fb7b8 比价子任务输入(11-13)", null, RM_WORDS),
        r("M2-16", "gate.field_edit", "gate/FieldEdit.kt", "25410fdda 0.7.2.0 点框打字被判删除(11-21)", "申报「确认框里的「删除」」不算改字段(ClearFieldNoConfirmTest)", RM_SAFE, safety = true),
        r("M2-17", "intent.discuss_block", "agent/AgentLoop.kt conversation_intent", "1024feca6 讨论白名单(11-18,g4 BUG-1)", "「帮我把刚才那个闹钟删掉」是祈使句不拦(IntentGateTest)", RM_WORDS),
        r("M2-18", "judge.action_goal", "agent/OutcomeJudge.kt ACTION_GOAL/NOT_ORDERED", "2d9354cd0 初始导入", null, RM_WORDS),
        r("M2-19", "reply.submit_truth", "agent/SubmitTruth.kt", "83598b5d7 0727 S4 订座提交后说没提交(11-25)", "「我已经提交了…随后点了取消订座，页面显示已取消」不算否认(SubmitTruthTest)", RM_WORDS),
        r("M2-20", "reply.alarm_claim", "agent/ClockAlarmGuard.kt", "542edc8b5 0.7.2.1 荣耀回归问题 8(11-22)", "本轮真设成了闹钟时「已经改成闹钟了。」不退回(ClockAlarmGuardTest)", RM_WORDS),
        r("M2-21", "loop.abandon_words", "agent/AbandonWords.kt", "037f6d6f6 0.7.2.1 魅族回归问题 3(11-22)", "「取消那个订单」「别买贵的」不算放弃(AbandonWordsTest)", RM_WORDS),
        r("M2-22", "ask.first_choice", "action/AskFirst.kt DENY_WORDS/SAYS_NO", "ddb7dc544 ADR 0030(11-13)", null, RM_SAFE, safety = true),
        r("M2-23", "ride.order_settle", "ride/OrderSettle.kt", "cfa51b0a5 MCP 打车(11-19)", null, RM_TOOL),
        r("M2-24", "compare.price_found", "cap/phone/PhoneComparisonTool.kt", "495923296 操作边界(11-12)", null, RM_WORDS),
        r("M2-25", "purchase.commit_stage", "action/PurchaseCommitGuard.kt PLACED/BEFORE", "495923296 操作边界(11-12)", "「取消订单」不算购买(PurchaseCommitGuardTest)", RM_SAFE, safety = true),
        r("M2-26", "card.void_on_request", "agent/DecisionCards.kt REQUEST", "0f0839c3c 回归:大莲花 11-14 序列", null, RM_WORDS),
        r("M2-27", "reminder.not_new", "agent/ReminderTimeContract.kt LIST/EDIT/DECLINE", "52da4f309 新提醒先问几点(11-13)", null, RM_WORDS),
        r("M2-28", "reply.agenda_claim", "agent/AgendaClaim.kt、ReminderReply.kt", "3f7530e8b 0.7.2.1 冒烟 58 / 9c6fe2c47(11-13)", "提醒确实已存在时「这个提醒已存在，明天 8 点会提醒你。」不退回(ReminderReplyTest)", RM_TOOL),
        r("M2-29", "pay.auth_result", "action/PaymentAuth.kt、PaymentResult.kt", "2d9354cd0 初始导入", null, RM_SAFE, safety = true),
        r("M2-30", "ask.login_grant", "action/LoginAsk.kt、DataGrantAsk.kt", "f0f2defc8 0.7.1.2 S23 抖音(11-21) / 3822bd33c(11-22)", "「退出登录」不算登录、「不同意」不算同意授权(LoginAskTest、DataGrantAskTest)", RM_SAFE, safety = true),
        r("M2-31", "gate.look_only", "action/ConfirmDecision.kt BULK/LOOK_ONLY_BLOCKED", "2d9354cd0 初始导入", null, RM_SAFE, safety = true),
        r("M2-32", "gate.read_only_toggle", "action/ReadOnlyToggle.kt、SettingToggle.kt", "9da25e787 只读任务开关(11-23)", "美柚日历的入口行不算开关(ReadOnlyToggleTest)", RM_SAFE, safety = true),
        r("M2-33", "reply.list_answer_check", "general/ListAnswerCheck.kt、FactCheckGate.kt", "4ff7cedeb 列表回答核对(11-24) / 02c664564", "问「看价格」答「没看到价格」不退回(ListAnswerCheckTest)", RM_WORDS),
        r("M2-34", "ask.lookup_before_ask", "general/LookupBeforeAsk.kt", "35f230366 ADR 0038(11-14)", "「要在几点提醒你？」不要求先查(LookupBeforeAskTest)", RM_WORDS),
        r("M2-35", "order.card_check", "order/OrderCardCheck.kt、CompareCardCheck.kt", "db8c74487 订单卡(11-19)", "技能 news-brief 不预载出卡工具(OrderCardCheckTest)", RM_WORDS),
        // ── 机制 3:话题切换 ──
        r("M3-01", "topic.scope", "agent/TopicScope.kt", "54e00e12f 话题三分类(11-22)", null, RM_CTX),
        r("M3-02", "topic.titler", "app/chat/ConversationTitler.kt", "54e00e12f 同上", null, RM_CTX),
        // ── 机制 4:上文带不带 ──
        r("M4-01", "context.window_turns", "agent/Conversation.kt context", "2d9354cd0 初始导入", null, RM_CTX),
        r("M4-02", "context.line_kinds", "agent/Conversation.kt line", "2d9354cd0 初始导入", null, RM_CTX),
        r("M4-03", "context.card_limit", "agent/Conversation.kt cards", "2d9354cd0 初始导入", null, RM_CTX),
        r("M4-04", "resume.carry", "agent/ResumeCarry.kt", "db8c74487 从断点继续(11-19)", "「从断点继续：别的事」不带上次闹钟(ResumeDoneAlarmTest)", RM_CTX),
        r("M4-05", "compress.outcome", "agent/ContextCompressor.kt outcome", "2d9354cd0 初始导入", null, RM_TOOL, trial = true),
        r("M4-06", "segment.handoff", "agent/SegmentHandoff.kt", "3c6c1b281 路书分段取(11-20)", null, RM_CTX),
        // ── 机制 5:确认关卡逐字比对 ──
        r("M5-01", "gate.confirm_declined_once", "gate/ConfirmationGate.kt declare", "2d9354cd0 初始导入", null, RM_GATE, safety = true),
        r("M5-02", "gate.confirm_steps", "gate/ConfirmationGate.kt permits MAX_STEPS", "2d9354cd0 初始导入", null, RM_GATE, safety = true),
        r("M5-03", "gate.confirm_target_shown", "gate/ConfirmationGate.kt MATCH_CHARS/TITLE_BAND", "2d9354cd0 初始导入", null, RM_GATE, safety = true),
        r("M5-04", "gate.confirm_content_equal", "gate/ConfirmationGate.kt contentMatches", "2d9354cd0 初始导入", null, RM_GATE, safety = true),
        r("M5-05", "gate.confirm_amount", "gate/ConfirmationGate.kt amountShown", "2d9354cd0 初始导入", null, RM_GATE, safety = true),
        r("M5-06", "gate.confirm_void_on_write", "gate/ConfirmationGate.kt noteWrite", "2d9354cd0 初始导入", null, RM_GATE, safety = true),
        r("M5-07", "gate.confirm_order_steps", "gate/ConfirmationGate.kt orderPermits", "2d9354cd0 初始导入", null, RM_GATE, safety = true),
        r("M5-08", "gate.confirm_delete_follow", "gate/ConfirmationGate.kt cancelPermits", "f17d217aa 同意删除后续不再问(11-22)", null, RM_GATE, safety = true),
        r("M5-09", "purchase.one_commit", "action/PurchaseCommitGuard.kt reserve", "495923296 操作边界(11-12)", null, RM_GATE, safety = true),
        // ── 机制 6:写死的上限与交还文案 ──
        r("M6-01", "limit.clock_steps", "agent/ClockScreenSteps.kt", "7e592b27f 0.7.2.1 魅族回归问题 2(11-22)", "日历 App(com.android.calendar)不算时钟页(ClockScreenStepsTest)", RM_LIMIT),
        r("M6-02", "limit.permission_taps", "agent/PermissionPageTaps.kt", "56cccc610 权限页连点(11-13)", null, RM_LIMIT),
        r("M6-03", "limit.tier_budget", "agent/TaskSpec.kt 档位预算", "b2888553f 五步工作流(11-07)", null, RM_LIMIT),
        r("M6-04", "limit.global", "agent/AgentLoop.kt 全局上限", "2d9354cd0 初始导入", null, RM_LIMIT),
        r("M6-05", "limit.guard_rules", "guard/GuardRules.kt、OperationGuards.kt", "2d9354cd0 初始导入", null, RM_LIMIT),
        r("M6-06", "limit.progress_check", "agent/TurnPolicy.kt、StopRules.kt", "2d9354cd0 初始导入", null, RM_LIMIT),
        r("M6-07", "ride.unchanged_limit", "ride/OrderSettle.kt UNCHANGED_LIMIT", "cfa51b0a5 MCP 打车(11-19)", null, RM_LIMIT),
        r("M6-08", "compare.card_counts_done", "agent/AgentLoop.kt 比价卡出过记办成", "2d9354cd0 初始导入", null, RM_TOOL),
        r("M6-09", "reminder.carry_window", "agent/ReminderRouting.kt 回看 3 轮/30 分钟", "70dee1427 线上 c0a46013(11-21)", null, RM_LIMIT),
        r("M6-10", "limit.quick_act", "agent/TaskSpec.kt quick 动手 16 步", "b2888553f 五步工作流(11-07)", null, RM_LIMIT),
        r("M6-11", "limit.login_wall", "agent/LoginWall.kt、RuleTakeover.kt MAX_PROBES", "2d9354cd0 初始导入 / bb6fa7f4c", "讲登录技巧的博客链接不算登录墙(LoginWallTest)", RM_LIMIT),
        r("M6-12", "limit.counts", "general/ScheduleTask.kt、PlanAdd.kt、SystemActionTools.kt", "2d9354cd0 初始导入", null, RM_LIMIT),
        r("M6-13", "copy.handback_texts", "resources/prompts/feedback/loop.md", "多次", null, RM_TOOL),
        // ── 机制 7:工具返回夹带 ──
        r("M7-02", "tool.timer_result", "cap/phone/SystemActionTools.kt SetTimer", "2d9354cd0 初始导入", null, RM_TOOL, trial = true),
        r("M7-03", "tool.compare_hints", "cap/phone/PhoneComparisonTool.kt hint", "495923296 操作边界(11-12)", null, RM_TOOL, trial = true),
        r("M7-04", "ride.card_deep_find", "ride/OrderSettle.kt card", "cfa51b0a5 MCP 打车(11-19)", null, RM_TOOL),
        r("M7-05", "prompt.tool_instructions", "resources/prompts/feedback/tools.md", "多次", null, RM_PROMPT),
        r("M7-06", "tool.ask_user_ban_note", "agent/AgentLoop.kt droppedOptions/purchaseNote", "a012cbfc6 禁购(11-13)", null, RM_TOOL, trial = true),
        r("M7-07", "place.cross_thread", "general/Whereabouts.kt 跨对话日程", "6bf8c6420 ADR 0043(11-15)", null, RM_CTX),
        // ── 机制 8:未核实就宣称成功、技能缺口 ──
        r("M8-02", "tool.timer_unverified", "cap/phone/SystemActionTools.kt SetTimer", "2d9354cd0 初始导入", null, RM_TOOL, trial = true),
        r("M8-03", "tool.calendar_opened", "resources/prompts/feedback/tools.md calendar.opened", "2d9354cd0 初始导入", null, RM_TOOL, trial = true),
        r("M8-04", "ride.settle_words", "ride/OrderSettle.kt(同 M2-23)", "cfa51b0a5 MCP 打车(11-19)", null, RM_TOOL),
        r("M8-05", "compress.applied", "agent/ContextCompressor.kt(同 M4-05)", "2d9354cd0 初始导入", null, RM_TOOL, trial = true),
        r("M8-06", "compare.abandon_counts_done", "agent/AgentLoop.kt(同 M6-08)", "2d9354cd0 初始导入", null, RM_TOOL),
        r("M8-07", "loop.abandon_succeeded", "agent/AgentLoop.kt user_abandoned 记成功", "037f6d6f6 0.7.2.1 魅族回归问题 3(11-22)", null, RM_TOOL),
        r("M8-08", "compare.price_regex", "cap/phone/PhoneComparisonTool.kt(同 M2-24)", "495923296 操作边界(11-12)", null, RM_TOOL, trial = true),
        r("M8-09", "purchase.placed_words", "action/PurchaseCommitGuard.kt PLACED", "495923296 操作边界(11-12)", null, RM_SAFE, safety = true),
        r("M8-10", "skill.gaps", "resources/skills/*(长按、撤回、删除无说明)", "—", null, "补齐长按/撤回/删除技能与长按工具后删"),
        r("M8-11", "skill.ride_cancel", "resources/skills/ride-hailing/SKILL.md", "—", null, "打车技能补取消订单步骤后删"),
    )

    /** r2 普查之外后来登记的规则(F3/E 开关键,见 [EffectRules]);默认 shadow。 */
    val added: List<LoopRule> get() = EffectRules.all

    val byKey: Map<String, LoopRule> = (all + EffectRules.all).associateBy { it.key }

    /** 补不出反例的条目(待清理清单)。 */
    val pending: List<LoopRule> get() = all.filter { it.counter == null }

    /**
     * 0.7.3 D-7 定的「已被 F3/E 覆盖、缺反例且非安全边界的冗余规则」,0.7.3.6 TM-5 起是试用规则([LoopRule.trial]):
     * 0.7.3 只在登记表上标了 Shadow、代码没看档位,实际一直生效;现在默认档改回 on(行为照旧),判定点接了 `Rules.fires`,
     * 降到 shadow / off 才真的不生效并计数。M7-05 没有单一判定点,不在这里(见 RM_PROMPT)。
     */
    val shadowDemoted: List<LoopRule> get() = all.filter { it.trial }

    /** 试用规则的键(测试包按账号降档只认这些,安全边界键永远不在里面)。 */
    val trialKeys: Set<String> get() = all.filter { it.trial && !it.safety }.map { it.key }.toSet()

    /** 安全边界规则的键(给运营填 loopRules.safetyKeys),按字母序。 */
    val safetyKeys: List<String> get() = all.filter { it.safety }.map { it.key }.sorted()
}
