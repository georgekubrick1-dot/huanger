package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.child.ChildPhase
import ai.xianhuang.agent.core.child.ChildResult
import ai.xianhuang.agent.core.child.ComparisonIntent
import ai.xianhuang.agent.core.child.PhoneComparisonRequest
import ai.xianhuang.agent.core.child.PhoneComparisonResult
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.*
import kotlinx.serialization.json.*

internal object PhoneComparisonTool : ParallelAppsTool("phone_parallel_compare", "多应用比价", "question",
    "Specific price or availability to inspect.", ai.xianhuang.agent.core.child.ParallelPurpose.Compare) {
    /** 用户比完说「就用XX」时怎么做:打开、确认是商品页、停住报价再问;没说买就不进规格面板。 */
    const val CHOICE_NOTE = ParallelAppsTool.CHOICE_NOTE
}

/** 几个不同的 App 同时各做一件事(查快递、查配送费、几家同时查同一件事);宿主、规则与比价相同,只是交给子任务的说明是通用的。 */
internal object PhoneParallelRunTool : ParallelAppsTool("phone_parallel_run", "多应用同时办", "task",
    "What to do and read in this app, written out in full.", ai.xianhuang.agent.core.child.ParallelPurpose.General)

/** 一块屏一个 App 同时跑子任务的工具。[field] 是每个目标里写「这块屏做什么」的字段名。 */
/** 告诉用户会员副屏上限的那一句(见 feedback phone.comparison_member_limit)。 */
object ComparisonLimitNote {
    /** [limit]:这次最多同时开的屏数;[compared]:这次比了的平台名;[skipped]:额度不够没比的。 */
    fun line(limit: Int, compared: List<String>, skipped: List<String>): String =
        Feedback.format("phone.comparison_member_limit", "limit" to limit.toString(),
            "compared" to compared.joinToString("、"), "skipped" to skipped.joinToString("、"))

    /** 设备能力(系统版本、低内存、第二块屏建失败过)压小时的那一句:如实说是手机限的,不提升级。 */
    fun device(limit: Int, compared: List<String>, skipped: List<String>): String =
        Feedback.format("phone.comparison_device_limit", "limit" to limit.toString(),
            "compared" to compared.joinToString("、"), "skipped" to skipped.joinToString("、"))

    /** 额度只有一块屏(不能同时比)时的那一句。 */
    fun oneScreen(limit: Int): String = Feedback.format("phone.comparison_member_one_screen", "limit" to limit.toString())
}

private fun JsonObjectBuilder.putSkipped(packages: List<String>) {
    if (packages.isNotEmpty()) put("skipped", JsonArray(packages.map(::JsonPrimitive)))
}

/** 给用户看的平台名:phone_list_apps 记下的 App 名,没有时用包名。 */
private fun label(ctx: ToolContext, packageName: String): String = ctx.evidence.appLabels[packageName] ?: packageName

internal abstract class ParallelAppsTool(name: String, override val label: String, private val field: String, fieldDoc: String,
    private val purpose: ai.xianhuang.agent.core.child.ParallelPurpose) : PhoneTool {
    companion object {
    /** 用户比完说「就用XX」时怎么做:打开、确认是商品页、停住报价再问;没说买就不进规格面板。 */
    const val CHOICE_NOTE = "keptOnParent apps stay on the product page the child last saw. If the user then says 「就用XX」 without saying 买/下单: " +
        "phone_launch_app XX, phone_observe to confirm it is that product's detail page (if not, tap the product name the child recorded; do not press back repeatedly), " +
        "then stop and say 「已打开XX的<商品名>商品页，¥<价格>」 and ask_user what next. Do not pick specs, open the spec panel or tap buy unless the user says 买 or 下单."
    }

    override val verb = Verb.CompareApps
    override val risk = Risk.Read
    override val entry = Entry.Alone
    override val offScreen = true
    override val sandboxCallable = false
    override val def = ToolDef(name, Prompts.tool(name), mapOf(
        "targets" to buildJsonObject {
            put("type", "array"); put("minItems", 2)
            put("description", "One entry per app, at least 2, most important first. How many run at once depends on the screen limit; the rest come back in skipped.")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", JsonObject(mapOf("package" to str("Exact installed app package."), field to str(fieldDoc))))
                put("required", JsonArray(listOf(JsonPrimitive("package"), JsonPrimitive(field))))
                put("additionalProperties", false)
            })
        },
    ), listOf("targets"))

    override fun available(ctx: ToolContext) = ctx.phone.comparisonHost != null && ctx.config.runSpec != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        ctx.parallelComparePending = false
        ctx.parallelPendingTool = null
        val rows = a.o["targets"] as? JsonArray ?: throw ArgError("targets", "at least 2 targets required")
        if (rows.size < 2) throw ArgError("targets", "at least 2 targets required")
        val words = ctx.config.utterances?.asked.orEmpty()
        // 用户这次要做到哪一步(比比看 / 找最便宜的下单);禁购时下单降为比比看。同时办不分档
        val decided = if (purpose == ai.xianhuang.agent.core.child.ParallelPurpose.Compare)
            ComparisonIntent.of(words, ctx.purchaseBan.active) else null
        val ban = ctx.purchaseBan.source.takeIf { ctx.purchaseBan.active }
        val requests = rows.map { row ->
            val o = row as? JsonObject ?: throw ArgError("targets", "each target must be an object")
            val pkg = o["package"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val question = o[field]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (!PACKAGE_NAME_RE.matches(pkg) || question.isBlank() || question.length > 2000) throw ArgError("targets", "valid package and nonempty $field required")
            PhoneComparisonRequest(pkg, question, words, purpose, decided?.intent, ban)
        }
        if (requests.map { it.packageName }.distinct().size != requests.size) throw ArgError("targets", "use distinct applications")
        val host = ctx.phone.comparisonHost!!
        // 同时开几块屏按会员副屏额度和设备能力(ParallelCapability.detect + HuangerAccount.parallelPerk);超出的先不比,如实写 skipped
        val limit = host.screenLimit()
        val max = limit.max
        val ran = if (max != null && requests.size > max) requests.take(max.coerceAtLeast(1)) else requests
        val skipped = requests.drop(ran.size)
        if (ran.size < 2) return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "parallel_limit"); put("executed", false); put("parallel", false)
            put("limit", max ?: ran.size); putSkipped(skipped.map { it.packageName })
            put("message", Feedback.format("phone.comparison_one_screen", "limit" to (max ?: ran.size).toString()))
            if (limit.memberBound) ComparisonLimitNote.oneScreen(max ?: 1).let { put("upgradeNote", it); put(ai.xianhuang.agent.core.child.ComparisonScreenLimit.NOTE_KEY, it) }
            put("recoverable", true); put("counts_as_failure", false)
        })
        val results = host.compare(ctx.config.runSpec!!, ran)
        val started = results.filter { it.notRun == null || PhoneComparisonResult.startedButUnfinished(it.notRun) }
        // 比价按读没读到价判 completed / not_done;同时办(不读价)按子任务本身的结局
        val verdicts = results.map { r -> if (r.notRun != null) null
            else if (decided != null) ComparisonStatus.of(r.child)
            else ComparisonStatus(if (r.finished) ComparisonStatus.COMPLETED else r.child.phase.name.lowercase()) }
        val compared = results.zip(verdicts).filter { it.second?.status == ComparisonStatus.COMPLETED }
        // 比完之后父任务按意图做到哪一步:「比比看」对选中的那一个(参比平台,含子代理失败后主屏补查的平台)加购,加不了收藏;「下单」直接走到下单
        if (decided != null) {
            val pickTargets = if (decided.intent == ComparisonIntent.Compare && (started.isNotEmpty() || ran.size >= 2)) {
                ran.map { it.packageName }.toSet()
            } else {
                compared.map { it.first.packageName }.toSet()
            }
            ctx.comparisonPick = ai.xianhuang.agent.core.action.ComparisonPick(decided.intent, pickTargets)
        }
        return ToolExecution(buildJsonObject {
            put("ok", skipped.isEmpty() && verdicts.all { it?.status == ComparisonStatus.COMPLETED })
            // 真正同时跑的只有各占一块屏的那几个;少于两个就不是并行,不说是
            put("parallel", started.size >= 2)
            max?.let { put("limit", it) }
            putSkipped(skipped.map { it.packageName })
            decided?.let { d ->
                put("intent", d.intent.wire)
                if (d.demoted) put("intentNote", Feedback.format("phone.comparison_intent_demoted", "said" to ctx.purchaseBan.source))
                put("nextStep", Feedback[if (d.intent == ComparisonIntent.Order) "phone.comparison_next_order" else "phone.comparison_next_compare"])
            }
            put("results", JsonArray(results.zip(verdicts).map { (r, v) -> buildJsonObject {
                put("package", r.packageName)
                if (PhoneComparisonResult.startedButUnfinished(r.notRun)) {
                    put("status", r.notRun); put("displayId", r.displayId)
                    if (r.child.text.isNotBlank()) put("result", ai.xianhuang.agent.core.observation.Untrusted.wrap(r.child.text.take(6000)))
                    return@buildJsonObject
                }
                if (r.notRun != null) { put("status", "not_run"); put("reason", r.notRun); return@buildJsonObject }
                put("displayId", r.displayId)
                put("childRunId", r.child.id.value); put("status", v!!.status)
                v.reason?.let { put("reason", it) }
                ai.xianhuang.agent.core.child.ComparisonBlock.of(r.child.text)?.let { put("needsUser", it) }
                if (r.keptOnParent) put("keptOnParent", true)
                put("result", ai.xianhuang.agent.core.observation.Untrusted.wrap(r.child.text.take(6000)))
            } }))
            if (results.any { it.keptOnParent }) put("choiceNote", CHOICE_NOTE)
            if (results.any { it.notRun != null }) put("note", "Some targets were not run or ended with an error (status not_run / timed_out / failed). Tell the user which ones were not finished; do not present them as compared.")
            if (verdicts.any { it != null && it.status != ComparisonStatus.COMPLETED }) put("hint", Feedback.format("phone.comparison_not_done",
                "apps" to results.zip(verdicts).filter { it.second != null && it.second!!.status != ComparisonStatus.COMPLETED }
                    .joinToString(", ") { (r, v) -> "${r.packageName} (${v!!.reason ?: v.status})" }))
            if (results.any { it.notRun == null && ai.xianhuang.agent.core.child.ComparisonBlock.of(it.child.text) != null })
                put("needsUserNote", "A target stopped at login/verification/permission. Tell the user which app needs them to sign in or verify; do not take it over on the extra screen.")
            // 会员副屏额度不够:先比了额度内的几家,一句话告诉用户上限和升级,没比的不能悄悄丢掉、不能说比过
            if (skipped.isNotEmpty()) {
                put("skippedNote", Feedback.format("phone.comparison_skipped", "apps" to skipped.joinToString(", ") { it.packageName }))
                val names = ran.map { label(ctx, it.packageName) } to skipped.map { label(ctx, it.packageName) }
                // 0.6.16 B2:这句由执行层直接发到正文(见 AgentLoop.publishLimitNote),不靠模型转述;会员额度和设备上限都如实说
                val line = if (limit.memberBound) ComparisonLimitNote.line(max!!, names.first, names.second)
                    else ComparisonLimitNote.device(max!!, names.first, names.second)
                if (limit.memberBound) put("upgradeNote", line)
                put(ai.xianhuang.agent.core.child.ComparisonScreenLimit.NOTE_KEY, line)
            }
            if (decided != null && compared.isEmpty()) put("pickNote", "No app returned a price; do not add anything to cart or favorites.")
        })
    }
}

/**
 * 一个比价子任务的结局。[status]:[COMPLETED] 读到了价格;[NOT_DONE] 结束了但一个价格也没读到(或自己说做不成);
 * 被打断、父任务已不在时是 interrupted / unknown。[reason] 是没办成的原因(见 [REASONS]),办成了为 null。
 *
 * 0.6.14 Reno10:京东、拼多多子任务搜索框打不进字、一个价格没读到,交回来的状态却是 completed,父任务把「被拦」当成了结果。
 * 0.6.14 RC1 K12s:京东子任务被登录墙挡住(原文里顺带提到关掉了「安全验证页」、登录框上有「获取验证码」)记成了 verification;
 * 拼多多子任务因模型服务 503 结束,记成了 no_price。
 */
data class ComparisonStatus(val status: String, val reason: String? = null) {
    companion object {
        const val COMPLETED = "completed"
        const val NOT_DONE = "not_done"
        /**
         * 原因:模型服务暂时不可用(上游限流、5xx,不是 App 的问题)、验证(用户要亲手过)、只看不办拦下、登录、步数用完、
         * App 打不开、没读到价格。判时按 [reason] 里的次序,不按这份列表。
         */
        val REASONS = listOf("model_unavailable", "verification", "look_only", "login", "step_limit", "app_unavailable", "no_price")

        fun of(child: ChildResult): ComparisonStatus = when (child.phase) {
            ChildPhase.Interrupted -> ComparisonStatus("interrupted", "interrupted")
            ChildPhase.Unknown, ChildPhase.Running -> ComparisonStatus("unknown", "unknown")
            ChildPhase.Completed, ChildPhase.NotDone -> {
                val text = child.text
                if (child.phase == ChildPhase.Completed && child.failed == null && PRICE.containsMatchIn(text)) ComparisonStatus(COMPLETED)
                else ComparisonStatus(NOT_DONE, reason(text, child.failed))
            }
        }

        /** 落盘的子任务阶段:没读到价格的记 [ChildPhase.NotDone],和交回父任务的 not_done 一致;其余照子任务本身的阶段。 */
        fun phase(child: ChildResult): ChildPhase =
            if (child.phase == ChildPhase.Completed && of(child).status == NOT_DONE) ChildPhase.NotDone else child.phase

        /**
         * 子任务落盘阶段按用途判:比价([ParallelPurpose.Compare])没读到价格记 NotDone;同时办([ParallelPurpose.General],
         * 查距离、看路线……)不看价格,照子任务自己的结局。0.7.2.2 rm:高德查到「362米」没有 ¥,被比价口径判成 notdone,子任务路书没记。
         */
        fun settleFor(purpose: ai.xianhuang.agent.core.child.ParallelPurpose): (ChildResult) -> ChildPhase =
            if (purpose == ai.xianhuang.agent.core.child.ParallelPurpose.Compare) ::phase else { r -> r.phase }

        /**
         * 次序:模型服务出错最先(子任务根本没走完,原文里的别的词都不算数);明确的人机验证(滑块、拼图)其次;
         * 明确的登录墙(必须登录才能看)排在只看不办、泛泛的「安全验证」前面:登录页上也有「获取验证码」,
         * 关掉的开屏安全验证页也会顺带提到(0.6.14 RC1 K12s 京东)。「验证码」单独不算验证。
         */
        fun reason(text: String, failed: FailKind?): String = when {
            failed == FailKind.Model && MODEL_SERVICE.containsMatchIn(text) -> "model_unavailable"
            STRONG_VERIFICATION.containsMatchIn(text) -> "verification"
            LOGIN_WALL.containsMatchIn(text) -> "login"
            // 被本任务自己的限制拦下排在泛泛的登录前:没登录常常只是顺带提到的状态(0.6.14 Reno10 京东子任务)
            LOOK_ONLY.containsMatchIn(text) -> "look_only"
            VERIFICATION.containsMatchIn(text) -> "verification"
            LOGIN.containsMatchIn(text) -> "login"
            failed == FailKind.StepLimit || failed == FailKind.TokenLimit -> "step_limit"
            UNAVAILABLE.containsMatchIn(text) -> "app_unavailable"
            else -> "no_price"
        }

        /** 带金额的价格:¥/￥ 后跟数字,或数字后跟「元」。 */
        private val PRICE = Regex("[¥￥]\\s*\\d|\\d(?:[\\d,]*)(?:\\.\\d+)?\\s*元|(?i)\\b(?:rmb|cny)\\s*\\d")
        /** 子任务因模型服务出错收尾时的原话(StopRules.userReason):5xx、限流、连不上、回复中途断开。 */
        private val MODEL_SERVICE = Regex("模型服务(?:出错|限流|连接失败|暂时不可用)|连接模型服务失败|连不上模型服务|连模型服务一直没回应|模型的回复还没传完|(?i)HTTP 5\\d\\d|model service")
        private val STRONG_VERIFICATION = Regex("人机验证|滑块|拼图|滑动验证|(?i)captcha|slider|puzzle")
        private val VERIFICATION = Regex("安全验证|验证页|(?i)verification")
        private val LOGIN_WALL = Regex("登录墙|必须登录|需要(?:本人|你|您)?(?:亲自)?登录|要求登录|登录拦截|登录后才能|(?i)log ?in wall|requires? (?:a )?log ?in|log ?in (?:is )?required|sign[ -]?in required")
        private val LOGIN = Regex("强制登录|请登录|登录后|先登录|跳到登录|登录页|未登录|(?i)not logged in")
        private val LOOK_ONLY = Regex("只能查看|只看不办|被拦|不能输入|打不进|look_only|(?i)may only look|never type|read-only|only a verified search field|would not accept typed text")
        private val UNAVAILABLE = Regex("没装|未安装|打不开|无法打开|(?i)not installed|could not (?:be )?open")
    }
}
