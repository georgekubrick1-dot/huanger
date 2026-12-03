package ai.xianhuang.agent.core.routebook

import kotlinx.serialization.json.Json

/** 给用户看的一步:[action] 如「点击」「输入」「滑动」「打开 App」,[label] 如「点击『查询』」「输入▢」。 */
data class PreviewStep(val action: String, val label: String)

/**
 * 待用户确认的路书草稿:任务标签(原话,格式类敏感信息已遮盖)、原始控件树([RouteDraft])、逐步预览、达成判定。
 * 去隐私在服务端做;上传后是待分享还是已分享看账号的自动分享开关(后端 docs/routebook-v3-contract.md)。
 * [publishable] 只给预览说一句「办成且够长才会生成路书」,以服务端为准。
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
    /** 没办成时卡在哪;办成的为 null。 */
    val failure: DraftFailure? = null,
    /** 闲晃版本(如 0.7.2.0);null 时不写(服务端从 UA 取)。 */
    val engine: String? = null,
) {
    /** 结局:办成 achieved / 没办成 failed(和 goal.achieved 一致,契约 §2.1)。 */
    val outcome: String get() = if (verdict.achieved) CardWire.ACHIEVED else CardWire.FAILED

    /**
     * 预计服务端会出卡(以服务端返回为准):
     * - 办成且步数够([RoutebookRules.MIN_PUBLISH_STEPS],与服务端同按整条步数算);
     * - 没办成(0.7.2 起也能分享,方案 §3.1):至少 [RoutebookRules.MIN_FAILED_STEPS] 步,写明了卡在哪,
     *   且不是用户主动停止或拒绝的([StuckReason.USER_CANCEL] 不给入口、不计分)。
     */
    val publishable: Boolean get() = if (verdict.achieved) tree.steps.size >= RoutebookRules.MIN_PUBLISH_STEPS
        else failure != null && !failure.userCancel && tree.steps.size >= RoutebookRules.MIN_FAILED_STEPS

    /** 录制的路书:不按点数返点,只计贡献值和开路人积分。 */
    val recorded: Boolean get() = source == RecordedRoute.SOURCE

    /** 上传体。0.7.2 起一律带 outcome(新 App 上传);没办成的带 failure,没写失败点的按 [StuckReason.PAGE_UNKNOWN] 卡在最后一段。 */
    fun body(session: String? = null, device: DraftDevice? = null): DraftBody {
        val fail = if (verdict.achieved) null else failure ?: fallbackFailure()
        return DraftBody(task = task, session = session, goal = SharedGoal(verdict.achieved, verdict.judge), source = source, device = device, tree = tree,
            outcome = outcome, engine = engine, segments = segments?.takeIf { it.isNotEmpty() }, trigger = trigger ?: DraftTrigger.NOW, failure = fail)
    }

    private fun fallbackFailure(): DraftFailure {
        val seg = segments?.lastOrNull { it.result == StepResult.FAILED } ?: segments?.lastOrNull()
        val pkg = seg?.packageName ?: tree.packages.lastOrNull() ?: tree.packages.firstOrNull().orEmpty()
        return DraftFailure(seg?.n ?: 1, StuckReason.PAGE_UNKNOWN, pkg, tree.appVersions[pkg])
    }
}

/** 与服务端一致的常量(routebook-rules.ts / routebook-scrub.ts)。 */
object RoutebookRules {
    /** 上传原始控件树的授权字样(后端 ROUTE_CONSENT_V3)。 */
    const val CONSENT = "route-v3"
    /** 界面步数至少这么多才记成可分享的路线(本机门槛,见 [UiSteps])。 */
    const val MIN_STEPS = 3
    /** 服务端生成路书的默认步数门槛(以服务端 publish.minSteps 为准),只用于预览里的提示。 */
    const val MIN_PUBLISH_STEPS = 6
    /**
     * 拼场景路书的门槛(0721):没有一段单独达到这么多步(按上传的 tree.steps 计)时,才把各段拼成一张场景卡。
     * 对齐服务端发布门槛:后端仓库 routebook-rules.ts「routebook.publishMinSteps(默认 6)」,
     * routebook.service.ts 生成路书时有效步数不到它的不生成、停在候选。和 [MIN_PUBLISH_STEPS] 同值。
     */
    const val SCENE_MIN_SEGMENT_STEPS = MIN_PUBLISH_STEPS
    /** 没办成的分享至少这么多步(服务端 failed 的 publish.minSteps,契约 §2.5)。 */
    const val MIN_FAILED_STEPS = 3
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
