package ai.xianhuang.agent.core.rules

/**
 * F3/E(统一工具返回语义 + 写操作记账对账)的五个开关键,登记进主循环规则登记表。
 * 0.7.2.12 起默认 [Tier.On](写操作评测 vc144 过门槛);服务端 `loopRules.rules` 可按键下发 shadow / off 回退。
 * 不在 r2 普查的 106 条里([LoopRuleRegistry.all] 不变),只并进 [LoopRuleRegistry.byKey]。
 */
internal object EffectRules {
    private const val RM = "已转 on(0.7.2.12,写操作评测 vc144);这几个键只作回退开关保留"

    private fun r(id: String, key: String, where: String, counter: String) =
        LoopRule(id, key, where, "F3E-B0 feat/0732-f3e-b0(12-01)", counter, RM, Tier.On)

    val all: List<LoopRule> = listOf(
        r("F3E-1", "f3.status_text", "tool/ToolDispatcher.kt applyStatus",
            "读工具成功、没写 status 时推成 done_verified,不推成 dispatched(ToolStatusTest)"),
        r("F3E-2", "e.ledger", "tool/ToolDispatcher.kt noteEffect、agent/EffectLedger.kt",
            "读类、导航、被拒(refused)的调用不进账(EffectGateTest)"),
        r("F3E-3", "e.reconcile", "agent/EffectGate.kt beforeAnswer/afterAnswer",
            "交回答前已再读到期望效果的写操作不退回、不加句(EffectGateTest)"),
        r("F3E-4", "e.handback", "agent/EffectLedger.kt handback",
            "没有写操作的任务交还文案三行都是「无」,不编造已做成的(EffectLedgerTest)"),
        r("F3E-5", "e.retire_scene_guards", "agent/AgentLoop.kt 逐场景防误报规则(B5 接)",
            "档位 shadow/off 时旧规则照常生效(施工图 3.7,B5 单测)"),
        // F5 B9 的执行层门禁:只拦不放(无人值守、城市拿不准时不派发下单、预订、付款),默认 on;off / shadow 只作回退开关。
        // 规则键要带点(LoopRuleControls.KEY),拒绝码仍是 city_conflict_unattended
        LoopRule("F5B9-1", CITY_CONFLICT, "action/ActionExecutor.kt cityConflictRefusal", "F5-B9 fix/0732-f5-b9(12-01)",
            "有人在看、城市没冲突、只是进结算这类还没成交的照常派发(WhereaboutsTest)",
            "G 步真机确认开局问城市与执行层拦截口径一致后,随 whereabouts 规则一起评估", Tier.On),
        // 0.7.2.12 电话选 A:用户这次没明说要打电话时,点拨出键先弹卡问;只多问不放,默认 on;off / shadow 只作回退开关
        LoopRule("PHONE-1", CALL_UNASKED, "action/ActionExecutor.kt callHit", "fix/0732-phone-child(12-01)",
            "用户说了「给妈妈打个电话」直接拨;点「发送」不弹卡(PhoneCallAskTest)",
            "G 步真机核实拨出键是直拨还是跳拨号盘后再评估", Tier.On),
        // F-12(0.7.3.5 荣耀回归,产品 12-10 拍板「不记」):别人的联系方式用户没明说要记就不进记忆;只拦不放,默认 on;off / shadow 只作回退开关
        LoopRule("MEM-1", MEMORY_THIRD_PARTY, "memory/ThirdPartyContact.kt", "fix/next-f12-no-third-party-memory(12-10)",
            "用户自己的手机号、开发票的邮箱照记;说了「记住张三电话 138…」的照记(ThirdPartyContactTest)",
            "提取模型换代后评测里不再写出别人的联系方式,且真机回归没有误挡用户自己的资料后再评估", Tier.On),
    )

    /** 别人的联系方式(联系人、收件人的号码、住址)用户没明说要记就不存([ai.xianhuang.agent.core.memory.ThirdPartyContact])。 */
    const val MEMORY_THIRD_PARTY = "memory.third_party_contact"

    /** 用户没明说要打电话时点拨出键先问(先问卡 [ai.xianhuang.agent.core.action.AskFirst.Kind.Call])。 */
    const val CALL_UNASKED = "phone.call_unasked"

    /** 无人值守城市冲突时不派发下单类点按(F5 B9);拒绝码 [ai.xianhuang.agent.core.action.Refusals.CITY_CONFLICT]。 */
    const val CITY_CONFLICT = "gate.city_conflict_unattended"
}
