package ai.xianhuang.agent.core.lushu

import kotlinx.serialization.json.Json

/** 给用户看的一步:[action] 如「点击」「输入」「滑动」「打开 App」,[label] 如「点击『查询』」「输入▢」。 */
data class PreviewStep(val action: String, val label: String)

/**
 * 待用户确认的路书草稿:任务标签(原话,格式类敏感信息已遮盖)、原始控件树([LushuDraft])、逐步预览、达成判定。
 * 去隐私在服务端做;上传后是待分享还是已分享看账号的自动分享开关(后端 docs/lushu-v3-contract.md)。
 * [publishable] 只给预览说一句「已确认办成,分享后就能发布」,以服务端为准。
 */
data class ShareDraft(
    val task: String,
    val tree: DraftTree,
    val preview: List<PreviewStep>,
    val verdict: GoalVerdict = GoalVerdict.UNJUDGED,
    /** 上传体的来源;普通分享为 null(不写)。 */
    val source: String? = null,
    /** 路线主 App 的显示名(只给界面说话用,不进上传体);读不到为 null。 */
    val app: String? = null,
    /** 大部分步骤只能按画面位置点(游戏、自绘画面):照常分享,预览里提示别人参考时可能点不准。 */
    val blindOnly: Boolean = false,
    /** 分段(0.7.2,契约 §2.2);null 时服务端按 tree 里前台 App 的变化自动切段。 */
    val segments: List<DraftSegment>? = null,
    /** 这次怎么触发的;null 按立即。 */
    val trigger: DraftTrigger? = null,
    /** 闲晃版本(如 0.7.2.0);null 时不写(服务端从 UA 取)。 */
    val engine: String? = null,
) {
    /** 结局:办成 achieved / 没办成 failed(和 goal.achieved 一致,契约 §2.1)。 */
    val outcome: String get() = if (verdict.achieved) CardWire.ACHIEVED else CardWire.FAILED

    /**
     * 预计服务端会出卡(以服务端返回为准):办成就算。0.7.3.9 起本机不设步数门槛(界面上有一步实际操作就是路书,见 [UiSteps.hasUiStep]);
     * 服务端若仍有发布步数门槛(publish.minSteps),分享后照它回的原因显示,本机不再卡。
     * 0.7.2.12 起路书只有开路人,没办成的不分享、不上传(见 LushuShareFlow)。
     */
    val publishable: Boolean get() = verdict.achieved

    /** 录制的路书:不按点数返点,只计贡献值和开路人积分。 */
    val recorded: Boolean get() = source == RecordedLushu.SOURCE

    /** 上传体。0.7.2 起一律带 outcome(新 App 上传);0.7.2.12 起只上传办成的,不再带 failure。 */
    fun body(session: String? = null, device: DraftDevice? = null): DraftBody =
        DraftBody(task = task, session = session, goal = SharedGoal(verdict.achieved, verdict.judge), source = source, device = device, tree = tree,
            outcome = outcome, engine = engine, segments = segments?.takeIf { it.isNotEmpty() }, trigger = trigger ?: DraftTrigger.NOW)
}

/** 与服务端一致的常量(lushu-rules.ts / lushu-scrub.ts)。 */
object LushuRules {
    /**
     * 上传原始控件树的授权字样(后端 LUSHU_CONSENT_V3):随用户协议、隐私政策同意的那一版,没在重新同意弹窗里同意 [CONSENT_V4] 的账号
     * 上传时带它。
     */
    const val CONSENT = "lushu-v3"
    /**
     * 0.7.3.7 的授权版本(K3 办成即上传,短路线只当知识原料、不进广场)。0.7.3.9 起不再记新的 v4,
     * 只为认同意过它的老账号:上传体照实带 v4(见 LushuConsent.uploadVersion),后端仍认。
     */
    const val CONSENT_V4 = "lushu-v4"
    /**
     * 0.7.3.9 起的授权版本:路书不设步数门槛,办成的事只要在 App 界面上有一步实际操作就是路书,开着自动发布时都发到路书广场;
     * 分享的路书经我们验证后才会整理成 App 说明。在重新同意弹窗里同意、或在开启确认框里确认打开自动发布的账号记成它,上传时带它。
     * 后端要先认它(授权白名单)App 才能带它上传,只认 v3、v4 的服务端会把它当没授权拒收。
     */
    const val CONSENT_V5 = "lushu-v5"
    /** 一次分享最多几段(契约 §2.2)。 */
    const val MAX_SEGMENTS = 8
    const val MAX_STEPS = 200
    const val MAX_PACKAGES = 8
    const val TASK_MIN = 2
    const val TASK_MAX = 200
    const val ROLE_MAX = 80
    const val RESOURCE_ID_MAX = 200
    const val BOUNDS_MAX = 4
    const val ORDINAL_MAX = 500
    const val TOOL_MAX = 64
    const val APP_VERSION_MAX = 40

    val PACKAGE = Regex("^[A-Za-z0-9_.]{2,120}$")

    /** 参数里的 x、y(0–999 的整数)换成九宫格词;没有或不合格为 null。与服务器 gridOf 一致。 */
    internal fun gridOf(argsJson: String): String? {
        val o = try { Json.parseToJsonElement(argsJson) as? kotlinx.serialization.json.JsonObject } catch (e: Exception) { null } ?: return null
        fun coord(k: String): Int? = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
            ?.takeIf { it % 1.0 == 0.0 && it in 0.0..999.0 }?.toInt()
        val x = coord("x") ?: return null
        val y = coord("y") ?: return null
        return VisualRules.grid(x, y)
    }
}
