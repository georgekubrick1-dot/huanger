package ai.xianhuang.agent.core.decision

/**
 * 决策模型用到哪一步:
 * - [Off]:不调用(默认;自配模型的用户、后端没开时也是这样)。
 * - [Shadow]:照常让大模型判断、按大模型的结论走;同时问一次决策模型,只把两边的结论记进运行记录,用来算一致率。
 * - [On]:决策模型有把握([DecisionPolicy.confident])时直接用它的结论,省掉这一次大模型调用;没把握或出错时回落到大模型。
 */
enum class DecisionMode(val wire: String) {
    Off("off"), Shadow("shadow"), On("on");

    companion object {
        /** 存储里的写法(off / shadow / on,不分大小写);认不出为 null。 */
        fun parse(s: String?): DecisionMode? = entries.firstOrNull { it.wire.equals(s?.trim(), ignoreCase = true) }

        /** 两档里较低的一档(关 < 影子 < 启用)。 */
        fun lower(a: DecisionMode, b: DecisionMode): DecisionMode = if (a.ordinal <= b.ordinal) a else b
    }
}

/**
 * 决策模型的模式与「有把握」的门槛,集中在这一处;用到决策模型的地方(闭集判断、路书软回放……)都按它判断,不各写一套阈值。
 */
data class DecisionPolicy(
    /**
     * 整体档位,也是每个场景的上限:开发者选项里的选择,经账号与后端 `enabled` 收窄(见 app 的 `DecisionAccess`)。
     * 某个场景实际用哪一档看 [modeFor]。
     */
    val mode: DecisionMode = DecisionMode.Off,
    /**
     * 后端按场景下发的档位(`/decision/status` 的 `roles`,0.6.12 起)。null 表示后端没下发(老后端):每个场景都用 [mode]。
     * 下发了时:列出的场景用列出的档,没列的用 [roleDefault];App 不认识的场景([KNOWN_ROLES] 之外)一律关。
     */
    val roles: Map<String, DecisionMode>? = null,
    /** [roles] 里没列的已知场景用的档(后端 status 的 `mode`;没下发或认不出时为关)。 */
    val roleDefault: DecisionMode = DecisionMode.Off,
    /** 选择题:最高概率(或后端给的 confidence)至少这么高。 */
    val choiceConfidence: Double = CHOICE_CONFIDENCE,
    /** 选择题:第一与第二的概率差至少这么大。 */
    val choiceMargin: Double = CHOICE_MARGIN,
    /** 是否题:「是」的概率至少这么高才算有把握的「是」,至多 1 − 它才算有把握的「否」。 */
    val noulConfidence: Double = NOUL_CONFIDENCE,
    /** 打分题:最高那一级的概率(或 confidence)至少这么高。 */
    val scoreConfidence: Double = CHOICE_CONFIDENCE,
    /** 启用档:闭集判断最多等决策模型这么久,过了就回落到大模型(见 [ClosedJudgment])。 */
    val onTimeoutMs: Long = ON_TIMEOUT_MS,
    /** 影子档:后台那次请求最多等这么久(不在关键路径上,只防挂住)。 */
    val shadowTimeoutMs: Long = SHADOW_TIMEOUT_MS,
    /**
     * 按调用场景(`role`)另定的选择题门槛,覆盖 [choiceConfidence] / [choiceMargin];没列的场景用默认。
     * 默认只有路书软回放([SOFT_REPLAY])更严:它选的是要在屏幕上执行的动作,离线测评里 0.8 的把握也会选错。
     */
    val roleChoice: Map<String, ChoiceThreshold> = ROLE_CHOICE,
    /**
     * 路书软回放(见 `core/replay/SoftReplay.kt`)开不开,和 [mode] 分开管:关着时启用档不执行、影子档也不问,回放对不上照旧整段交还主模型。
     * 0.6.10 起默认关:真机上触发很少、没采用过,决策模型选错路线时还会多走步数,先不上。
     */
    val softReplay: Boolean = SOFT_REPLAY_ENABLED,
) {
    /** 选择题的门槛:最高概率至少 [confidence],且领先第二名至少 [margin]。 */
    data class ChoiceThreshold(val confidence: Double, val margin: Double)

    /** [role] 场景下选择题用的门槛。 */
    fun choiceThreshold(role: String? = null): ChoiceThreshold =
        role?.let(roleChoice::get) ?: ChoiceThreshold(choiceConfidence, choiceMargin)

    /** 要不要问决策模型(影子或启用):至少有一个场景不是关。 */
    val consults: Boolean get() = mode != DecisionMode.Off && (roles == null || KNOWN_ROLES.any { modeFor(it) != DecisionMode.Off })

    /**
     * [role] 这个场景实际用的档:后端给这个场景的档(见 [roles])与上限 [mode] 取较低的一档。
     * 后端没下发 [roles] 时就是 [mode];App 不认识的场景为关。
     */
    fun modeFor(role: String): DecisionMode {
        val server = when {
            roles == null -> return mode
            role !in KNOWN_ROLES -> DecisionMode.Off
            else -> roles[role] ?: roleDefault
        }
        return DecisionMode.lower(mode, server)
    }

    /** 这个回答够不够有把握;[role] 给了时选择题按那个场景的门槛([roleChoice])。 */
    fun confident(a: DecisionAnswer, role: String? = null): Boolean = when (a.type) {
        DecisionAnswer.Type.Choice -> choiceThreshold(role).let { t -> a.choice != null && a.sureness >= t.confidence && a.margin >= t.margin }
        DecisionAnswer.Type.Noul -> a.pYes?.let { it >= noulConfidence || it <= 1 - noulConfidence } ?: false
        DecisionAnswer.Type.Score -> a.score != null && a.sureness >= scoreConfidence
    }

    /** 是否直接采用这个回答(只在这个场景是 [DecisionMode.On] 且有把握时);否则调用方照旧问大模型。 */
    fun adopt(a: DecisionAnswer, role: String? = null): Boolean = on(role) && confident(a, role)

    /** 一次结果里问的每个问题都有把握时才整体采用(几个问题要一起成立的场合)。 */
    fun adoptAll(r: DecisionResult, role: String? = null): Boolean =
        on(role) && r.answers.isNotEmpty() && r.answers.values.all { confident(it, role) }

    private fun on(role: String?): Boolean = (if (role == null) mode else modeFor(role)) == DecisionMode.On

    companion object {
        const val CHOICE_CONFIDENCE = 0.75
        const val CHOICE_MARGIN = 0.3
        const val NOUL_CONFIDENCE = 0.85
        const val ON_TIMEOUT_MS = 1_500L
        const val SHADOW_TIMEOUT_MS = 5_000L

        /** 路书软回放的调用场景(见 `core/replay/SoftReplay.kt`)。 */
        const val SOFT_REPLAY = "soft_replay"
        /** 软回放选择题的默认门槛(离线测评 2026-11:≥0.9 时准确率约 95%)。 */
        val SOFT_REPLAY_CHOICE = ChoiceThreshold(0.9, 0.4)
        val ROLE_CHOICE: Map<String, ChoiceThreshold> = mapOf(SOFT_REPLAY to SOFT_REPLAY_CHOICE)
        /** 软回放的默认开关(0.6.10 关)。 */
        const val SOFT_REPLAY_ENABLED = false

        /**
         * App 认识、可以按场景开关的调用场景(和后端 `decision.roles` 的名单一致)。新加场景要在这里登记,
         * 否则后端即使下发了档位也按关处理。steer_relation 已在 0.6.12 删除,不在名单里。
         */
        val KNOWN_ROLES: Set<String> = setOf(
            "message_route", "intent_gate", "route_match", "routebook_pick", "topic_shift", SOFT_REPLAY,
        )

        val OFF = DecisionPolicy()

        fun of(mode: DecisionMode) = DecisionPolicy(mode)
    }
}
