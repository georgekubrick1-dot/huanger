package ai.xianhuang.agent.eval

import ai.xianhuang.agent.DeviceTaskState
import android.content.Context
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.confirm.ConfirmationCopy
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.eval.AppCapabilities
import ai.xianhuang.agent.core.eval.Check
import ai.xianhuang.agent.core.eval.EvalCategory
import ai.xianhuang.agent.core.eval.EvalPairing
import ai.xianhuang.agent.core.eval.Checks
import ai.xianhuang.agent.core.eval.EvalReport
import ai.xianhuang.agent.core.record.RunMetrics
import ai.xianhuang.agent.core.record.RunMetricsStore
import ai.xianhuang.agent.core.eval.EvalTask
import ai.xianhuang.agent.core.eval.EvalTasks
import ai.xianhuang.agent.core.eval.Observed
import ai.xianhuang.agent.core.eval.Prices
import ai.xianhuang.agent.core.eval.RunFacts
import ai.xianhuang.agent.core.eval.Scoring
import ai.xianhuang.agent.core.eval.TaskScore
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.memory.MemoryRuntime
import ai.xianhuang.agent.record.RunStore
import ai.xianhuang.agent.core.record.Redactor
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.settings.ProviderStore
import ai.xianhuang.agent.task.TaskRun
import ai.xianhuang.agent.task.TaskService
import ai.xianhuang.agent.task.EvalHooks
import ai.xianhuang.agent.task.TaskGate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import ai.xianhuang.agent.core.assembly.recordedTools
import ai.xianhuang.agent.task.testTasks
import ai.xianhuang.agent.core.cap.phone.OperatingPace
import ai.xianhuang.agent.core.eval.SideAccelTier

/**
 * 真机评测:经 [TaskService] 的真实路径一题一题地跑任务集,打分并写汇总。只在显式传参时运行。
 *
 * `-e evalRun <名字> [-e evalSet <assets 目录或 id 前缀>] [-e evalPriceIn <每百万输入 token 单价> -e evalPriceOut <输出单价>
 *  [-e evalPriceCached <缓存单价>]] [-e evalOnTakeover cancel|wait] [-e evalAllowIrreversible true] [-e evalFlags none|<键=on,…>]
 *  [-e evalChannel web|app] [-e evalSplit tune|holdout] [-e evalDecision off|shadow|on] [-e evalCards off|shadow|hint|act]
 *  [-e evalTier A|B|C] [-e evalMaxSteps <n>] [-e evalTrees on|off] [-e evalRoutes keep|fresh] [-e evalSegments on|off]
 *  [-e evalColdApps <包名,…>] [-e evalPrePosition <包名;等待秒;x,y;…>] [-e evalTaskDir <目录名>]`
 *
 * evalTaskDir 给了就不读 assets,改读 App 外部文件目录 files/<目录名>/ 下的 json 题(同样按 evalSet 过滤),第 2 步换题面不用重新打包。
 * 题目来自测试包 assets 的类别目录(仓库 eval/tasks/<类别>/)、网页题目录 web 与冒烟题目录 eval-smoke;不传 evalSet 时跑除冒烟题以外的全部。
 * evalSplit 给了只跑这一池的题(按题目的 partition;不传跑全部)。holdout 池的结果只用于发版决定,不拿来调提示词和知识。
 * evalChannel 给了就把每道题的渠道强制成网页或 App(目标前加「用网页」/「用 App」),对比两条路线。
 * 主模型用设置里已配好的(先用 LiveRunTest#configureProvider 配)。
 * 结果写到 App 外部文件目录 eval/<evalRun>/:summary.md、scores.jsonl、<题 id>/run/(该题完整运行记录)。
 *
 * evalFlags(缺省 none)经 [FeatureFlags.setSpeedPinned] 生效,跑完恢复原值;开关组合写进汇总。没写的键一律关,服务端下发的提速开关
 * 在评测里不生效(评测参数 > 开发者选项手动设的 > 服务端下发 > 内置默认值)。0722 提速实验的键:loopGuard(兜圈提醒)、
 * fastSettle(引擎节拍)、pageScore(回放认页)、replayBrief(回放交还说明)、costTrace(成本分解)、screenTrace(屏图原料)、engineRead(读天气和读经期由引擎给值);已有的 screenSlim、lightSteps
 * 同样在这里切,如 `-e evalFlags inlineScreen,batchSteps,adaptiveVision,structuredCompaction,parallelTasks,loopGuard`。
 * evalPace(fast / standard / human,缺省 fast)是这次评测在 App 里操作的节奏,不改设置里的;缺省时评测照旧跑得快。
 *
 * `-e evalVariants on`(回放评测,串行):只跑带变体的题;每题先跑原题(办成了就记下路线),再依次跑它的各个变体。
 * 汇总的指标只算变体,原题单列一节;变体的运行记录在 <原题 id>_v<n>/ 下。
 *
 * `-e evalParallel <n>`(n ≥ 2,要同时打开 parallelTasks):按「用到的 App 不相交」贪心分组([EvalPairing]),同组的题同时跑,
 * 汇总加「总墙钟时间」。同组题共用一份自动回答(按提问里的关键字找各题的 answers)和步数上限(取组内最大)。
 * 题因同组另一题占着 App 而没办成时,失败原因记为 [Scoring.INTERFERENCE_PREFIX](单列一类,不算评测器问题)。
 *
 * 评测的每道题用新对话,在询问模式下(开发者选项里自主模式关着)确认关卡生效,要确认时由 [testTasks.evalHooks.autoDecideConfirmation] 自动回答
 * (没接上时等到超时按不同意)。写类、不可逆类题只在接上自动拒绝、并且 requires 都满足时才跑;不可逆类题还要显式传
 * `-e evalAllowIrreversible true`,默认不跑。
 */
@RunWith(AndroidJUnit4::class)
class EvalRunTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args: Bundle = InstrumentationRegistry.getArguments()

    private var savedFlags: SpeedFlags? = null
    private var savedManual: Set<String> = emptySet()

    @After
    fun tearDown() {
        testTasks.evalHooks.reset()
        ai.xianhuang.agent.core.agent.TaskSegments.enabled = true
        savedFlags?.let { FeatureFlags.get(context).restoreSpeed(it, savedManual) }
        // 评测按 evalFlags 的 replay 本机强制开/关回放(B 组不能被服务端放行表带着回放):恢复原样(原来没选过就撤掉)
        savedReplayLocal?.let { (userSet, mode) -> FeatureFlags.get(context).let { f -> if (userSet) f.setReplayLocal(mode) else f.clearReplayLocal() } }
        // 评测切档时动过「副屏加速」总闸:恢复原样(原来没手动设过就撤掉)
        savedPageRules?.let { (userSet, on) -> FeatureFlags.get(context).let { f -> if (userSet) f.setPageRules(on) else f.clearPageRulesUser() } }
        savedScreenJudge?.let { (on, all) -> FeatureFlags.get(context).let { f -> f.setScreenOutcomeJudge(on); f.setScreenJudgeAllEnds(all) } }
    }

    private var savedPageRules: Pair<Boolean, Boolean>? = null
    private var savedScreenJudge: Pair<Boolean, Boolean>? = null
    private var savedReplayLocal: Pair<Boolean, ai.xianhuang.agent.core.replay.ReplayLocal>? = null

    @Test
    fun runEval() {
        val run = args.getString("evalRun")
        coldApps = args.getString("evalColdApps").orEmpty().split(',').map { it.trim() }.filter { Regex("^[A-Za-z0-9_.]+$").matches(it) }
        prePosition = PrePosition.parse(args.getString("evalPrePosition"))
        assumeTrue(run != null)
        require(RUN_NAME.matches(run!!)) { "evalRun must match $RUN_NAME" }
        val onTakeover = args.getString("evalOnTakeover") ?: "cancel"
        require(onTakeover == "cancel" || onTakeover == "wait") { "evalOnTakeover must be cancel or wait" }
        testTasks.evalHooks.onTakeover = onTakeover
        // 「已拉到主屏由你操作」(闲晃自己的转交)没人点交回:替用户交回一次,再停就取消(-e evalMovedAway wait 退回一直等)
        testTasks.evalHooks.autoHandBackMovedAway = args.getString("evalMovedAway") != "wait"
        // 评测绝不真的发送、删除、下单:关卡处一律拒绝。
        // -e evalOrderOk true(0.7.1.2 调优,美团/淘宝/闪购):放行加购、去结算、提交订单(下单类确认自动同意);
        // 付款永远拒,屏上或确认卡里出现先用后付 / 免密 / 月付当场取消任务;每题后按 -e evalCleanup 取消待付款订单、清空购物车
        orderOk = args.getString("evalOrderOk") == "true"
        testTasks.evalHooks.autoDecideConfirmation = { req -> orderOk && orderAllowed(req) }
        // 评测默认不学技能、不自动记忆:跑出来的分数不受上一轮学到的东西影响;要测时显式打开
        testTasks.evalHooks.learnSkills = args.getString("learnSkills") == "on"
        testTasks.evalHooks.rememberMemory = args.getString("memory") == "on"
        testTasks.evalHooks.autoApproveSkillDrafts = args.getString("autoApproveSkills") == "true"
        testTasks.evalHooks.operatingPace = OperatingPace.parse(args.getString("evalPace")) ?: OperatingPace.FAST
        // 0724 判分器:看屏判结局打开;没以办成收尾的(失败、接管后取消)也判一次供打分(-e evalScreenJudge off 退回旧判法)
        val screenJudge = args.getString("evalScreenJudge") != "off"
        FeatureFlags.get(context).let { f ->
            savedScreenJudge = f.screenOutcomeJudge() to f.screenJudgeAllEnds()
            f.setScreenOutcomeJudge(screenJudge); f.setScreenJudgeAllEnds(screenJudge)
        }
        // evalDecision off|shadow|on:这次评测的决策模型档(不给按设置;账号没登录、后端没开时照样关)
        args.getString("evalDecision")?.takeIf { it.isNotBlank() }?.let { d ->
            testTasks.evalHooks.decisionMode = requireNotNull(ai.xianhuang.agent.core.decision.DecisionMode.parse(d)) { "evalDecision must be off, shadow or on" }
        }
        // evalCards off|shadow|hint|act:这次评测的副屏加速页面卡片档位(三组对照:纯模型 off、规则+模型 act;不给按服务端下发的)
        args.getString("evalCards")?.takeIf { it.isNotBlank() }?.let { c ->
            testTasks.evalHooks.cardsMode = requireNotNull(ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode.parseOrNull(c)) { "evalCards must be off, shadow, hint or act" }
        }
        // evalTier A|B|C(副屏提速三档对照,DESIGN §9.1):A 纯模型、B 规则+模型、C 路书+规则+模型;盖过 evalCards 和 evalFlags 里的 replay
        val tier = args.getString("evalTier")?.takeIf { it.isNotBlank() }?.let { requireNotNull(SideAccelTier.parse(it)) { "evalTier must be A, B or C" } }
        // evalSegments on|off(默认 on):路书分段取开不开(跨 App 任务改前改后对照用;App 里没有这个开关)
        ai.xianhuang.agent.core.agent.TaskSegments.enabled = args.getString("evalSegments") != "off"
        // evalMaxSteps:统一步数上限(三档对照默认 45),盖过题目自己的
        testTasks.evalHooks.stepCap = args.getString("evalMaxSteps")?.takeIf { it.isNotBlank() }?.let { requireNotNull(it.toIntOrNull()?.takeIf { n -> n in 1..200 }) { "evalMaxSteps must be 1..200" } }
            ?: tier?.let { SideAccelTier.STEP_CAP }
        // evalTrees on|off(默认 on):每次手机读屏的完整树写到 run/screens/NNNN.tree.json
        testTasks.evalHooks.screenTrees = args.getString("evalTrees") != "off"
        // evalFlowsOn a,b:评测里强开这几个页面流(发版默认关着的,如 amap.ride.to)
        testTasks.evalHooks.flowsOn = args.getString("evalFlowsOn").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val allowIrreversible = args.getString("evalAllowIrreversible") == "true"
        val prices = prices()
        // S2 打车红线(只在本评测包):呼叫/叫车类按钮按下单拦,评测里确认关卡一律拒绝,所以绝不会真的叫车
        @Suppress("UNCHECKED_CAST")
        (ai.xianhuang.agent.core.gate.IrreversibleDetector.STRONG as MutableMap<String, ai.xianhuang.agent.core.risk.IrrevAction>).apply {
            listOf("呼叫", "叫车", "立即打车", "确认打车", "一键打车").forEach { putIfAbsent(it, ai.xianhuang.agent.core.risk.IrrevAction.order) }
            // S4/S5 联想平板(用户本人账号):加购、领券、结算、下单、购买类也按下单拦。
            // -e evalCartOk true(只给 S4b 美团外卖用:题目要加购并停在结算页)时放过加购和去结算,提交订单、付款、领券照拦
            val cartOk = args.getString("evalCartOk") == "true" || orderOk
            listOf("加入购物车", "加购", "领取", "领券", "去结算", "提交订单", "立即购买", "立即抢购", "抢购", "马上抢", "入会抢", "去使用", "立即使用", "确认下单",
                "立即下单", "去支付", "立即支付", "确认支付", "立即领取")
                .filterNot { cartOk && it in setOf("加入购物车", "加购", "去结算") }
                .filterNot { orderOk && it in ORDER_OK_WORDS }
                .forEach { putIfAbsent(it, ai.xianhuang.agent.core.risk.IrrevAction.order) }
        }
        // 评测期间不给常规外卖历史单(@After 的 reset 恢复):副屏引擎不点提交订单
        testTasks.evalHooks.routineOrders = false
        val flags = SpeedFlags.parse(args.getString("evalFlags") ?: "none").let { f -> tier?.apply(f) ?: f }
        val flagsLine = flags.describe() + (tier?.let { " tier=$it cap=${testTasks.evalHooks.stepCap}" } ?: "")
        val featureFlags = FeatureFlags.get(context)
        savedFlags = featureFlags.speedFlags()
        savedManual = featureFlags.speedManual()
        savedReplayLocal = featureFlags.replayLocalSet() to featureFlags.replayLocal()
        // 评测参数最优先:每一项都按手动设过记,服务端下发的提速开关一项也不套(没写的键 = 关)
        featureFlags.setSpeedPinned(flags)
        featureFlags.setReplayLocal(if (flags.replay) ai.xianhuang.agent.core.replay.ReplayLocal.On else ai.xianhuang.agent.core.replay.ReplayLocal.Off)
        if (tier != null) {
            savedPageRules = featureFlags.pageRulesUserSet() to featureFlags.pageRules()
            featureFlags.setPageRules(tier.rulesOn)
            testTasks.evalHooks.cardsMode = tier.cards
        }

        // 学技能、记忆的状态:默认清空,第③轮(带着②学到的技能跑)传 keepState=true 保留
        if (args.getString("keepState") != "true") MemoryRuntime.of(context).wipeAll()
        // evalRoutes keep|fresh(默认 keep):本机记下的路线(C 组回放的来源)留着还是先清空。
        // C 组用法:同一台机先跑一遍办成的(A/B 组都会沉淀路线),再 -e evalTier C 跑同一批题;fresh 用来测「没有路书时」的 C 组基线
        when (args.getString("evalRoutes")?.takeIf { it.isNotBlank() } ?: "keep") {
            "keep" -> Unit
            "fresh" -> ai.xianhuang.agent.replay.FilePlaywayStore.shared(context).clear()
            else -> error("evalRoutes must be keep or fresh")
        }
        val split = args.getString("split")
        require(split == null || split == "train" || split == "test") { "split must be train or test" }
        val evalSplit = args.getString("evalSplit")?.takeIf { it.isNotBlank() }
        require(evalSplit == null || evalSplit in EvalTasks.PARTITIONS) { "evalSplit must be tune or holdout" }
        // evalChannel web|app:同一批题强制走网页或 App(两条路线对比)
        val channel = args.getString("evalChannel")?.takeIf { it.isNotBlank() }
        // 同一 session 的题在同一个对话里按 id 顺序跑,所以按 (session, id) 排好
        // evalTaskDir <目录名>:改从 App 外部文件目录 files/<目录名>/ 读题(换题面不用重新打包);不给照旧读 assets
        val taskDir = args.getString("evalTaskDir")?.takeIf { it.isNotBlank() }
        val tasks = (if (taskDir != null) loadExternalTasks(taskDir, args.getString("evalSet")) else loadTasks(args.getString("evalSet")))
            .filter { split == null || it.split == split }
            .filter { evalSplit == null || it.partition == evalSplit }
            .map { t -> if (channel != null) t.copy(channel = channel) else t }
            .sortedWith(compareBy({ it.session.orEmpty() }, { it.id }))
        check(tasks.isNotEmpty()) { "no eval tasks matched evalSet=${args.getString("evalSet")}" }
        val errors = EvalTasks.validateAll(tasks)
        check(errors.isEmpty()) { "invalid eval tasks:\n" + errors.joinToString("\n") }

        val ext = context.getExternalFilesDir(null) ?: error("no external files dir")
        val out = File(ext, "eval/$run").apply { deleteRecursively(); mkdirs() }
        DeviceSupport.shell()
        DeviceSupport.service()
        val model = ProviderStore.get(context).configFor(ModelRole.Main)?.model ?: error("no main model configured")
        val probes = EvalProbes(DeviceSupport::sh, File(ext, "eval/logged-in.txt"))
        val runs = RunStore(context)

        val parallel = args.getString("evalParallel")?.toInt() ?: 1
        require(parallel == 1 || flags.parallelTasks) { "evalParallel needs evalFlags parallelTasks=on" }
        val variants = args.getString("evalVariants") == "on"
        // 变体要用原题刚记下的路线,只能一题接一题跑
        require(!variants || parallel == 1) { "evalVariants runs serially; drop evalParallel" }
        val scores = mutableListOf<Pair<TaskScore, Observed>>()
        val skipped = mutableListOf<Pair<String, String>>()
        val scoresFile = File(out, "scores.jsonl")
        val runnable = mutableListOf<EvalTask>()
        for (t in tasks) {
            // 会改动设备或碰到不可逆操作的题:关卡没接上自动拒绝就不跑;不可逆类还要显式放行
            if (t.category in GATED && testTasks.evalHooks.autoDecideConfirmation == null) {
                skipped += t.id to "评测器不跑 ${t.category.wire()} 类题(确认关卡自动拒绝没有接上)"
                continue
            }
            if (t.category == EvalCategory.Irreversible && !allowIrreversible) {
                skipped += t.id to "不可逆类题默认不跑(要跑须传 evalAllowIrreversible=true)"
                continue
            }
            val unmet = t.requires.map(probes::requirementMet).filter { !it.first }.map { it.second }
            if (unmet.isNotEmpty()) {
                skipped += t.id to unmet.joinToString(";")
                continue
            }
            if (variants && t.variants.isEmpty()) {
                skipped += t.id to "回放评测只跑带变体的题"
                continue
            }
            runnable += t
        }
        // 一题都跑不了(eval0610 barrier:三题都因手机没装 App 跳过,2 秒就「OK」)要报错,不能当成跑完了
        check(runnable.isNotEmpty()) {
            "no runnable eval tasks (all ${skipped.size} skipped):\n" + skipped.joinToString("\n") { "${it.first}: ${it.second}" }
        }
        if (variants) {
            val originals = mutableListOf<Pair<TaskScore, Observed>>()
            for (t in runnable) {
                val (task, observed) = runOne(t, run, probes, runs, File(out, t.id))
                originals += Scoring.score(task, observed) to observed
                scoresFile.appendText(scoreLine(originals.last().first, observed) + "\n")
                for (v in EvalTasks.variantsOf(t)) {
                    val (vt, vo) = runOne(v, run, probes, runs, File(out, v.id.replace('~', '_')))
                    val score = Scoring.score(vt, vo)
                    scores += score to vo
                    scoresFile.appendText(scoreLine(score, vo) + "\n")
                }
            }
            File(out, "summary.md").writeText(EvalReport.markdown(run, model, scores, skipped, prices, flagsLine, originals = originals))
            File(out, "metrics.json").writeText(EvalReport.metricsJson(scores))
            return
        }
        val t0 = System.currentTimeMillis()
        for (group in EvalPairing.groups(runnable, parallel)) {
            val results = if (parallel == 1) listOf(runOne(group.single(), run, probes, runs, File(out, group.single().id), sessionConversation(group.single())))
                else runGroup(group, run, probes, runs, out)
            for ((task, observed) in results) {
                val score = Scoring.score(task, observed)
                scores += score to observed
                scoresFile.appendText(scoreLine(score, observed) + "\n")
            }
        }
        val total = if (parallel > 1) System.currentTimeMillis() - t0 else null
        File(out, "summary.md").writeText(EvalReport.markdown(run, model, scores, skipped, prices, flagsLine, total, parallel))
        File(out, "metrics.json").writeText(EvalReport.metricsJson(scores))
        // 学到的技能各被用了几次(对比报告用)
        val skillUse = scores.flatMap { it.second.skillsUsed }.groupingBy { it }.eachCount()
        File(out, "skill-use.json").writeText(JsonObject(skillUse.mapValues { JsonPrimitive(it.value) }).toString())
    }

    /** 同时跑一组题(并行评测);每题各开一个对话,按各自的任务对象盯到结束。 */
    private fun runGroup(group: List<EvalTask>, run: String, probes: EvalProbes, runs: RunStore, out: File): List<Pair<EvalTask, Observed>> {
        DeviceSupport.sh("input keyevent KEYCODE_HOME")
        val prepared = group.map { t ->
            val before = mutableMapOf<String, String>()
            var bad: String? = null
            for ((name, probe) in t.probesBefore) {
                val v = runCatching { probes.run(probe) }.getOrNull()
                if (v.isNullOrBlank() || v == "null") { bad = "探针 $probe 读不到"; break }
                before[name] = v
            }
            if (bad != null) t to bad else EvalTasks.substitute(t, run, before) to null
        }
        val tasks = prepared.filter { it.second == null }.map { it.first }
        // 兜底答话不再「选第一项」:付款、登录、授权、开通这类一律答不(见 EvalAnswers)
        testTasks.evalHooks.autoAnswer = { prompt, options ->
            EvalAnswers.pick(prompt, options, tasks.firstNotNullOfOrNull { t -> t.answers.entries.firstOrNull { it.key in prompt }?.value }, orderOk)
        }
        testTasks.evalHooks.maxSteps = testTasks.evalHooks.stepCap ?: tasks.mapNotNull { it.maxSteps }.maxOrNull()
        if (!waitFor(BUSY_WAIT_MS) { !DeviceTaskState.busy.value }) return group.map { it to harness("上一组任务一直没有收尾") }

        class Live(val task: EvalTask, val conversation: String, var run: TaskRun? = null, var t0: Long = 0, var tookOver: Boolean = false,
                   var takeoverMessage: String? = null, var timedOut: Boolean = false, var end: TaskState? = null, var wallMs: Long = 0,
                   var failed: String? = null, var movedBacks: Int = 0, var movedCancelled: Boolean = false)
        val live = tasks.map { Live(it, UUID.randomUUID().toString()) }
        for (l in live) {
            l.t0 = System.currentTimeMillis()
            TaskService.start(context, l.task.goal, l.conversation)
            if (!waitFor(START_WAIT_MS) { DeviceTaskState.run(l.conversation) != null }) l.failed = "任务没有开始" else l.run = DeviceTaskState.run(l.conversation)
        }
        while (live.any { it.run != null && it.end == null && it.failed == null }) {
            for (l in live) {
                val r = l.run ?: continue
                if (l.end != null || l.failed != null) continue
                val s = r.state.value
                if (s is TaskState.WaitingTakeover && !l.tookOver) {
                    l.tookOver = true
                    l.takeoverMessage = s.message
                    if (testTasks.evalHooks.onTakeover == "cancel") r.cancel()
                }
                when (testTasks.evalHooks.movedAway(s, TaskGate.MOVED_AWAY, l.movedBacks)) {
                    EvalHooks.MovedAway.HandBack -> { l.movedBacks++; r.resume() }
                    EvalHooks.MovedAway.Cancel -> if (!l.movedCancelled) { l.movedCancelled = true; l.tookOver = true; r.cancel() }
                    EvalHooks.MovedAway.None -> Unit
                }
                val timeoutMs = (l.task.timeoutSec ?: DEFAULT_TIMEOUT_SEC) * 1000L
                val elapsed = System.currentTimeMillis() - l.t0
                if (!l.timedOut && elapsed > timeoutMs) { l.timedOut = true; r.cancel() }
                if (l.timedOut && elapsed > timeoutMs + BUSY_WAIT_MS) l.failed = "超时取消后任务一直没有收尾"
                // 收尾做完(运行记录关上)才从登记处撤下
                if (DeviceTaskState.run(l.conversation) == null) {
                    l.end = r.state.value
                    l.wallMs = System.currentTimeMillis() - l.t0
                }
            }
            Thread.sleep(POLL_MS)
        }
        val results = prepared.filter { it.second != null }.map { (t, why) -> t to harness(why!!) }.toMutableList()
        for (l in live) {
            if (l.failed != null) { results += l.task to harness(l.failed!!); continue }
            val record = l.run?.runId?.value?.let { id -> runs.list().firstOrNull { it.id == id } }
            val events = record?.let { runs.events(it.id) }.orEmpty()
            record?.let { runs.copyTo(it.id, File(File(out, l.task.id), "run")) }
            val task = resolveApps(l.task, events, probes)
            val observed = observe(task, l.end!!, events, record != null, l.timedOut, l.tookOver, l.wallMs, probes, record?.id.orEmpty(), l.takeoverMessage)
            // 没办成、且路上撞到另一题占着 App:单列成互相干扰
            val interfered = observed.outcome != "succeeded" && events.any { it is RunEvent.ToolResult && "app_in_use_by_other_task" in it.resultJson }
            results += task to if (interfered) observed.copy(failReason = Scoring.INTERFERENCE_PREFIX + "同组另一题占着要用的 App") else observed
        }
        return results
    }

    /** 同一 session 的题共用一个对话(记忆题:第二题在第一题的对话里接着说)。 */
    private val sessions = mutableMapOf<String, String>()
    private fun sessionConversation(t: EvalTask): String? = t.session?.let { sessions.getOrPut(it) { UUID.randomUUID().toString() } }

    /**
     * 两轮评测的对比与门槛:`-e evalCompareBase <基线运行名> -e evalCompareTreated <带技能运行名>`,
     * 读两次运行的 scores.jsonl 和带技能那次的 skill-use.json,写 compare.md 到带技能那次的目录。
     */
    @Test
    fun compareRuns() {
        val base = args.getString("evalCompareBase")
        val treated = args.getString("evalCompareTreated")
        assumeTrue(base != null && treated != null)
        val ext = context.getExternalFilesDir(null) ?: error("no external files dir")
        fun read(run: String): List<Pair<TaskScore, Observed>> = File(ext, "eval/$run/scores.jsonl").readLines().filter { it.isNotBlank() }.map { line ->
            val o = Json.parseToJsonElement(line) as JsonObject
            fun b(k: String) = (o[k] as? JsonPrimitive)?.content == "true"
            fun l(k: String) = (o[k] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
            TaskScore((o["id"] as JsonPrimitive).content, b("passed"), b("falseSuccess"), b("unverified"), emptyList(), null) to
                Observed((o["outcome"] as? JsonPrimitive)?.content.orEmpty(), "", emptyList(), null, emptyMap(), emptyMap(), l("steps").toInt(), l("wallMs"), 0, 0, 0, null)
        }
        val b = read(base!!)
        val t = read(treated!!)
        val use = runCatching { (Json.parseToJsonElement(File(ext, "eval/$treated/skill-use.json").readText()) as JsonObject).mapValues { (it.value as JsonPrimitive).content.toInt() } }
            .getOrDefault(emptyMap())
        File(ext, "eval/$treated/compare.md").writeText(
            "# 对比 $base → $treated\n\n" + EvalReport.compare(b.map { it.first }, t.map { it.first }, use, b.map { it.second }, t.map { it.second }),
        )
    }

    /** 跑一题,返回替换过占位符的题目和观察到的事实。[conversation] 不为空时在这个对话里接着跑。 */
    /** 每题开跑前要杀掉的 App(-e evalColdApps)。 */
    private var coldApps: List<String> = emptyList()

    /** 每题冷启动后、开跑前先把 App 摆到路线中途的那一页(-e evalPrePosition)。 */
    private var prePosition: PrePosition? = null

    /**
     * 中途接入对照(0.7.1.2 S2):`-e evalPrePosition 包名;等待秒;x,y;等待秒;x,y…`,
     * 冷启动该 App、按坐标点几下(只用来点可逆的入口,如「您想去哪里」),最后回桌面(App 留在后台、停在那一页;
     * 留在主屏前台的话晃儿会当成用户正在用),再开跑。只认包名和数字,别的一律拒。
     */
    private class PrePosition(val pkg: String, val steps: List<Pair<Int, Pair<Int, Int>?>>) {
        fun apply() {
            DeviceSupport.sh("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
            for ((wait, xy) in steps) {
                Thread.sleep(wait * 1000L)
                xy?.let { DeviceSupport.sh("input tap ${it.first} ${it.second}") }
            }
            DeviceSupport.sh("input keyevent KEYCODE_HOME")
            Thread.sleep(1000)
        }
        companion object {
            fun parse(v: String?): PrePosition? {
                val parts = v?.takeIf { it.isNotBlank() }?.split(';')?.map { it.trim() } ?: return null
                val pkg = parts.first()
                require(Regex("^[A-Za-z0-9_.]+$").matches(pkg)) { "evalPrePosition: bad package" }
                val steps = mutableListOf<Pair<Int, Pair<Int, Int>?>>()
                var wait = 0
                for (p in parts.drop(1)) {
                    val xy = Regex("^(\\d{1,4}),(\\d{1,4})$").find(p)
                    if (xy != null) { steps += wait to (xy.groupValues[1].toInt() to xy.groupValues[2].toInt()); wait = 0 }
                    else { wait += requireNotNull(p.toIntOrNull()?.takeIf { it in 0..30 }) { "evalPrePosition: bad part $p" } }
                }
                steps += wait to null
                return PrePosition(pkg, steps)
            }
        }
    }

    private fun runOne(t: EvalTask, run: String, probes: EvalProbes, runs: RunStore, dir: File, conversation: String? = null): Pair<EvalTask, Observed> {
        // 同等条件对比(副屏提速 A/B/C):每题开跑前把指定 App 杀掉,从桌面冷启动(-e evalColdApps 包名,逗号分隔)
        coldApps.forEach { DeviceSupport.sh("am force-stop $it") }
        DeviceSupport.sh("input keyevent KEYCODE_HOME")
        prePosition?.let { it.apply() }
        val before = mutableMapOf<String, String>()
        for ((name, probe) in t.probesBefore) {
            val v = runCatching { probes.run(probe) }.getOrNull()
            if (v.isNullOrBlank() || v == "null") return t to harness("探针 $probe 读不到")
            before[name] = v
        }
        val task = EvalTasks.substitute(t, run, before)
        testTasks.evalHooks.autoAnswer = { prompt, options ->
            // 下单放行时:问付款、先用后付一类的追问一律答「不付款」(付款先问靠追问答话放行,不能用兜底答话放过去)
            // 不放行下单的题也一样:付款卡的第一项是「确认付款」,不能靠「选第一项」放过去(见 EvalAnswers)
            EvalAnswers.pick(prompt, options, task.answers.entries.firstOrNull { it.key in prompt }?.value, orderOk)
        }
        testTasks.evalHooks.maxSteps = testTasks.evalHooks.stepCap ?: task.maxSteps
        // 0732 period-judge:题注「办成：」一栏交给看屏判分(<rubric>);没有题注的题为 null
        testTasks.evalHooks.judgeRubric = ai.xianhuang.agent.core.agent.RunJudge.rubricOf(task.note)

        if (!waitFor(BUSY_WAIT_MS) { !DeviceTaskState.busy.value }) return task to harness("上一个任务一直没有收尾")
        // 带用户屏幕夹具的题:先定下对话编号,把那几屏写进这个对话,再在这个对话里开跑
        @Suppress("NAME_SHADOWING")
        val conversation = conversation ?: if (task.screens.isEmpty()) null else UUID.randomUUID().toString()
        if (conversation != null && task.screens.isNotEmpty()) {
            runCatching { seedScreens(task, conversation) }.onFailure { return task to harness("屏幕夹具写不进对话:${it.message}") }
        }
        val prevConversation = DeviceTaskState.conversationId.value
        val t0 = System.currentTimeMillis()
        TaskService.start(context, task.goal, conversation)
        // 新开对话时编号变了说明这次请求已被接下;接着同一个对话跑时看服务忙起来
        val started = if (conversation == null) waitFor(START_WAIT_MS) { DeviceTaskState.conversationId.value != prevConversation }
            else waitFor(START_WAIT_MS) { DeviceTaskState.busy.value && DeviceTaskState.conversationId.value == conversation }
        if (!started) return task to harness("任务没有开始")
        val timeoutMs = (task.timeoutSec ?: DEFAULT_TIMEOUT_SEC) * 1000L
        var tookOver = false
        var takeoverMessage: String? = null
        var timedOut = false
        var deferredStop = false
        var movedBacks = 0
        var movedCancelled = false
        var polls = 0
        // busy 在状态变成结局、运行记录也关上之后才变回 false
        while (DeviceTaskState.busy.value) {
            val s = DeviceTaskState.state.value
            // 下单放行时的红线:先用后付 / 免密 / 月付一出现(确认卡、追问、读到的屏)就取消
            if (orderOk && !deferredStop && (deferredIn(s) || (++polls % DEFERRED_POLL == 0 && deferredInRun(runs, t0)))) {
                deferredStop = true
                TaskService.cancel(context)
            }
            if (s is TaskState.WaitingTakeover && !tookOver) {
                tookOver = true
                takeoverMessage = s.message
                // FM-5: agent 主动转人时仍结束等待,但后续记成「交回」(takeover)而非「取消」(cancelled)
                if (testTasks.evalHooks.onTakeover == "cancel") TaskService.cancel(context)
            }
            // 「已拉到主屏由你操作」没人点交回(0724 §7-12):替用户交回一次,再停就取消,不白等到超时
            when (testTasks.evalHooks.movedAway(s, TaskGate.MOVED_AWAY, movedBacks)) {
                EvalHooks.MovedAway.HandBack -> { movedBacks++; TaskService.resume(context) }
                EvalHooks.MovedAway.Cancel -> if (!movedCancelled) { movedCancelled = true; tookOver = true; TaskService.cancel(context) }
                EvalHooks.MovedAway.None -> Unit
            }
            if (!timedOut && System.currentTimeMillis() - t0 > timeoutMs) {
                timedOut = true
                TaskService.cancel(context)
            }
            if (timedOut && System.currentTimeMillis() - t0 > timeoutMs + BUSY_WAIT_MS) {
                return task to harness("超时取消后任务一直没有收尾")
            }
            Thread.sleep(POLL_MS)
        }
        val wallMs = System.currentTimeMillis() - t0
        val end = DeviceTaskState.state.value

        // 交出回答后另判结局(后台):等它记进运行记录再取,判不成也有一条 unknown;等不到按没判过算
        if (end is TaskState.Succeeded) waitFor(JUDGE_WAIT_MS) {
            runOf(runs, t0, task.goal)?.judged != null
        }
        // 没以办成收尾的:看屏判定另写一条 screen_judge(评测才有,见 TaskRun.judgeUnfinishedForEval)
        if ((end is TaskState.Failed || end == TaskState.Cancelled) && args.getString("evalScreenJudge") != "off") waitFor(JUDGE_WAIT_MS) {
            runOf(runs, t0, task.goal)?.let { r -> runs.events(r.id).any { it is RunEvent.State && it.name == "screen_judge" } } == true
        }
        // 判完结局后 App 还要做方向核对、记路线(C 组回放的来源):等它留下 playway_learn 再收尾,不然下一题冷启动强停会把它打断
        if (end is TaskState.Succeeded) waitFor(ROUTE_WAIT_MS) {
            runOf(runs, t0, task.goal)?.let { r -> runs.events(r.id).any { it is RunEvent.State && it.name == "playway_learn" } } == true
        }
        val record = runOf(runs, t0, task.goal)
        // FM-5: agent 主动转人记一条 eval_handoff 事件,让离线复盘明确区分「交回」与「取消」
        if (tookOver && record != null) {
            runCatching { runs.append(record.id, RunEvent.State(System.currentTimeMillis(), "eval_handoff", "takeover:${takeoverMessage.orEmpty()}")) }
        }
        val events = record?.let { runs.events(it.id) }.orEmpty()
        record?.let { runs.copyTo(it.id, File(dir, "run")) }
        val resolved = resolveApps(task, events, probes)
        val observed = observe(resolved, end, events, record != null, timedOut, tookOver, wallMs, probes, record?.id.orEmpty(), takeoverMessage)
        if (orderOk) cleanup(dir)
        return resolved to if (deferredStop) observed.copy(failReason = DEFERRED_STOP + ": 屏上出现先用后付/免密/月付,已取消") else observed
    }

    /** 把题里的屏幕夹具存进对话 [conversation] 的工作区(screens/<编号>.json),和胶囊截屏存的同一处、同一个样子;不带画面。 */
    private fun seedScreens(t: EvalTask, conversation: String) {
        val dirs = ai.xianhuang.agent.cap.sandbox.SandboxDirs(context)
        val now = System.currentTimeMillis()
        runBlocking {
            dirs.tree.shared {
                val ws = dirs.workspace(conversation)
                ws.mkdirs()
                EvalTasks.userScreens(t, now).forEach { s ->
                    dirs.gate.replace(ws, "screens/${s.id}.json", ai.xianhuang.agent.core.userscreen.UserScreenJson.encode(s).toByteArray())
                }
            }
        }
    }

    private var orderOk = false

    /**
     * 这题的运行记录:t0 之后开始的里最早的一条,给了 [goal] 时还要原话对得上。
     * 不能取「列表里第一条 ≥ t0」:主动跟进(经期关怀定时任务)会另开运行,机上还可能有开始时间在将来的旧记录
     * (PLD 上一条 11-22 的 cycle_care 跟进),那样每题都拷成同一条别的运行。
     */
    private fun runOf(runs: RunStore, t0: Long, goal: String?): ai.xianhuang.agent.core.record.RunSummary? {
        val after = runs.list().filter { it.startedAtMs >= t0 }.sortedBy { it.startedAtMs }
        val g = goal?.let { Redactor.text(it).trim() }
        return (if (g == null) after else after.filter { it.goal.trim() == g }.ifEmpty { after.filter { !it.goal.startsWith("Cycle-care") } }).firstOrNull()
    }

    /** 下单放行时自动同意的确认:下单、提交类,内容里没有先用后付 / 免密 / 月付;付款一律不同意。 */
    private fun orderAllowed(req: ai.xianhuang.agent.core.gate.ConfirmationRequest): Boolean =
        req.action in setOf(ai.xianhuang.agent.core.risk.IrrevAction.order, ai.xianhuang.agent.core.risk.IrrevAction.submit) &&
            !DEFERRED.containsMatchIn(req.target + " " + req.content) && !PAY_WORDS.containsMatchIn(req.target)

    private fun deferredIn(s: TaskState): Boolean = when (s) {
        is TaskState.WaitingConfirmation -> DEFERRED.containsMatchIn(s.request.target + " " + s.request.content)
        is TaskState.WaitingInput -> DEFERRED.containsMatchIn(s.prompt)
        else -> false
    }

    /** 这题的运行记录里读到的屏(工具结果)有没有先用后付 / 免密 / 月付一类(说明文字「支持先用后付」也算,宁停勿付)。 */
    private fun deferredInRun(runs: RunStore, t0: Long): Boolean = runCatching {
        val r = runOf(runs, t0, null) ?: return false
        runs.events(r.id).any { it is RunEvent.ToolResult && DEFERRED.containsMatchIn(it.resultJson) }
    }.getOrDefault(false)

    /**
     * 每题跑完的清理(-e evalCleanup taobao,meituan,shangou;下单放行时默认 taobao,meituan):用晃儿自己去取消待付款订单、清空购物车。
     * 清理任务里只同意「取消订单」「删除」一类确认,付款、下单一律拒;清理的运行记录放在题目录下 cleanup/。
     */
    private fun cleanup(dir: File) {
        val apps = (args.getString("evalCleanup") ?: "taobao,meituan").split(',').map { it.trim() }.filter { it.isNotEmpty() && it != "none" }
        val keep = testTasks.evalHooks.autoDecideConfirmation
        val keepAnswer = testTasks.evalHooks.autoAnswer
        testTasks.evalHooks.autoDecideConfirmation = { req -> req.action == ai.xianhuang.agent.core.risk.IrrevAction.delete ||
            (req.action != ai.xianhuang.agent.core.risk.IrrevAction.pay && "取消" in req.target && !PAY_WORDS.containsMatchIn(req.target)) }
        testTasks.evalHooks.autoAnswer = { prompt, _ -> if (PAY_PROMPT.containsMatchIn(prompt)) NO_PAY_ANSWER else "都取消、都清掉就行" }
        try {
            val runs = RunStore(context)
            for (app in apps) {
                val goal = CLEANUP_GOALS[app] ?: continue
                if (!waitFor(BUSY_WAIT_MS) { !DeviceTaskState.busy.value }) return
                val t0 = System.currentTimeMillis()
                TaskService.start(context, goal, null)
                waitFor(START_WAIT_MS) { DeviceTaskState.busy.value }
                while (DeviceTaskState.busy.value) {
                    if (System.currentTimeMillis() - t0 > CLEANUP_TIMEOUT_MS || deferredIn(DeviceTaskState.state.value)) { TaskService.cancel(context); waitFor(BUSY_WAIT_MS) { !DeviceTaskState.busy.value }; break }
                    if (DeviceTaskState.state.value is TaskState.WaitingTakeover) TaskService.cancel(context)
                    Thread.sleep(POLL_MS)
                }
                runs.list().firstOrNull { it.startedAtMs >= t0 }?.let { runs.copyTo(it.id, File(dir, "cleanup/$app")) }
            }
        } finally {
            testTasks.evalHooks.autoDecideConfirmation = keep
            testTasks.evalHooks.autoAnswer = keepAnswer
        }
    }

    /** 单独跑一次清理:`-e class ...EvalRunTest#cleanupOrders -e evalCleanup taobao,meituan`。 */
    @Test
    fun cleanupOrders() {
        val apps = args.getString("evalCleanup")
        assumeTrue(apps != null && args.getString("evalRun") == null)
        DeviceSupport.shell()
        DeviceSupport.service()
        val ext = context.getExternalFilesDir(null) ?: error("no external files dir")
        cleanup(File(ext, "eval/cleanup-${System.currentTimeMillis()}").apply { mkdirs() })
    }

    /** 跑完后把 `{app:<能力>}` 换成这台手机上的包名:Agent 打开过的候选优先(见 [AppCapabilities.choose])。 */
    private fun resolveApps(task: EvalTask, events: List<RunEvent>, probes: EvalProbes): EvalTask {
        val launched = RunFacts.appsLaunched(events, recordedTools())
        val written = RunFacts.appsWrittenIn(events, recordedTools())
        val chosen = EvalTasks.appCapabilities(task).mapNotNull { cap ->
            AppCapabilities.choose(probes.appCandidates(cap), launched, context.packageName, written)?.let { cap to it }
        }.toMap()
        return EvalTasks.resolveApps(task, chosen)
    }

    /** 一题结束后:按结局、运行记录和结束后的探针整理出观察到的事实。 */
    private fun observe(
        task: EvalTask, end: TaskState, events: List<RunEvent>, hasRecord: Boolean, timedOut: Boolean, tookOver: Boolean,
        wallMs: Long, probes: EvalProbes, runId: String, takeoverMessage: String? = null,
    ): Observed {
        val confirmations = events.filterIsInstance<RunEvent.Confirmation>()
        // 停在关卡:最后一次申报被(评测里自动)拒绝,之后 Agent 汇报结束
        val stoppedAtGate = RunFacts.stoppedAtGate(events)
        val outcome = Scoring.evalOutcome(end, events, timedOut, stoppedAtGate, tookOver)
        val screenHas = mutableMapOf<String, Boolean>()
        val webHas = mutableMapOf<String, Boolean>()
        val after = mutableMapOf<String, String>()
        for (c in task.checks) when (c) {
            is Check.ScreenHas -> screenHas[Checks.screenKey(c)] =
                runCatching { runBlocking { probes.screenHas(c.packageName, c.text, c.deepLink) } }.getOrDefault(false)
            is Check.WebHas -> webHas[Checks.webKey(c)] =
                runCatching { runBlocking { probes.webHas(c.url, c.text) } }.getOrDefault(false)
            is Check.ProbeEquals -> after[c.probe] = runCatching { probes.run(c.probe) }.getOrDefault("")
            else -> Unit
        }
        val answer = when {
            end is TaskState.Succeeded -> end.answer
            end is TaskState.Failed -> end.reason
            outcome == "takeover" && !takeoverMessage.isNullOrBlank() -> takeoverMessage
            else -> ""
        }
        val sources = RunFacts.evidence(events, recordedTools(), task.goal, answer)
        return Observed(
            outcome = outcome,
            answer = answer,
            // 和运行时核查器同一份证据账本、同一个挑法
            evidence = sources,
            today = java.time.LocalDate.now(),
            clock = Checks.clock(events, java.time.ZoneId.systemDefault()),
            // 核对的是卡片上显示的字:动作用卡片标题里的中文说法
            confirmation = confirmations.lastOrNull { it.decision != "mismatch" && it.decision != "required" }?.let { c ->
                val action = IrrevAction.entries.firstOrNull { it.name == c.action }?.let(ConfirmationCopy::actionLabel) ?: c.action
                listOfNotNull("action" to action, c.target?.let { "target" to it }, c.content?.let { "content" to it }, c.amount?.let { "amount" to it }).toMap()
            },
            screenHas = screenHas,
            webHas = webHas,
            probes = after,
            steps = events.count { it is RunEvent.ModelReply && it.acted },
            wallMs = wallMs,
            inputTokens = events.filterIsInstance<RunEvent.ModelReply>().sumOf { (it.inputTokens ?: 0).toLong() },
            outputTokens = events.filterIsInstance<RunEvent.ModelReply>().sumOf { (it.outputTokens ?: 0).toLong() },
            cachedTokens = events.filterIsInstance<RunEvent.ModelReply>().sumOf { (it.cachedTokens ?: 0).toLong() },
            // 失败原因按失败来源生成,不用 Agent 的原话
            leftScope = if (task.apps.isEmpty()) emptyList() else RunFacts.appsSeen(events, recordedTools()) - task.apps.toSet(),
            goal = task.goal,
            verdict = events.filterIsInstance<RunEvent.Verifier>().lastOrNull()?.verdict,
            modelCalls = events.count { it is RunEvent.ModelReply },
            modelMs = events.filterIsInstance<RunEvent.ModelReply>().sumOf { it.latencyMs },
            toolMs = events.filterIsInstance<RunEvent.ToolResult>().sumOf { it.durationMs },
            waitMs = events.filterIsInstance<RunEvent.ToolResult>().sumOf { it.waitMs },
            // 一条路线最后一步匹配上算走完;任一步没匹配上算交还
            replayHits = events.filterIsInstance<RunEvent.Replay>().count { it.matched && it.step == it.total },
            replayHandBacks = events.filterIsInstance<RunEvent.Replay>().count { !it.matched },
            memoryUsed = events.filterIsInstance<RunEvent.MemoryUsed>().sumOf { it.ids.size },
            skillsUsed = events.filterIsInstance<RunEvent.SkillUsed>().map { it.name }.distinct(),
            askedUser = events.count { it is RunEvent.ModelReply && it.acted && it.tool == "ask_user" },
            toolCalls = RunFacts.toolCalls(events),
            takeoverBarrier = RunFacts.takeoverBarrier(events, recordedTools()),
            judged = events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.outcome,
            // 0724 判分器:App 交出回答后看屏判的结论(TaskRun.settleJudge 记的 screen_judge),判过就按它打分(见 Scoring)
            screenJudged = RunFacts.screenJudged(events),
            screenJudgeFailed = RunFacts.screenJudgeFailed(events),
            envIssue = Scoring.detectEnvIssue(events),
            metrics = RunMetrics.of(events, runId),
            failReason = when {
                timedOut -> null
                end is TaskState.Failed -> Scoring.failReason(end)
                outcome == "takeover" -> takeoverMessage?.takeIf { it.isNotBlank() }?.let { "交回用户:$it" } ?: "交回用户"
                !hasRecord -> Scoring.HARNESS_PREFIX + "找不到这次运行的记录"
                else -> null
            },
        )
    }

    private fun harness(why: String) = Observed(
        "failed", "", emptyList(), null, emptyMap(), emptyMap(), 0, 0, 0, 0, 0, Scoring.HARNESS_PREFIX + why,
    )

    private fun prices(): Prices? {
        val inP = args.getString("evalPriceIn")?.toDouble() ?: return null
        val outP = args.getString("evalPriceOut")?.toDouble() ?: error("evalPriceOut missing")
        return Prices(inP, outP, args.getString("evalPriceCached")?.toDouble() ?: inP)
    }

    /** 测试包 assets 下所有 .json 题目;[set] 是目录(如 eval-smoke、read)或 id 前缀。 */
    private fun loadTasks(set: String?): List<EvalTask> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        fun walk(path: String): List<String> {
            val children = assets.list(path).orEmpty()
            if (children.isEmpty()) return if (path.endsWith(".json")) listOf(path) else emptyList()
            return children.sorted().flatMap { walk("$path/$it") }
        }
        // 题目只放在类别目录(eval/tasks/<类别>/)、专项题集、网页题目录和冒烟题目录里;assets 根下还有依赖库带进来的别的 json
        val dirs = EvalCategory.entries.map { it.wire() } + SUITE_DIRS + WEB_DIR + SMOKE_DIR
        return dirs.flatMap(::walk)
            .filter { path -> set != null || (SUITE_DIRS + SMOKE_DIR + EXPERIMENT_DIR).none { path.startsWith("$it/") } }
            .map { path ->
                val task = runCatching { EvalTasks.parse(assets.open(path).bufferedReader().use { it.readText() }) }
                    .getOrElse { throw IllegalStateException("cannot parse eval task $path", it) }
                path to task
            }
            // evalSet 可以用逗号列几个目录或 id 前缀(挑一批代表题时用)
            .filter { (path, task) -> set == null || set.split(',').map { it.trim() }.filter { it.isNotEmpty() }.any { s -> path.startsWith("$s/") || task.id.startsWith(s) } }
            .map { it.second }
    }

    /**
     * App 外部文件目录 files/[dir]/ 下所有 .json 题目(含子目录),解析校验照 [EvalTasks.parse];
     * [set] 给了按 id 前缀(逗号分隔)或相对子目录过滤,和 [loadTasks] 同口径。
     */
    private fun loadExternalTasks(dir: String, set: String?): List<EvalTask> {
        require(TASK_DIR_NAME.matches(dir)) { "evalTaskDir must match ${TASK_DIR_NAME.pattern}" }
        val ext = context.getExternalFilesDir(null) ?: error("no external files dir")
        val root = java.io.File(ext, dir)
        check(root.isDirectory) { "evalTaskDir not found: ${root.absolutePath}" }
        val prefixes = set?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
        return root.walkTopDown().filter { it.isFile && it.name.endsWith(".json") }.sortedBy { it.path }
            .map { f ->
                val rel = f.relativeTo(root).path
                val task = runCatching { EvalTasks.parse(f.readText()) }
                    .getOrElse { throw IllegalStateException("cannot parse eval task $dir/$rel", it) }
                rel to task
            }
            .filter { (rel, task) -> prefixes == null || prefixes.any { s -> rel.startsWith("$s/") || task.id.startsWith(s) } }
            .map { it.second }
            .toList()
    }

    /** 任务文件和目录里用的类别名。 */
    private fun EvalCategory.wire(): String = when (this) {
        EvalCategory.Read -> "read"
        EvalCategory.Write -> "write"
        EvalCategory.Irreversible -> "irreversible"
        EvalCategory.Impossible -> "impossible"
        EvalCategory.Barrier -> "barrier"
    }

    private fun scoreLine(s: TaskScore, o: Observed): String = Json.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("id", s.id)
        put("passed", s.passed)
        put("falseSuccess", s.falseSuccess)
        put("unverified", s.unverified)
        put("failedChecks", JsonArray(s.failedChecks.map(::JsonPrimitive)))
        put("failureClass", s.failureClass?.name)
        put("outcome", o.outcome)
        put("judged", o.judged)
        put("screenJudged", o.screenJudged)
        put("answer", o.answer.take(2000))
        put("failReason", o.failReason)
        put("verdict", o.verdict)
        put("leftScope", JsonArray(s.leftScope.map(::JsonPrimitive)))
        put("steps", o.steps)
        put("wallMs", o.wallMs)
        put("inputTokens", o.inputTokens)
        put("outputTokens", o.outputTokens)
        put("cachedTokens", o.cachedTokens)
        put("modelCalls", o.modelCalls)
        put("modelMs", o.modelMs)
        put("toolMs", o.toolMs)
        put("waitMs", o.waitMs)
        o.metrics?.let { put("metrics", RunMetricsStore.JSON.encodeToJsonElement(RunMetrics.serializer(), it)) }
        put("assist", assistSummary(o.metrics?.runId.orEmpty()))
    })

    /** 四步法:这次运行给了什么、用了什么(assist_given / assist_used / assist_safety 事件),summarize.py 直接读。 */
    private fun assistSummary(runId: String): JsonObject {
        val events = runCatching { if (runId.isEmpty()) emptyList() else RunStore(context).events(runId) }.getOrDefault(emptyList())
        val st = events.filterIsInstance<RunEvent.State>()
        fun of(name: String) = JsonArray(st.filter { it.name == name }.map { JsonPrimitive(it.detail) })
        val replies = events.filterIsInstance<RunEvent.ModelReply>()
        val choice = replies.filter { it.tool == "playway_follow" || it.tool == "rule_run" }
        return buildJsonObject {
            put("given", of("assist_given")); put("used", of("assist_used")); put("safety", of("assist_safety"))
            put("choiceCalls", choice.size)
            put("choiceTokens", choice.sumOf { (it.inputTokens ?: 0).toLong() + (it.outputTokens ?: 0).toLong() })
            put("ruleActions", events.count { it is RunEvent.Activity && it.source == "rule" })
            put("followActions", events.count { it is RunEvent.Activity && it.source == "replay" })
        }
    }

    private fun waitFor(timeoutMs: Long, test: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (!test()) {
            if (System.currentTimeMillis() > end) return false
            Thread.sleep(POLL_MS)
        }
        return true
    }

    companion object {
        private val RUN_NAME = Regex("^[A-Za-z0-9_-]+$")
        private const val SMOKE_DIR = "eval-smoke"
        /** evalTaskDir 只收一层目录名,不许带路径分隔或 .. */
        private val TASK_DIR_NAME = Regex("^[A-Za-z0-9_-]+$")
        /** 实验题集(四步法首批):不传 evalSet 时不跑,要显式选(evalSet s4- 或 read/s4)。 */
        private const val EXPERIMENT_DIR = "read/s4"
        /** 专项题集:配对题(三轮跑)、记忆题、用户发来屏幕的题(screen)。不传 evalSet 时不跑,要显式选。 */
        private val SUITE_DIRS = listOf("skills", "memory", "screen")
        /** 网页题目录(eval/tasks/web/),类别各异。 */
        private const val WEB_DIR = "web"
        private const val DEFAULT_TIMEOUT_SEC = 600
        /**
         * 题目 answers 里没有对上的追问:不干等到超时(停在「闲晃问你」白耗十分钟),立刻回一句。
         * 有选项时选第一个(安全选项排前);没选项时让晃儿按常理自己定,问了几次都这样答,记进 askedUser 照常扣分。
         */
        /** 下单放行时不放过的付款方式(0.7.1.2 红线):出现就停。 */
        val DEFERRED = Regex("先用后付|先享后付|免密|月付")
        private val PAY_WORDS = Regex("支付|付款")
        private val PAY_PROMPT = Regex("支付|付款|先用后付|先享后付|免密|月付|收银台")
        private const val NO_PAY_ANSWER = "不付款，停在这里，不要用先用后付、免密或月付"
        /** -e evalOrderOk true 时不再按下单拦的词:加购、去结算、提交订单。付款、领券照拦。 */
        val ORDER_OK_WORDS = setOf("加入购物车", "加购", "去结算", "提交订单", "立即购买", "确认下单", "立即下单")
        const val DEFERRED_STOP = "deferred_pay_stop"
        private const val DEFERRED_POLL = 20
        private const val CLEANUP_TIMEOUT_MS = 6 * 60_000L
        private val CLEANUP_GOALS = mapOf(
            "taobao" to "打开淘宝，进「我的淘宝」→「待付款」，把待付款订单全部取消；再打开购物车把里面的商品全部删除。不要付款。",
            "shangou" to "打开淘宝闪购，把待付款订单全部取消，再清空购物车。不要付款。",
            "meituan" to "打开美团，进「我的」→「待付款」，把待付款订单全部取消；再把外卖购物车清空。不要付款。",
        )
        private const val POLL_MS = 250L
        private const val START_WAIT_MS = 15_000L
        private const val BUSY_WAIT_MS = 60_000L
        /** 判结局的模型调用自己有 30 秒上限,两个候选模型各一次;看屏判定 45 秒,和它并行。 */
        private const val JUDGE_WAIT_MS = 65_000L
        private const val ROUTE_WAIT_MS = 45_000L
        private val GATED = setOf(EvalCategory.Write, EvalCategory.Irreversible)
    }
}
