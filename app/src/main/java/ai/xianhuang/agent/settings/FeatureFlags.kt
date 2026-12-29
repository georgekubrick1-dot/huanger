package ai.xianhuang.agent.settings

import ai.xianhuang.agent.account.DecisionCap
import ai.xianhuang.agent.chat.AutoArchive
import ai.xianhuang.agent.core.usage.TokenBudgetLimits
import android.content.Context
import android.content.SharedPreferences
import ai.xianhuang.agent.capsule.CapsuleDock
import ai.xianhuang.agent.capsule.CardDocking
import ai.xianhuang.agent.capsule.CapsuleMode
import ai.xianhuang.agent.capsule.DockSide
import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.cap.phone.OperatingPace
import ai.xianhuang.agent.core.knowledge.GuideCatalog
import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.usage.ProactiveBudget
import ai.xianhuang.agent.task.ParallelCapability
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** 功能开关。提速开关存成 [SpeedFlags.describe] 的格式,评测跑器可用参数覆盖。 */
class FeatureFlags(
    private val prefs: SharedPreferences,
    /** 这个包能不能打开「业务页用 React Native」:0.6.11.1 起所有包都能(正式包默认开,没有开关;开发包可在开发者选项里关掉回退)。 */
    private val rnBizPagesAllowed: Boolean = true,
    /**
     * 决策模型没手动设过时的上限:Dev 包(-PdevInstall)影子;其余的包(正式包)每个场景都跟着后端下发的档(0.7.3.5 起,
     * 以前是关),拿不准就是关,见 [decisionCap]。
     */
    private val decisionDefault: DecisionCap =
        if (ai.xianhuang.agent.BuildConfig.DEV_INSTALL) DecisionCap(DecisionMode.Shadow) else DecisionCap(DecisionMode.On, followsBackend = true),
    /** 本机环境(品牌、已装 App 版本号):按范围下发的开关按它判命中。默认用 App 启动时设上的那个(见 [deviceContext])。 */
    private val ruleContext: () -> ai.xianhuang.agent.core.cap.phone.pagerule.RuleContext = { deviceContext() },
) {
    /** 还没做过的默认值升级(见 [SPEED_UPGRADES])各做一次;升级之后用户手动关掉就保持关闭。 */
    fun speedFlags(): SpeedFlags {
        val flags = storedSpeed()
        val pending = SPEED_UPGRADES.filter { (key, _) -> !prefs.getBoolean(key, false) }
        if (pending.isEmpty()) return flags
        val upgraded = pending.fold(flags) { f, (_, upgrade) -> upgrade(f) }
        writeSpeed(upgraded, speedManual())
        return upgraded
    }

    private fun storedSpeed(): SpeedFlags =
        prefs.getString(SPEED_FLAGS, null)?.let { runCatching { SpeedFlags.parse(it) }.getOrNull() } ?: SpeedFlags.OFF

    /**
     * 手动改开关(开发者选项):值变了的那几项记成「本机手动设过」([speedManual]),之后不跟服务端下发的默认值走。
     * 值没变的项不记,所以把存着的整组原样写回不会多记。
     */
    fun setSpeed(flags: SpeedFlags) {
        val before = storedSpeed().toMap()
        val changed = flags.toMap().filter { (k, v) -> before[k] != v }.keys
        writeSpeed(flags, speedManual() + changed)
    }

    /** 评测启动参数给的整组开关:每一项都算手动设过,服务端下发的一项也不套(评测参数最优先)。跑完用 [restoreSpeed] 恢复。 */
    fun setSpeedPinned(flags: SpeedFlags) = writeSpeed(flags, SpeedFlags.KEYS)

    /** 把开关和「手动设过」的名单一起恢复成之前读到的(评测跑完用)。 */
    fun restoreSpeed(flags: SpeedFlags, manual: Set<String>) = writeSpeed(flags, manual)

    /** 本机手动设过的开关名(开发者选项里改过的;评测期间是全部)。 */
    fun speedManual(): Set<String> =
        prefs.getString(SPEED_MANUAL, null).orEmpty().split(',').map { it.trim() }.filter { it in SpeedFlags.KEYS }.toSet()

    /**
     * 这次任务实际用的开关:本机存的值,加上服务端下发的默认值([overrides],见 [ai.xianhuang.agent.core.agent.SpeedOverrides])。
     * 生效顺序:评测启动参数 > 开发者选项里手动设的 > 服务端下发 > 内置默认值;下发只管 [SpeedFlags.REMOTE] 里的那几项。
     */
    fun effectiveSpeed(overrides: Map<String, Boolean>): SpeedFlags = speedFlags().withOverrides(overrides, speedManual())

    private fun writeSpeed(flags: SpeedFlags, manual: Set<String>) {
        val edit = prefs.edit().putString(SPEED_FLAGS, flags.describe())
        if (manual.isEmpty()) edit.remove(SPEED_MANUAL) else edit.putString(SPEED_MANUAL, manual.sorted().joinToString(","))
        SPEED_UPGRADES.forEach { (key, _) -> edit.putBoolean(key, true) }
        edit.commit()
    }

    /** 并行任务时最多同时跑几个(用户设定,1–3);真正的上限还要看设备,见 ParallelCapability。 */
    /** 下次任务开始使用主屏，任务中切换不挪动正在操作的 App。 */
    fun foregroundPhone(): Boolean = prefs.getBoolean("foreground_phone", false)
    fun setForegroundPhone(on: Boolean) { prefs.edit().putBoolean("foreground_phone", on).apply() }

    /**
     * 高级 › 副屏输入方式:UHID(实验)。默认关;关着时助手不打开 /dev/uhid、不建任何设备。
     * 打开后也只在普通注入被系统拒绝时(如小米拦 INJECT_EVENTS)才在晃儿自己的可信副屏上启用,见 docs/decisions/0024-UHID副屏输入.md。
     */
    fun uhidInput(): Boolean = prefs.getBoolean(UHID_INPUT, false)
    fun setUhidInput(on: Boolean) { prefs.edit().putBoolean(UHID_INPUT, on).commit() }

    /** 开关的当前值,之后每次改动再发一次。 */
    fun uhidInputChanges(): Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == UHID_INPUT) trySend(uhidInput())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(uhidInput())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun parallelMax(): Int = prefs.getInt(PARALLEL_MAX, ParallelCapability.DEFAULT_MAX)

    /**
     * 副屏加速总闸(页面规则,见 docs/dev/page-rules.md):晃儿在副屏干活时按规则关弹窗、认页面、跑页面流。
     * 0.7.1.2 起客户端没有这个开关,默认开;按 App 开关在运营后台(见 [pageAccel])。旧版本机存的用户开关值(`page_rules`)不再读,
     * 服务端的 `defaults.pageRules`(老版本 App 用)也不再看。只有评测/调试能经 [setPageRules] 临时覆盖。
     */
    fun pageRules(): Boolean =
        if (prefs.contains(PAGE_RULES_OVERRIDE)) prefs.getBoolean(PAGE_RULES_OVERRIDE, PAGE_RULES_DEFAULT) else PAGE_RULES_DEFAULT
    /** 评测/调试覆盖总闸(EvalRunTest 切 A/B/C 档用);覆盖期间也不看按 App 开关。界面不再提供。 */
    fun setPageRules(on: Boolean) { prefs.edit().putBoolean(PAGE_RULES_OVERRIDE, on).commit() }
    /** 有没有评测/调试覆盖。 */
    fun pageRulesUserSet(): Boolean = prefs.contains(PAGE_RULES_OVERRIDE)

    /** 撤掉覆盖,回到默认开 + 按 App 开关(评测切档后恢复原状用)。 */
    fun clearPageRulesUser() { prefs.edit().remove(PAGE_RULES_OVERRIDE).commit() }

    /**
     * 按 App 开关(`GET /page-rules` 的 `accel`,运营后台「副屏加速」页):最后一次收下的;从没收到过为全开。
     * 有评测覆盖时按覆盖值,不分 App。
     */
    fun pageAccel(): ai.xianhuang.agent.core.cap.phone.pagerule.AccelSwitches {
        if (prefs.contains(PAGE_RULES_OVERRIDE))
            return ai.xianhuang.agent.core.cap.phone.pagerule.AccelSwitches(prefs.getBoolean(PAGE_RULES_OVERRIDE, PAGE_RULES_DEFAULT), emptyMap())
        val raw = prefs.getString(PAGE_ACCEL_SERVER, null)
        if (raw != cachedAccelRaw) {
            cachedAccel = ai.xianhuang.agent.core.cap.phone.pagerule.AccelSwitches.parse(raw)
                ?: ai.xianhuang.agent.core.cap.phone.pagerule.AccelSwitches.ALL_ON
            cachedAccelRaw = raw
        }
        return cachedAccel
    }
    @Volatile private var cachedAccelRaw: String? = null
    @Volatile private var cachedAccel = ai.xianhuang.agent.core.cap.phone.pagerule.AccelSwitches.ALL_ON

    /** 这个 App 的副屏加速开不开(总闸开且按 App 开关开;0.7.2.2 起有命中的包级细分行按细分行)。 */
    fun accelOn(packageName: String): Boolean = pageRules() && pageAccel().on(packageName, ruleContext())

    /**
     * 收下服务端下发的开关(`GET /page-rules`):[cardsMode] 是页面卡片的全量档位,[accel] 是按 App 开关;为 null 的项不改原值
     * (断网、老服务端、写错时沿用上次收下的)。[defaultOn](`defaults.pageRules`)只为老版本 App 保留,这里记下但不再用。
     */
    fun setPageRulesServer(
        defaultOn: Boolean?,
        cardsMode: String?,
        accel: ai.xianhuang.agent.core.cap.phone.pagerule.AccelSwitches? = null,
        replay: ai.xianhuang.agent.core.replay.ReplaySwitches? = null,
    ) {
        prefs.edit().apply {
            defaultOn?.let { putBoolean(PAGE_RULES_SERVER_DEFAULT, it) }
            cardsMode?.let { putString(PAGE_CARDS_SERVER_MODE, it) }
            accel?.let { putString(PAGE_ACCEL_SERVER, it.toJson()) }
            replay?.let { putString(REPLAY_SERVER, it.toJson()) }
        }.commit()
    }

    /**
     * 路书回放按包放行(`GET /page-rules` 的 `replay`):最后一次收下的;从没收到过用内置表
     * ([ai.xianhuang.agent.core.replay.ReplaySwitches.BUILTIN])。
     */
    fun replayServer(): ai.xianhuang.agent.core.replay.ReplaySwitches =
        ai.xianhuang.agent.core.replay.ReplaySwitches.parse(prefs.getString(REPLAY_SERVER, null))
            ?: ai.xianhuang.agent.core.replay.ReplaySwitches.BUILTIN

    /**
     * 开发者选项「路书回放」本机设定:跟随服务端(默认)、本机强制开、本机强制关。
     * 没选过时沿用老的实验开关:手动打开过 [SpeedFlags.replay] 的算强制开,其余跟随服务端。
     */
    fun replayLocal(): ai.xianhuang.agent.core.replay.ReplayLocal =
        prefs.getString(REPLAY_LOCAL, null)?.let { s -> ai.xianhuang.agent.core.replay.ReplayLocal.entries.firstOrNull { it.name == s } }
            ?: if (speedFlags().replay) ai.xianhuang.agent.core.replay.ReplayLocal.On else ai.xianhuang.agent.core.replay.ReplayLocal.Auto

    /** 改本机设定;强制开时同步老开关([SpeedFlags.replay]),其余清掉,评测和老代码读到的一致。 */
    fun setReplayLocal(mode: ai.xianhuang.agent.core.replay.ReplayLocal) {
        prefs.edit().putString(REPLAY_LOCAL, mode.name).commit()
        val f = speedFlags()
        val want = mode == ai.xianhuang.agent.core.replay.ReplayLocal.On
        if (f.replay != want) setSpeed(f.copy(replay = want))
    }

    /** 撤掉本机设定(评测恢复用)。 */
    fun clearReplayLocal() { prefs.edit().remove(REPLAY_LOCAL).commit() }

    /** 有没有手动选过本机设定(评测恢复用)。 */
    fun replayLocalSet(): Boolean = prefs.contains(REPLAY_LOCAL)

    /** 此刻生效的回放放行:本机设定 + 服务端放行表(0.7.2.2 起含默认值和按品牌、版本的细分行,按本机环境判)。 */
    fun replayPolicy(): ai.xianhuang.agent.core.replay.ReplayPolicy =
        ruleContext().let { c -> ai.xianhuang.agent.core.replay.ReplayPolicy(replayLocal(), replayServer(), c.brand, c.versionOf) }

    /** 服务端下发的页面卡片档位(off/shadow/hint/act);没拿到过为 null。 */
    fun pageCardsServerMode(): String? = prefs.getString(PAGE_CARDS_SERVER_MODE, null)

    /**
     * 此刻生效的页面卡片档位:「副屏加速」([pageRules])关着一律 off;评测覆盖 [override] 优先,
     * 其次服务端下发的 `cards.mode`,再没有用规则文件里的 [fileMode](内置规则是 off)。
     */
    fun pageCardsMode(
        override: ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode?,
        fileMode: ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode,
    ): ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode =
        ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode.effective(pageRules(), override,
            ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode.parseOrNull(pageCardsServerMode()) ?: fileMode)

    /** 被用户单独关掉的规则 id(规则本身默认开着的,在这里记下关掉的)。 */
    fun pageRulesOff(): Set<String> = prefs.getStringSet(PAGE_RULES_OFF, emptySet()).orEmpty().toSet()
    fun setPageRuleOn(id: String, on: Boolean) {
        val now = pageRulesOff().toMutableSet().apply { if (on) remove(id) else add(id) }
        prefs.edit().putStringSet(PAGE_RULES_OFF, now).commit()
    }

    fun setParallelMax(max: Int) {
        prefs.edit().putInt(PARALLEL_MAX, max).commit()
    }

    /** 每个任务最多走多少步;null 表示不限制。默认不限制,下次任务起生效。 */
    fun taskStepLimit(): Int? = prefs.getInt(TASK_STEP_LIMIT, 0).takeIf { it in 1..MAX_TASK_STEP_LIMIT }

    fun setTaskStepLimit(limit: Int?) {
        prefs.edit().putInt(TASK_STEP_LIMIT, (limit ?: 0).coerceIn(0, MAX_TASK_STEP_LIMIT)).commit()
    }

    /**
     * 定时任务一次最多跑多少分钟(无人在场,卡住了没人停);null 表示不限制。默认不限制,和步数上限一样,下次触发起生效。
     * 只认 [TRIGGER_RUN_MINUTES] 里的几档,存了别的值按不限制算。
     */
    fun triggerRunMinutes(): Int? = prefs.getInt(TRIGGER_RUN_LIMIT, 0).takeIf { it in TRIGGER_RUN_MINUTES }

    fun setTriggerRunMinutes(minutes: Int?) {
        prefs.edit().putInt(TRIGGER_RUN_LIMIT, minutes?.takeIf { it in TRIGGER_RUN_MINUTES } ?: 0).commit()
    }

    /**
     * 一个任务里沙箱命令累计最多跑多少分钟(装依赖、编译这类活容易超);只认 [SANDBOX_BUDGET_MINUTES] 里的几档,
     * 没设或存了别的值按默认 30 分钟算,下一个任务起生效(Mika #780)。
     */
    fun sandboxBudgetMinutes(): Int =
        prefs.getInt(SANDBOX_BUDGET_LIMIT, 0).takeIf { it in SANDBOX_BUDGET_MINUTES } ?: DEFAULT_SANDBOX_BUDGET_MINUTES

    fun setSandboxBudgetMinutes(minutes: Int) {
        prefs.edit().putInt(SANDBOX_BUDGET_LIMIT, minutes.takeIf { it in SANDBOX_BUDGET_MINUTES } ?: 0).commit()
    }

    /**
     * 每个任务最多用多少 Token(已报告的输入加输出,含旁路调用);null 表示不限制。默认不限制,下次任务起生效。
     * 和步数上限、时长兜底、模型调用次数兜底各管各的,哪个先到按哪个收尾。
     */
    fun taskTokenBudget(): Long? = prefs.getLong(TASK_TOKEN_BUDGET, 0L).takeIf(TokenBudgetLimits::valid)

    fun setTaskTokenBudget(limit: Long?) {
        prefs.edit().putLong(TASK_TOKEN_BUDGET, limit?.takeIf(TokenBudgetLimits::valid) ?: 0L).commit()
    }

    /** 主动能力每天(本地日历日,各服务商合计)允许已报告的 Token;没设或不合法时按默认值,没有「不限制」。 */
    fun proactiveDailyTokenBudget(): Long =
        ProactiveBudget.limitOf(prefs.getLong(PROACTIVE_DAILY_TOKEN_BUDGET, 0L))

    /** 不在 [TokenBudgetLimits] 范围内的值(含 null)存成「没设」,读出来就是默认值。 */
    fun setProactiveDailyTokenBudget(limit: Long?) {
        prefs.edit().putLong(PROACTIVE_DAILY_TOKEN_BUDGET, limit?.takeIf(TokenBudgetLimits::valid) ?: 0L).commit()
    }

    /** 用户自己打开 App 时自动点掉开屏广告(晃儿任务里打开的 App 一直会点)。默认开。 */
    fun splashSkip(): Boolean = prefs.getBoolean(SPLASH_SKIP, true)

    fun setSplashSkip(on: Boolean) {
        prefs.edit().putBoolean(SPLASH_SKIP, on).apply()
    }

    /** 干活时屏幕保持常亮;默认开,用户可以关。 */
    fun keepScreenOn(): Boolean = prefs.getBoolean(KEEP_SCREEN_ON, true)

    fun setKeepScreenOn(on: Boolean) {
        prefs.edit().putBoolean(KEEP_SCREEN_ON, on).commit()
    }

    /**
     * 实验功能 › 锁屏后继续(0.7.1):主屏熄了或锁着时,可信后台虚拟屏上的步骤照常做(见 TaskGate 第 3 条);默认开。
     * 关掉就和 0.7.0.3 一样,熄屏/锁屏一律等解锁。每个要过关卡的步骤都重读,改了马上生效。
     */
    fun continueWhenLocked(): Boolean = prefs.getBoolean(CONTINUE_WHEN_LOCKED, true)

    fun setContinueWhenLocked(on: Boolean) {
        prefs.edit().putBoolean(CONTINUE_WHEN_LOCKED, on).commit()
    }

    /**
     * 外卖/团购送达跟进(键 [ai.xianhuang.agent.core.followup.DeliveryFollowup.SETTING_KEY]);默认开。
     * 只存开关;关掉时撤掉已建的跟进由 `DeliveryFollowupHost.setEnabled` 做(设置页、settings_set、order_followup 都走它)。
     */
    fun deliveryFollowup(): Boolean = prefs.getBoolean(DELIVERY_FOLLOWUP, true)

    fun setDeliveryFollowup(on: Boolean) {
        prefs.edit().putBoolean(DELIVERY_FOLLOWUP, on).commit()
    }

    /** 设置 › 人格与朗读 › 晃儿给我的话回表情(0.7.2.12,见 `ReactionBook`);默认开。关掉后不再挑表情,对话里也不画角标。 */
    fun messageReactions(): Boolean = prefs.getBoolean(MESSAGE_REACTIONS, true)

    fun setMessageReactions(on: Boolean) {
        prefs.edit().putBoolean(MESSAGE_REACTIONS, on).apply()
    }

    /**
     * 看屏判结局(0724 判分器修复,见 [ai.xianhuang.agent.core.agent.RunJudge]):交出回答后在后台用这次运行已有的读屏文字和截图核对回答,
     * 决定「办成了 / 只办成一部分 / 没有办成 / 办完了没能核实」和学不学;默认开。出问题时可关:本机键 screen_outcome_judge=false,或服务端开关表下发 screenOutcomeJudge=false;关掉退回只看回答文字的 OutcomeJudge。
     */
    fun screenOutcomeJudge(): Boolean = prefs.getBoolean(SCREEN_OUTCOME_JUDGE, true)

    fun setScreenOutcomeJudge(on: Boolean) {
        prefs.edit().putBoolean(SCREEN_OUTCOME_JUDGE, on).commit()
    }

    /**
     * 0732 修法 E1:交出回答后的判定在对话页、顶栏、胶囊、结果通知上怎么显示(见 [ai.xianhuang.agent.ui.VerdictMode]),一个开关项管三种。
     * 默认「未确认」;本机键 verdict_display 优先,其次服务端开关表(verdictLegacy=true 紧急回退旧样子,verdictEvidence=true 有读屏证据时写「没有完成」)。
     */
    fun verdictMode(overrides: Map<String, Boolean> = emptyMap()): ai.xianhuang.agent.ui.VerdictMode =
        verdictModeOf(prefs.getString(VERDICT_DISPLAY, null), overrides)

    fun setVerdictMode(m: ai.xianhuang.agent.ui.VerdictMode?) {
        prefs.edit().apply { if (m == null) remove(VERDICT_DISPLAY) else putString(VERDICT_DISPLAY, m.wire) }.commit()
    }

    /**
     * 只给评测用:没以办成收尾的运行(失败、接管后被取消)也看屏判一次,写进运行记录供打分,不改结局、不学;默认关,
     * 评测包跑题时打开、跑完恢复(见 EvalRunTest)。
     */
    fun screenJudgeAllEnds(): Boolean = prefs.getBoolean(SCREEN_JUDGE_ALL_ENDS, false)

    fun setScreenJudgeAllEnds(on: Boolean) {
        prefs.edit().putBoolean(SCREEN_JUDGE_ALL_ENDS, on).commit()
    }

    /** 干活时把被操作的 App 静音;默认开,用户可以关。 */
    fun muteTarget(): Boolean = prefs.getBoolean(MUTE_TARGET, true)

    fun setMuteTarget(on: Boolean) {
        prefs.edit().putBoolean(MUTE_TARGET, on).commit()
    }

    /**
     * 干活时关掉系统动画、结束后还原(见 [ai.xianhuang.agent.task.AnimationHold]);默认关,用户可以开(移植 Mika #961 + 5cce08adb)。
     * 系统动画是整台手机共用的:任务在后台屏上跑时用户还在用手机,开着会让用户自己切页面也没有动画。
     */
    fun animationsOffInTasks(): Boolean = prefs.getBoolean(ANIMATIONS_OFF, false)

    fun setAnimationsOffInTasks(on: Boolean) {
        prefs.edit().putBoolean(ANIMATIONS_OFF, on).commit()
    }

    /** 在 App 里操作的节奏:快(默认)、标准、像人(见 [OperatingPace])。 */
    fun operatingPace(): OperatingPace = OperatingPace.parse(prefs.getString(OPERATING_PACE, null)) ?: OperatingPace.DEFAULT

    fun setOperatingPace(pace: OperatingPace) {
        prefs.edit().putString(OPERATING_PACE, pace.name).commit()
    }

    /**
     * 按应用的操作节奏覆盖(包名 → 档位)。列表还没初始化过时先把内置 App 知识标 careful 的 App 预置为「像人」
     * (见 [GuideCatalog.carefulApps]);之后运行时只看这份列表,App 知识的 pace 不再参与。
     * 解析失败按没初始化处理(下次读取重新预置)。
     */
    fun appPaceOverrides(): Map<String, OperatingPace> {
        val stored = prefs.getString(APP_PACE_OVERRIDES, null)
        if (stored != null) {
            val parsed = runCatching { parseAppPaceOverrides(stored) }.getOrNull()
            if (parsed != null) return parsed
        }
        val seeded = ai.xianhuang.agent.core.cap.phone.AppPacePlan.carefulSeed(GuideCatalog.loadBundled().carefulApps())
        setAppPaceOverrides(seeded)
        return seeded
    }

    /** 整表写回(设置页增删改后调用);空表也落盘(用户删光 = 明确不再按应用区分,别再重新预置)。 */
    fun setAppPaceOverrides(overrides: Map<String, OperatingPace>) {
        val json = overrides.toSortedMap().entries.joinToString(prefix = "{", postfix = "}") { (pkg, pace) ->
            "\"${pkg.replace("\\", "\\\\").replace("\"", "\\\"")}\":\"${pace.name}\""
        }
        prefs.edit().putString(APP_PACE_OVERRIDES, json).commit()
    }

    private fun parseAppPaceOverrides(json: String): Map<String, OperatingPace> =
        kotlinx.serialization.json.Json.parseToJsonElement(json).let { o ->
            buildMap {
                for ((k, v) in (o as kotlinx.serialization.json.JsonObject)) {
                    OperatingPace.parse((v as kotlinx.serialization.json.JsonPrimitive).content)?.let { pace -> put(k, pace) }
                }
            }
        }

    /** 自动归档:多久没有新消息的对话自动归档;0 表示关闭(默认)。 */
    fun autoArchiveDays(): Int = prefs.getInt(AUTO_ARCHIVE_DAYS, 0).takeIf { it in AutoArchive.DAYS } ?: 0

    fun setAutoArchiveDays(days: Int) {
        prefs.edit().putInt(AUTO_ARCHIVE_DAYS, days.takeIf { it in AutoArchive.DAYS } ?: 0).commit()
    }

    /** 界面配色:跟随系统、一直浅色、一直深色(见 [ThemeMode])。界面跟着 [themeModeChanges] 当场换,不用重建。 */
    fun themeMode(): ThemeMode = ThemeMode.parse(prefs.getString(THEME_MODE, null))

    /** 外观的当前值,之后每次改动再发一次(设置页改的、任务里改的都一样)。 */
    fun themeModeChanges(): Flow<ThemeMode> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == THEME_MODE) trySend(themeMode())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(themeMode())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(THEME_MODE, mode.name).commit()
    }

    /**
     * 业务页用 React Native(开发者选项,本分支默认开:路线宣发版用 RN 页):开着时已迁到 RN 的业务页(见 `RnPages`)用 RN 实现,
     * 关着完全走旧 Compose 页,用来回退。只有开发包(debug、perf)能看到这个开关;正式包看不到开关,0.6.11.1 起读到的是默认值(开)。
     */
    fun rnBizPages(): Boolean = rnBizPagesAllowed && prefs.getBoolean(RN_BIZ_PAGES, RN_BIZ_PAGES_DEFAULT)

    fun setRnBizPages(on: Boolean) {
        prefs.edit().putBoolean(RN_BIZ_PAGES, on).commit()
    }

    /** 开关的当前值,之后每次改动再发一次(在开发者选项里切换,业务页当场换,不用重开)。 */
    fun rnBizPagesChanges(): Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == RN_BIZ_PAGES) trySend(rnBizPages())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(rnBizPages())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /**
     * 决策模型(开发者选项,见 docs/dev/decision-model.md):关 / 影子 / 启用。开发者选项里显示的档:手动选的;
     * 没选过时是这个包默认的上限(Dev 包影子;正式包启用,但每个场景实际只用后端下发的档,见 [decisionCap])。
     */
    fun decisionModel(): DecisionMode = decisionCap().mode

    fun setDecisionModel(mode: DecisionMode) {
        prefs.edit().putString(DECISION_MODEL, mode.wire).commit()
    }

    /**
     * 决策模型的上限,任务运行用它(经 [ai.xianhuang.agent.account.DecisionAccess.forRun] 按账号与后端状态收窄)。
     * 手动设过开发者选项的,以那个选择为上限(选了关就是关)。没设过时用这个包的默认:Dev 包影子;正式包跟着后端——
     * 每个场景实际的档是后端给它明确下发的,状态没取到、没下发这个场景都是关,后端改配置就能开关场景,不用再发 App。
     */
    fun decisionCap(): DecisionCap = DecisionMode.parse(prefs.getString(DECISION_MODEL, null))?.let { DecisionCap(it) } ?: decisionDefault

    /**
     * 允许 Huanger 改自己的设置(见 core 的 SelfConfig):模型与 Key、删数据不在允许之列。
     * 默认关;开着的时候任务里才有 settings_list、settings_set 这两件工具。
     */
    fun selfConfig(): Boolean = prefs.getBoolean(SELF_CONFIG, prefs.getBoolean(UNLOCK_OWN_APP, false))

    /** 0.7.1.2 起和解除限制里的「晃儿自身」合成一个开关:两边一起开关。 */
    fun setSelfConfig(on: Boolean) {
        prefs.edit().putBoolean(SELF_CONFIG, on).putBoolean(UNLOCK_OWN_APP, on).commit()
    }

    /**
     * 任务运行 › 删除前先问我(0.7.0.3 起;0.7.1.2 移出实验功能并改为默认开)。打开后,询问模式下点「确认永久删除」「删除」这类不可逆删除,和付款一样先停下问用户这一次;
     * 取消订单不在此列(它自己只确认一次)。关着时判定和现在一字不差。下一步起生效。
     */
    fun askBeforeDelete(): Boolean = prefs.getBoolean(ASK_BEFORE_DELETE, true)

    fun setAskBeforeDelete(on: Boolean) {
        prefs.edit().putBoolean(ASK_BEFORE_DELETE, on).commit()
    }

    /**
     * 解除限制(0.7.1,设置 › 确认与解除限制):三项默认都关。开启只能经解除限制页(看过风险说明、长按约 1.5 秒、没有任务在跑);
     * 关闭点一下就生效。只在手机上有人的运行里算数,见 core 的 SafetyUnlocks。
     */
    fun unlocks(): ai.xianhuang.agent.core.action.SafetyUnlocks = ai.xianhuang.agent.core.action.SafetyUnlocks(
        prefs.getBoolean(UNLOCK_SYSTEM, false), prefs.getBoolean(UNLOCK_SECRETS, false), selfConfig())

    /** ownApp 和「允许闲晃改自己的设置」是同一个开关(0.7.1.2),写的时候两边一起写。 */
    fun setUnlocks(u: ai.xianhuang.agent.core.action.SafetyUnlocks) {
        prefs.edit().putBoolean(UNLOCK_SYSTEM, u.systemSettings).putBoolean(UNLOCK_SECRETS, u.secrets)
            .putBoolean(UNLOCK_OWN_APP, u.ownApp).putBoolean(SELF_CONFIG, u.ownApp).commit()
    }

    /**
     * 确认卡超时按取消(0.7.1):0 = 关(默认,和以前一样等用户,最多 10 分钟后按用户不在收尾);
     * 大于 0 时先问卡、下单确认卡这么多秒没人选按「取消」处理,只作废那一张,任务接着做别的。
     */
    fun cardExpirySeconds(): Int = prefs.getInt(CARD_EXPIRY_SECONDS, 0)

    /**
     * 确认卡超时(0.7.1.2,设置 › 任务运行):等多久([cardWaitSeconds],默认 10 分钟)、到时怎么算([cardWaitCancelsTask]):
     * 按未回答(默认)= 只作废这一张卡,任务接着做别的;按任务取消 = 这次任务停下、交代停在哪一步。
     * 旧版「超时按取消」开着时的秒数沿用。
     */
    fun cardWaitSeconds(): Int = prefs.getInt(CARD_WAIT_SECONDS, prefs.getInt(CARD_EXPIRY_SECONDS, 0).takeIf { it > 0 } ?: CARD_WAIT_DEFAULT)

    fun setCardWaitSeconds(seconds: Int) {
        prefs.edit().putInt(CARD_WAIT_SECONDS, seconds.coerceIn(CARD_WAIT_MIN, CARD_WAIT_DEFAULT)).commit()
    }

    fun cardWaitCancelsTask(): Boolean = prefs.getBoolean(CARD_WAIT_CANCELS_TASK, false)

    fun setCardWaitCancelsTask(on: Boolean) {
        prefs.edit().putBoolean(CARD_WAIT_CANCELS_TASK, on).commit()
    }

    fun setCardExpirySeconds(seconds: Int) {
        prefs.edit().putInt(CARD_EXPIRY_SECONDS, seconds.coerceIn(0, 600)).commit()
    }

    /** 本机记下的已完成外卖单(订单结果卡出过的 food 单),判常规外卖用;只在本机,不上传。JSON 数组,新的在后。 */
    fun foodOrders(): String? = prefs.getString(FOOD_ORDERS, null)

    fun setFoodOrders(json: String) {
        prefs.edit().putString(FOOD_ORDERS, json).commit()
    }


    /** 悬浮胶囊:关闭、有任务时显示(默认)、一直显示。 */
    /** 用户点了「完全退出」:直到用户自己打开 App 之前,胶囊不显示、定时不触发、助手不被拉起(见 [ai.xianhuang.agent.quit.HuangerQuit])。 */
    fun quitRequested(): Boolean = prefs.getBoolean(QUIT_REQUESTED, false)

    fun setQuitRequested(on: Boolean) {
        prefs.edit().putBoolean(QUIT_REQUESTED, on).commit()
    }

    /** 主动能力(见 [ai.xianhuang.agent.proactive.ProactiveRuntime]):读所选 App 的通知;默认关。 */
    fun proactive(): Boolean = prefs.getBoolean(PROACTIVE, false)

    fun setProactive(on: Boolean) {
        prefs.edit().putBoolean(PROACTIVE, on).commit()
    }

    /** 主动能力开关的当前值,之后每次改动再发一次(胶囊据此才去取「值得提醒」的条数,关着时不建主动能力)。 */
    fun proactiveChanges(): Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == PROACTIVE) trySend(proactive())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(proactive())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** 悬浮胶囊:关闭、有任务时显示(默认)、一直显示。 */
    fun capsuleMode(): CapsuleMode = if (quitRequested()) CapsuleMode.Off else CapsuleMode.parse(prefs.getString(CAPSULE_MODE, null))

    fun setCapsuleMode(mode: CapsuleMode) {
        prefs.edit().putString(CAPSULE_MODE, mode.name).commit()
    }

    /** 胶囊开关的当前值,之后每次改动再发一次。 */
    fun capsuleModeChanges(): Flow<CapsuleMode> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // 清空全部设置时 key 为 null
            if (key == null || key == CAPSULE_MODE || key == QUIT_REQUESTED) trySend(capsuleMode())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(capsuleMode())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /**
     * 胶囊停在哪:左边还是右边、高度占可摆范围的比例;没拖过时在右边约三成高处(最上面会压住各页顶栏右侧的按钮)。
     * 老版本没拖过的也停在最上面(存的是 0):从没拖过(没记过边)的按新默认放。
     */
    fun capsuleDock(): CapsuleDock {
        // 一次性迁移:老版本默认停在最上面(存成 0,也会在点开收起时原样存回去),挪到新默认;之后用户拖到哪就是哪
        if (!prefs.getBoolean(CAPSULE_DOCK_V2, false)) {
            val e = prefs.edit().putBoolean(CAPSULE_DOCK_V2, true)
            if (prefs.getFloat(CAPSULE_HEIGHT, 0f) < 0.05f) e.putFloat(CAPSULE_HEIGHT, CapsuleDock.DEFAULT_FRACTION)
            e.apply()
            if (prefs.getFloat(CAPSULE_HEIGHT, 0f) < 0.05f) return CapsuleDock(sideOf(), CapsuleDock.DEFAULT_FRACTION)
        }
        return CapsuleDock(sideOf(), if (!prefs.contains(CAPSULE_HEIGHT)) CapsuleDock.DEFAULT_FRACTION else prefs.getFloat(CAPSULE_HEIGHT, CapsuleDock.DEFAULT_FRACTION).coerceIn(0f, 1f))
    }

    private fun sideOf() = if (prefs.getString(CAPSULE_SIDE, null) == DockSide.Left.name) DockSide.Left else DockSide.Right

    fun setCapsuleDock(dock: CapsuleDock) {
        prefs.edit().putString(CAPSULE_SIDE, dock.side.name).putFloat(CAPSULE_HEIGHT, dock.fraction).apply()
    }

    /**
     * 展开的卡片停在哪:上边在可摆范围里的比例(见 [ai.xianhuang.agent.capsule.CardDocking.release]);没记过时最高的卡片在正中。
     * 以前按固定高的卡片记的比例正好就是它的上边比例,照样读。
     */
    fun capsuleCardFraction(): Float = prefs.getFloat(CAPSULE_CARD_HEIGHT, CardDocking.DEFAULT_FRACTION).coerceIn(0f, 1f)

    fun setCapsuleCardFraction(fraction: Float) {
        prefs.edit().putFloat(CAPSULE_CARD_HEIGHT, fraction.coerceIn(0f, 1f)).apply()
    }

    companion object {
        const val PREFS = "feature_flags"
        const val QUIT_REQUESTED = "quit_requested"
        /** 每个任务步数上限能设的最大值;0/null 表示不限制。 */
        const val MAX_TASK_STEP_LIMIT = 500
        /** 定时任务最长运行时间可选的几档(分钟)。 */
        val TRIGGER_RUN_MINUTES = listOf(15, 30, 60, 120)
        /** 每任务沙箱命令累计时长可选的几档(分钟)。 */
        val SANDBOX_BUDGET_MINUTES = listOf(30, 60, 120, 240)
        /** 没设(或存了档位外的值)时按这个算,与 core 的 SANDBOX_BUDGET_MS 一致。 */
        val DEFAULT_SANDBOX_BUDGET_MINUTES = (ai.xianhuang.agent.core.cap.sandbox.SANDBOX_BUDGET_MS / 60_000L).toInt()
        private const val SPEED_FLAGS = "speed_flags"
        /** 本机手动设过的提速开关名(逗号分隔);没有这一项 = 一项也没手动设过。 */
        private const val SPEED_MANUAL = "speed_flags_manual"
        const val UHID_INPUT = "uhid_secondary_input"
        /**
         * 提速开关默认值的升级,按先后各做一次(键记下做过没有):v2 打开分级读屏、连续操作、按需看图;
         * v3 打开经验回放(学习改看结局判定之后路线才记得下来);v4 打开并行任务;v5 结构化压缩;v6 关掉经验回放(改为路书参考);v7 打开屏图原料;v8 成本分解;v9 四步法三项。
         */
        private val SPEED_UPGRADES: List<Pair<String, (SpeedFlags) -> SpeedFlags>> = listOf(
            "speed_defaults_applied_v2" to { f -> f.copy(inlineScreen = true, batchSteps = true, adaptiveVision = true) },
            "speed_defaults_applied_v3" to { f -> f.copy(replay = true) },
            // v4 打开并行:定时任务、多个对话各用各的副屏同时跑,不再排队等(安卓 14 以下、低内存设备仍只跑一个,见 ParallelCapability)
            "speed_defaults_applied_v4" to { f -> f.copy(parallelTasks = true) },
            // v5 结构化压缩摘要(目标/已确认的事实/进展/下一步)并按真实用量校准;屏幕差异(inlineScreen)确保打开
            "speed_defaults_applied_v5" to { f -> f.copy(structuredCompaction = true, inlineScreen = true) },
            // v6 关掉经验回放:路线不再照着机械执行;参考改用路书(见 core.lushu.LushuReference),本机记下的路线只作分享底稿;
            // 回放留在开发者选项的实验组,手动打开仍可用
            "speed_defaults_applied_v6" to { f -> f.copy(replay = false) },
            // v7 打开屏图原料(用户 2026-11-22 定:正式包也记):每步读屏存一份去隐私的界面骨架和「点了什么到了哪页」,只存本机;
            // 服务端下发 screenTrace=false 可以整体关掉
            "speed_defaults_applied_v7" to { f -> f.copy(screenTrace = true) },
            // v8 打开成本分解(小明 2026-11-23 定):每次运行多记一条 cost_breakdown(Token 与耗时按块拆),只记录不改行为;
            // 服务端下发 costTrace=false 可以整体关掉
            "speed_defaults_applied_v8" to { f -> f.copy(costTrace = true) },
            // v9 打开四步法三项(用户 2026-11-23 12:3x 定):路书提示、引擎照着点、骨架开局输入;材料来自打包的正式导出件(assets/assist)。
            // 服务端下发 playwayHint/playwayAuto/skeleton=false 可以各自关掉
            "speed_defaults_applied_v9" to { f -> f.copy(playwayHint = true, playwayAuto = true, skeleton = true) },
        )
        private const val PARALLEL_MAX = "parallel_max"
        /** 0.7.1.2 以前的用户开关;不再读,留着常量是为了说明为什么不读。 */
        const val PAGE_RULES = "page_rules"
        /** 0.7.1.2 起副屏加速默认开(按 App 关在运营后台)。 */
        const val PAGE_RULES_DEFAULT = true
        private const val PAGE_RULES_OVERRIDE = "page_rules_eval_override"
        private const val PAGE_ACCEL_SERVER = "page_accel_server"
        private const val REPLAY_SERVER = "replay_server"
        private const val REPLAY_LOCAL = "replay_local"
        private const val PAGE_RULES_SERVER_DEFAULT = "page_rules_server_default"
        private const val PAGE_CARDS_SERVER_MODE = "page_cards_server_mode"
        private const val PAGE_RULES_OFF = "page_rules_off"
        private const val TASK_STEP_LIMIT = "task_step_limit"
        private const val TRIGGER_RUN_LIMIT = "trigger_run_limit_minutes"
        private const val SANDBOX_BUDGET_LIMIT = "sandbox_budget_limit_minutes"
        private const val TASK_TOKEN_BUDGET = "task_token_budget"
        private const val PROACTIVE_DAILY_TOKEN_BUDGET = "proactive_daily_token_budget"
        private const val KEEP_SCREEN_ON = "keep_screen_on"
        private const val SPLASH_SKIP = "splash_skip"
        private const val CONTINUE_WHEN_LOCKED = "continue_when_locked"
        private const val MUTE_TARGET = "mute_target"
        private const val ANIMATIONS_OFF = "animations_off_in_tasks"
        const val SCREEN_OUTCOME_JUDGE = "screen_outcome_judge"
        /** 服务端开关表(`speed.rules`,见 ServerSwitchStore)里关看屏判结局用的键:下发 false 就关,不下发或 true 照本机开关。 */
        const val SCREEN_OUTCOME_JUDGE_REMOTE = "screenOutcomeJudge"
        /**
         * 0.7.2.7 新用户流程三个远程总闸(同一张服务端开关表):默认开,只认下发 false。
         * phoneUseAsk:首次用到手机操作时出询问卡(关掉退回直接报 phone_unavailable);
         * appAccessDefaultDeny:新开通用户应用访问默认不授权(关掉后照老用户「没记录的 App 照常」,已记下的授权不丢);
         * inquiryCard:晃儿自己发的询问卡(关掉不给 inquiry_card,ask_user 的 card=inquiry 退回决策卡)。
         */
        const val PHONE_USE_ASK_REMOTE = "phoneUseAsk"
        const val APP_ACCESS_DEFAULT_DENY_REMOTE = "appAccessDefaultDeny"
        const val INQUIRY_CARD_REMOTE = "inquiryCard"

        const val VERDICT_DISPLAY = "verdict_display"
        const val VERDICT_LEGACY_REMOTE = "verdictLegacy"
        const val VERDICT_EVIDENCE_REMOTE = "verdictEvidence"

        /** 判定显示方式:本机设过的优先,再看服务端开关表,都没有为默认「未确认」。 */
        fun verdictModeOf(local: String?, overrides: Map<String, Boolean>): ai.xianhuang.agent.ui.VerdictMode =
            ai.xianhuang.agent.ui.VerdictMode.ofWire(local) ?: when {
                overrides[VERDICT_LEGACY_REMOTE] == true -> ai.xianhuang.agent.ui.VerdictMode.Legacy
                overrides[VERDICT_EVIDENCE_REMOTE] == true -> ai.xianhuang.agent.ui.VerdictMode.Evidence
                else -> ai.xianhuang.agent.ui.VerdictMode.Unconfirmed
            }

        /** 服务端开关表里 [key] 没下发 false 就算开。 */
        fun remoteOn(overrides: Map<String, Boolean>, key: String): Boolean = overrides[key] != false
        private const val SCREEN_JUDGE_ALL_ENDS = "screen_judge_all_ends"
        private const val DELIVERY_FOLLOWUP = ai.xianhuang.agent.core.followup.DeliveryFollowup.SETTING_KEY
        private const val MESSAGE_REACTIONS = "message_reactions"
        private const val OPERATING_PACE = "operating_pace"
        private const val APP_PACE_OVERRIDES = "app_pace_overrides"
        private const val AUTO_ARCHIVE_DAYS = "auto_archive_days"
        private const val SELF_CONFIG = "self_config"
        const val ASK_BEFORE_DELETE = "ask_before_delete"
        const val UNLOCK_SYSTEM = "unlock_system_settings"
        const val UNLOCK_SECRETS = "unlock_secrets"
        const val UNLOCK_OWN_APP = "unlock_own_app"
        const val CARD_EXPIRY_SECONDS = "card_expiry_seconds"
        /** 确认卡超时按取消开着时的建议时限(秒)。 */
        const val CARD_EXPIRY_SUGGESTED = 30
        const val CARD_WAIT_SECONDS = "card_wait_seconds"
        const val CARD_WAIT_CANCELS_TASK = "card_wait_cancels_task"
        /** 确认卡默认等 10 分钟(和以前等用户的上限一样);最短 30 秒。 */
        const val CARD_WAIT_DEFAULT = 600
        const val CARD_WAIT_MIN = 30
        /** 设置里可选的等待时长(秒)。 */
        val CARD_WAIT_CHOICES = listOf(30, 60, 180, 300, 600)
        private const val FOOD_ORDERS = "food_orders"
        private const val PROACTIVE = "proactive"
        private const val THEME_MODE = "theme_mode"
        const val RN_BIZ_PAGES = "rn_biz_pages"
        const val DECISION_MODEL = "decision_model"
        /** 业务页用 RN 的默认值:路线宣发版(需求 24–29)用 RN 新版页面,默认开;旧 Compose 页冻结,只作回退。 */
        const val RN_BIZ_PAGES_DEFAULT = true
        private const val CAPSULE_MODE = "capsule_mode"
        private const val CAPSULE_SIDE = "capsule_side"
        private const val CAPSULE_HEIGHT = "capsule_height"
        private const val CAPSULE_DOCK_V2 = "capsule_dock_v2"
        private const val CAPSULE_CARD_HEIGHT = "capsule_card_height"

        fun get(context: Context) = FeatureFlags(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))

        /**
         * 本机环境(品牌、已装 App 的版本号),按范围下发的开关用它判命中。App 启动时由 HuangerApp 设上
         * ([ServerSwitchStore.ruleContext]);没设(单测)时品牌为空、读不到版本,写了品牌或版本范围的细分行一条都不命中。
         */
        @Volatile var deviceContext: () -> ai.xianhuang.agent.core.cap.phone.pagerule.RuleContext =
            { ai.xianhuang.agent.core.cap.phone.pagerule.NO_RULE_CONTEXT }
    }
}
