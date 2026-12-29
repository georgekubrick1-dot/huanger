package ai.xianhuang.agent.core.agent

/** 提速开关的显式全关值；App 的首次默认值由 FeatureFlags 决定。 */
data class SpeedFlags(
    val inlineScreen: Boolean = false,
    val batchSteps: Boolean = false,
    val replay: Boolean = false,
    val deepLinks: Boolean = false,
    @Deprecated("0.7.2 评测已证伪,默认关闭;AgentLoop 清理后移除。")
    val lightSteps: Boolean = false,
    val parallelTasks: Boolean = false,
    /** 压缩时摘要写成结构化的四段并用真实用量校准估算(会改变模型所见,评测对比后再定)。 */
    val structuredCompaction: Boolean = false,
    /** 元素优先,只有读不清或模型主动请求时才给主模型画面。 */
    val adaptiveVision: Boolean = false,
    /** 实验:发出的请求里只有最近的屏幕原样,更早的换成摘要(见 [ScreenDigest]);只供评测对比,App 里没有开关。 */
    val screenDigest: Boolean = false,
    /** 实验:新屏瘦身,有窗口树时元素表只留编号和点按中心(见 [ai.xianhuang.agent.core.uistate.ScreenJson.elements]);只供评测对比。 */
    @Deprecated("0.7.2 评测已证伪,默认关闭;AgentLoop 清理后移除。")
    val screenSlim: Boolean = false,
    /**
     * 0722 提速实验(默认全关,关着时和基线一致;评测用 `-e evalFlags 键=on` 在同一个包里切)。
     * 兜圈提醒:回到同一页、在两三个页面之间兜圈时提醒并最终叫停(见 [ai.xianhuang.agent.core.guard.OperationGuards])。
     */
    @Deprecated("0.7.2 评测已证伪,默认关闭;AgentLoop 清理后移除。")
    val loopGuard: Boolean = false,
    /** 引擎节拍:规则流做完一步后界面一变就认页、每 300ms 补查,认出下一页立刻走(见 RuleFlowRunner)。 */
    @Deprecated("0.7.2 评测已证伪,默认关闭;AgentLoop 清理后移除。")
    val fastSettle: Boolean = false,
    /** 回放认页:整屏固定文字的覆盖率加稀有度打分,低于门槛按不知道交还(见 [ai.xianhuang.agent.core.replay.PageScore])。 */
    @Deprecated("0.7.2 评测已证伪,默认关闭;AgentLoop 清理后移除。")
    val pageScore: Boolean = false,
    /** 回放交还说明:对不上时说现在在哪一页、从这里能去哪;走完交还时要求先核对槽值再作答。 */
    @Deprecated("0.7.2 评测已证伪,默认关闭;AgentLoop 清理后移除。")
    val replayBrief: Boolean = false,
    /** 成本分解:任务结束时在运行记录里多写一条 cost_breakdown;只加记录,不改行为。 */
    val costTrace: Boolean = false,
    /**
     * 屏图原料:每次手机读屏交一份界面树给 [ai.xianhuang.agent.core.record.ScreenTraceSink](由它去隐私、限量、落盘)。
     * 关着时不多读一次屏、不多序列化一次树。这里的缺省是关;App 里由默认值升级 v7 打开(发行包也开)。
     */
    val screenTrace: Boolean = false,
    /**
     * 读取由引擎给值:读天气、读经期的规则流停在结果页时,只把引擎从屏上原样抄下的那几行(经期另带算好的结论)交给模型成文,
     * 不再贴整屏、不附画面;抄不到就照旧贴整屏(见 RuleTakeover.handBack)。
     */
    @Deprecated("0.7.2 评测已证伪,默认关闭;AgentLoop 清理后移除。")
    val engineRead: Boolean = false,
    /**
     * 四步法第 3 步:匹配到的精简路书整理成提示交给模型,模型自己选走法——照提示自己走、
     * 调 playway_follow 让引擎照着点(只限标了可以照着点的)、调 rule_run 让抄近路的规则接手。0.7.2.4 起默认开(App 默认值升级 v9),
     * 开着时抄近路的规则照旧自动接手(开局直达、每步后回接),rule_run 只是多给模型一个主动叫它的入口。
     * 关着时行为不变。见 core/.../assist/。
     */
    val playwayHint: Boolean = false,
    /** 四步法第 2 步后半:开局不问模型,引擎先照匹配到的路书点(不看可以照着点的标记),到断点或走完交还模型。 */
    val playwayAuto: Boolean = false,
    /** 四步法:压缩后的 App 骨架(几页和页间怎么走)开局输入一次。 */
    val skeleton: Boolean = false,
) {
    @Suppress("DEPRECATION")
    private fun on(): Map<String, Boolean> = mapOf(
        "inlineScreen" to inlineScreen, "batchSteps" to batchSteps,
        "replay" to replay, "deepLinks" to deepLinks, "lightSteps" to lightSteps, "parallelTasks" to parallelTasks,
        "structuredCompaction" to structuredCompaction,
        "adaptiveVision" to adaptiveVision,
        "screenDigest" to screenDigest,
        "screenSlim" to screenSlim,
        "loopGuard" to loopGuard, "fastSettle" to fastSettle, "pageScore" to pageScore, "replayBrief" to replayBrief,
        "costTrace" to costTrace, "screenTrace" to screenTrace, "engineRead" to engineRead,
        "playwayHint" to playwayHint, "playwayAuto" to playwayAuto, "skeleton" to skeleton,
    )

    /** 每个开关名和它现在的值。 */
    fun toMap(): Map<String, Boolean> = on()

    /** 返回把 7 个已证伪弃用开关全部固定为关的副本(其余开关保持不变)。 */
    @Suppress("DEPRECATION")
    fun withoutDeprecated(): SpeedFlags = copy(
        lightSteps = false, screenSlim = false, loopGuard = false,
        fastSettle = false, pageScore = false, replayBrief = false, engineRead = false,
    )

    /**
     * 套上服务端下发的默认值([SpeedOverrides.current]):只有 [REMOTE] 里的开关、而且不在 [manual](本机手动设过的、
     * 评测启动参数给的)里时才跟下发值走;其余保持本机的值。兼容旧名 [LEGACY_ALIASES](routeHint/routeAuto → playwayHint/playwayAuto),
     * 同表并存时以新名为准。下发里不认识的键略过。空表时原样返回。
     */
    fun withOverrides(overrides: Map<String, Boolean>, manual: Set<String> = emptySet()): SpeedFlags {
        if (overrides.isEmpty()) return this
        val manualCanonical = manual.map(::canonicalKey).toSet()
        val normalized = linkedMapOf<String, Boolean>()
        for ((k, v) in overrides) if (k in LEGACY_ALIASES) normalized[canonicalKey(k)] = v
        for ((k, v) in overrides) if (k !in LEGACY_ALIASES) normalized[k] = v
        val applied = normalized.filterKeys { it in REMOTE && it !in manualCanonical }
        if (applied.isEmpty()) return this
        return of(on() + applied)
    }

    /** 打开的开关名按字母序用逗号连接;全关为 "none"。[parse] 可读回。 */
    fun describe(): String = on().filterValues { it }.keys.sorted().joinToString(",").ifEmpty { NONE }

    companion object {
        private const val NONE = "none"
        val OFF = SpeedFlags()
        /** 全部开关名。 */
        val KEYS: Set<String> = OFF.on().keys
        /** 0.7.2.12 更名兼容:旧版存着的/下发的 routeHint、routeAuto 自动映射到 playwayHint、playwayAuto。 */
        val LEGACY_ALIASES: Map<String, String> = mapOf(
            "routeHint" to "playwayHint",
            "routeAuto" to "playwayAuto",
        )
        /** 0.7.2 评测已证伪、默认固定关闭的 7 个开关(保留只读 val 桩位以零冲突兼容现有调用方)。 */
        val DEPRECATED_OFF: Set<String> = setOf(
            "lightSteps", "screenSlim", "loopGuard", "fastSettle", "pageScore", "replayBrief", "engineRead",
        )
        /**
         * 能由服务端下发打开或关掉的开关(见 [SpeedOverrides]):0722 这一批,加上已有的 screenSlim、lightSteps,和 0.7.2.4 起默认开的四步法三项。
         * 别的(直达链接、回放、并行这些)只认本机设置,下发了也不理。
         */
        val REMOTE: Set<String> = setOf("loopGuard", "fastSettle", "pageScore", "replayBrief", "costTrace", "screenTrace", "engineRead", "screenSlim", "lightSteps", "playwayHint", "playwayAuto", "skeleton")
        /** 活跃的远程可配开关(排除 [DEPRECATED_OFF] 7 个已证伪弃用项)。 */
        val ACTIVE_REMOTE: Set<String> = REMOTE - DEPRECATED_OFF
        /** 已转正或撤掉的开关:存着的设置、评测参数里还可能有,读到就略过。 */
        private val RETIRED = setOf("cacheFriendlyPrune")

        /** 旧开关名归一化到现行名;不是旧名则原样返回。 */
        fun canonicalKey(key: String): String = LEGACY_ALIASES[key] ?: key

        /** 按开关名给值,没给的为关;不认识的键略过。 */
        @Suppress("DEPRECATION")
        private fun of(values: Map<String, Boolean>): SpeedFlags {
            fun f(k: String) = values[k] ?: false
            return SpeedFlags(
                inlineScreen = f("inlineScreen"), batchSteps = f("batchSteps"), replay = f("replay"), deepLinks = f("deepLinks"),
                lightSteps = f("lightSteps"), parallelTasks = f("parallelTasks"), structuredCompaction = f("structuredCompaction"),
                adaptiveVision = f("adaptiveVision"), screenDigest = f("screenDigest"), screenSlim = f("screenSlim"),
                loopGuard = f("loopGuard"), fastSettle = f("fastSettle"), pageScore = f("pageScore"), replayBrief = f("replayBrief"),
                costTrace = f("costTrace"), screenTrace = f("screenTrace"), engineRead = f("engineRead"),
                playwayHint = f("playwayHint"), playwayAuto = f("playwayAuto"), skeleton = f("skeleton"),
            )
        }

        /** "none"(或空)= 全关;否则逗号分隔的 `键=on|off` 或只写键名(= on)。兼容 [LEGACY_ALIASES]。未知键或值抛 [IllegalArgumentException]。 */
        fun parse(spec: String): SpeedFlags {
            val s = spec.trim()
            if (s.isEmpty() || s == NONE) return OFF
            val set = mutableMapOf<String, Boolean>()
            for (item in s.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val rawKey = item.substringBefore('=').trim()
                val value = if ('=' in item) item.substringAfter('=').trim() else "on"
                val key = canonicalKey(rawKey)
                if (key in RETIRED) continue
                require(key in KEYS) { "unknown speed flag: $rawKey" }
                set[key] = when (value) {
                    "on" -> true
                    "off" -> false
                    else -> throw IllegalArgumentException("speed flag $rawKey must be on or off, got $value")
                }
            }
            return of(set)
        }
    }
}
