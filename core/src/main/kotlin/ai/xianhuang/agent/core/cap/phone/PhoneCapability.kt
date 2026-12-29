package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.capability.Capability
import ai.xianhuang.agent.core.capability.CapabilityKey
import ai.xianhuang.agent.core.capability.CapabilityStatus
import ai.xianhuang.agent.core.capability.Paced
import ai.xianhuang.agent.core.uistate.DwellStop
import ai.xianhuang.agent.core.uistate.IdleScroll
import ai.xianhuang.agent.core.uistate.dwellStopped
import ai.xianhuang.agent.core.capability.PromptEnv
import ai.xianhuang.agent.core.uistate.Surface
import ai.xianhuang.agent.core.observation.Look
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.PACKAGE_NAME_RE
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.EffectKind
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.sessions
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 手机:手机那一套屏幕工具、打开 App 与链接。
 * [pacing] 是在 App 里一步一步操作的节奏(见 [AppPacing]):改动屏幕的动作之前补足停留,限制浏览快慢的 App 屏数有上限;
 * [appTempo] 按包名给出这个 App 的实际节奏([AppTempo]),[appCapped] 说哪些 App 限制浏览快慢(计屏数、受上限);
 * [idle] 给了时新的一屏上的停留里轻轻滚几下(见 [IdleScroll])。
 */
internal class PhoneCapability(
    val screen: ScreenPort,
    /** 提速开关 deepLinks:提供打开链接的工具。 */
    val deepLinks: Boolean,
    pacing: AppPacing = AppPacing.Off,
    appTempo: (String) -> AppTempo = { AppTempo.NORMAL },
    appCapped: (String) -> Boolean = { false },
    idle: IdleScroll? = null,
    val comparisonHost: ai.xianhuang.agent.core.child.PhoneComparisonHost? = null,
) : Capability {
    val dwell = AppDwell(pacing, appTempo, appCapped, idle)

    override val id = PHONE
    private val tools = PhoneGroup.tools

    override val folds = true

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    /**
     * 明显要在手机 App 里办的事(打开某个 App、点外卖、发消息……)开局就展开手机组:系统提示词与工具列表在第一步就定下,
     * 不在中途展开改动缓存前缀(OpenAI 兼容格式里工具排在所有消息前面,中途追加工具照样让消息缓存失效)。
     */
    override fun preload(task: String): Boolean = APP_TASK.containsMatchIn(task) && !WEB_TASK.containsMatchIn(task)

    override fun preloadTools(task: String): List<String> = systemActionTools(task) +
        // 比价沿用 [wantsParallelCompare](口语比价),再认点名两个平台说「比」的(COMPARE_TASK);各办各的另给 phone_parallel_run
        if (comparisonHost == null) emptyList()
        else if (wantsParallelCompare(task) || COMPARE_TASK.containsMatchIn(task)) listOf("phone_parallel_compare")
        else if (PARALLEL_TASK.containsMatchIn(task)) listOf("phone_parallel_run") else emptyList()

    /**
     * [wantsParallelCompare] 只认得名单里的 App,点名了名单外的一家(「华住会上最便宜的酒店是哪家、多少钱」)会当成一个都没点名;
     * 开局动手之前按真点名了几个(见 [ai.xianhuang.agent.core.knowledge.NamedApps.spoken])再核一次。说到别的平台的(「和别家比比」「多平台」)
     * 照旧算跨 App;只说「几家」的多半是店。
     */
    override fun comparesWithinOneApp(task: String, spoken: List<String>): Boolean {
        if (CROSS_PLATFORM.containsMatchIn(task) || OTHER_PLATFORMS.findAll(task).any { it.value != SOME_SHOPS }) return false
        val more = PRICE_APPS.findAll(task).map { it.value.lowercase() }.distinct().filter { p -> spoken.none { p in it } }
        return spoken.size + more.count() == 1
    }

    override fun tools(): List<AgentTool> = tools

    /**
     * 要跨 App 比的话:比价、比较价格、多平台,或点名两个以上平台再说「比(一下/比)」(真机 XH2-013:
     * 「在拼多多和淘宝比一下抽纸」没写「价格」,原来认不出,模型只好一家一家看)。
     */
    private val COMPARE_TASK = Regex("比价|比较.*价格|多平台|compare.*price|(拼多多|淘宝|天猫|京东|抖音|美团|饿了么|闲鱼|唯品会|苏宁).{0,6}(和|跟|与|、|还有).{0,6}(拼多多|淘宝|天猫|京东|抖音|美团|饿了么|闲鱼|唯品会|苏宁).{0,12}比", RegexOption.IGNORE_CASE)

    /**
     * 点名两个 App 再说「都/分别/同时/各自」去查、看(「美团和饿了么分别查一下配送费」):几块屏同时各办各的。
     * 「同时/分别」也可以说在前头(「同时用高德地图和百度地图分别查一下…」,0.7.2.2 公共机 q06ib3 没认出来,串着跑了)。
     */
    private val PARALLEL_TASK = Regex("($PARALLEL_APPS).{0,6}(和|跟|与|、|还有).{0,6}($PARALLEL_APPS).{0,8}(都|分别|同时|各自|各).{0,4}(查|看|找|搜)|" +
        "(同时|分别|各自|一起)(用|在|打开|开)?.{0,2}($PARALLEL_APPS).{0,6}(和|跟|与|、|还有).{0,6}($PARALLEL_APPS).{0,10}(查|看|找|搜|比)")

    override val family = PHONE_FAMILY

    /** 明说要「同时」在点名的几个 App 里各办各的(给 [ai.xianhuang.agent.core.tool.ToolDispatcher.preload] 定开局拦串行用)。 */
    internal fun wantsParallelRun(task: String): Boolean = PARALLEL_TASK.containsMatchIn(task)

    override val surface = Surface(PHONE_FAMILY, screen, declaredTarget = { app ->
        if (!PACKAGE_NAME_RE.matches(app)) throw ArgError("app", "must be an Android package name")
        app
    }, targetNote = "the exact package name of the app")

    /**
     * 手机一段跟着打开、列出 App 的工具走;手机那一组收着时不给。
     * 应用访问的规则只在用户禁用了 App(或设置读不出来)时接在后面:名单为空时手机工具不会因它被拒,模型用不着这段。
     */
    override fun sections(env: PromptEnv): List<String> {
        if (!env.isOpen(id) || tools.none { it.verb in SECTION_VERBS && it.name in env.offered }) return emptyList()
        val access = screen.appAccess.current()
        return listOfNotNull(
            env.gate(Prompts.capability(PHONE)),
            Prompts.capability(APP_ACCESS).takeIf { !access.available || access.blocked.isNotEmpty() },
        )
    }

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        dwell.onIdleScroll = { ctx.sessions[id]?.movedByHuanger() }
    }

    /** 用户答过话:限制浏览快慢的 App 的屏数重新算(用户答应了接着看)。 */
    override fun onUserAnswered(ctx: ToolContext) = dwell.userAnswered()

    /** App 里的对外动作做成之后,这个 App 不再设屏数上限(成批联系、投递做到 App 自己的上限为止)。 */
    override fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) = dwell.outwardEnd(site, done)

    /**
     * 改动屏幕的动作之前按 App 里的节奏停:此刻在哪个 App、这一屏多少字按模型最近读到的那一屏算。
     * 在 App 里换屏的动作(点、滑、返回、按键、手势)在限制浏览快慢的 App 里到了屏数上限就不做,报 page_limit;打字、清空、滚动、
     * 拨滚轮、打开别的 App 和对外动作本身不拦。接下来的动作不按屏上的位置做(返回、按键、按方向滚)时,停留里可以轻轻滚几下。
     */
    override suspend fun beforeWrite(ctx: ToolContext, verb: Verb?, outward: Boolean): Paced {
        if (!dwell.paced) return Paced.NONE
        val shown = ctx.sessions[id]?.lastSnapshot
        return try {
            val d = dwell.before(shown?.packageName, shown?.let(::textChars) ?: 0, gate = !outward && verb in BROWSES,
                port = screen.takeIf { verb in IDLE_BEFORE })
            Paced(d.waitMs, d.idleScrolls)
        } catch (e: DwellStop) {
            Paced(stop = dwellStopped(e))
        }
    }

    /** 动作做完:界面大变或换了 App 算换到了新的一屏(往下滚读同一页余下的内容不算进屏数)。 */
    override fun afterWrite(ctx: ToolContext, verb: Verb?, result: JsonObject) {
        if (!dwell.paced) return
        val effect = result["effect"] as? JsonObject
        val kind = EffectKind.of((effect?.get("kind") as? JsonPrimitive)?.contentOrNull)
        val newScreen = kind == EffectKind.Done || kind == EffectKind.PlaceChanged
        val app = (effect?.get("to") as? JsonPrimitive)?.contentOrNull ?: ctx.sessions[id]?.lastSnapshot?.packageName
        dwell.after(app, newScreen, counts = verb != Verb.Scroll)
    }

    /** 再看一眼:此刻手机上那个 App 的界面状态。 */
    override suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? = ctx.sessions[id]?.freshLook(withImage)

    /** 打开 App 之后在后台盯晚来的开屏广告(见 [SplashAdSkipper.watch]);再打开 App 时换掉。 */
    var splashWatch: kotlinx.coroutines.Job? = null

    /** 系统命令连着失败了几次;成功一次清零。 */
    var commandFailures = 0

    companion object {
        val KEY = CapabilityKey<PhoneCapability>(PHONE)
        private val SECTION_VERBS = setOf(Verb.LaunchApp, Verb.ListApps)

        /** 应用访问规则那一段(capabilities/app-access.md)。 */
        private const val APP_ACCESS = "app-access"

        /** 在 App 里换屏的动作:受限制浏览快慢的 App 的屏数上限拦。 */
        private val BROWSES = setOf(Verb.Tap, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.PhoneGesture, Verb.PhoneDrag)

        /** 不按屏上的位置做的动作:之前的停留里轻轻滚几下不会让它点偏。 */
        private val IDLE_BEFORE = setOf(Verb.Back, Verb.PressKey, Verb.Scroll)

        /** 一屏上给人看的字数(输入框里的字、提示语不算)。 */
        internal fun textChars(s: ScreenSnapshot): Int =
            s.elements.filter { !it.editable && !it.hint }.sumOf { it.name.codePointCount(0, it.name.length) }

        /** 手机一组可能提供的全部工具。 */
        fun tools(): List<AgentTool> = PhoneGroup.tools
    }
}

/** 本任务的手机能力。 */
internal val ToolContext.phone: PhoneCapability get() = this[PhoneCapability.KEY]!!

/**
 * 开局就展开手机组的说法:点名常用 App,或明显要在 App 里操作。单说「日程」不算(闲晃自己的日程页,用 plan_add),
 * 「手机/系统/自带的日程」算。
 */
private val APP_TASK = Regex(
    "(?:App|APP|app|应用)里|微信|美团|淘宝|天猫|京东|拼多多|抖音|快手|小红书|携程|高德|大众点评|饿了么|闲鱼|支付宝|滴滴|" +
        "飞书|钉钉|闹钟|日历|(?:手机|系统|自带)(?:里|上)?(?:的)?日程|点外卖|叫外卖|打车|叫车|发微信|回微信"
)
/** 「几个 App 同时各办各的」认得的 App 名。 */
private const val PARALLEL_APPS = "拼多多|淘宝|天猫|京东|抖音|美团|饿了么|闲鱼|唯品会|苏宁|顺丰|菜鸟|高德|百度地图|百度|滴滴|携程|飞猪|12306|大众点评|小红书"

/** 说了用网页/浏览器做的不算。 */
private val WEB_TASK = Regex("网页|网站|浏览器|https?://|\\.com\\b")

// 要在几个 App 之间比价的说法:phone_parallel_compare 一直作为手机组入口给着,命中这里时第一次 phone_launch_app 会被拦一次、
// 提示改用并行比价(0.6.14 真机 OPPO A3x:「帮我比一下京东和淘宝上 AirPods 的价格」判断为真、工具也在,模型却直接一个个开 App)。
// 「比价」之外,口语的「比一下/比比…价格」「…和…哪个便宜」「看看哪家便宜」也算(0.6.14 真机补测:
// 「帮我比一下京东和淘宝上 X 的价格」没给工具)。判断见 [wantsParallelCompare]。

/** 明说了跨平台比:不管点没点名 App 都给。 */
private val CROSS_PLATFORM = Regex("多平台|跨平台|全网最低|全网比价|compare.*price|price.*compar", RegexOption.IGNORE_CASE)

/** 说到别的平台(「和别家比比价格」「各平台哪个便宜」):跟着比价格的说法时,只点名一个 App 也算。 */
private val OTHER_PLATFORMS = Regex(
    "各(个|大)?平台|几个平台|几家平台|哪个平台|哪家平台|别家|其他家|其它家|其他平台|其它平台|别的平台|" +
        "其他(App|应用)|其它(App|应用)|别的(App|应用)|几家|全网",
    RegexOption.IGNORE_CASE,
)

/** 价格的说法(不用单个「价」字,免得「评价」「价值」也算)。 */
private const val PRICE_WORDS = "价格|价钱|价位|售价|标价|报价|到手价|优惠价|多少钱|便宜|划算|实惠|更贵|贵不贵|哪个贵|哪家贵"

/** 比价格的说法:「比价」,或「比一下/对比/哪个/哪家…」后面跟着价格的说法,或「价格对比/比一下」。 */
private val PRICE_COMPARE = Regex(
    "比价|(比一下|比比|比一比|比下|对比|比较|哪个|哪家|哪里|哪儿|哪边|谁家|谁).{0,30}($PRICE_WORDS)|" +
        "(价格|价钱|到手价).{0,6}(对比|比较|比一下|比比|比一比)",
)

/** 没点名 App 时也说明是要比几家的说法(「看看哪家便宜」「帮我比价」);「哪个便宜」可能是同一家店里比两件东西,不算。 */
private val IMPLIED_STORES = Regex("比价|哪家|哪里|哪儿|哪边|谁家")

/** 购物、外卖、出行等能比价的 App 名。 */
private val PRICE_APPS = Regex(
    "京东|淘宝|天猫|拼多多|美团|饿了么|抖音|快手|小红书|闲鱼|唯品会|苏宁|得物|当当|盒马|叮咚|朴朴|多点|山姆|大众点评|" +
        "携程|飞猪|去哪儿|同程|滴滴|高德|花小猪|曹操|T3",
)

/**
 * [task] 是不是要在几个 App 之间比价。
 * 明说跨平台的算;比价格的说法里点名了两个以上的 App、或说到别的平台的算;一个 App 都没点名时,说「哪家/哪里/比价」也算;
 * 只点名一个 App(「淘宝上这两款耳机哪个便宜」「美团上哪家奶茶便宜」)是在一家里挑,不算。
 */
internal fun wantsParallelCompare(raw: String): Boolean {
    // 0.7.2.12 c-money(M1-13):「价格无所谓」「贵点没关系」「不用管便宜不便宜」说的是不比价,先去掉再判
    val task = PRICE_DONT_CARE.replace(raw, "")
    if (CROSS_PLATFORM.containsMatchIn(task)) return true
    if (!PRICE_COMPARE.containsMatchIn(task)) return false
    if (OTHER_PLATFORMS.containsMatchIn(task)) return true
    return when (PRICE_APPS.findAll(task).map { it.value }.distinct().count()) {
        0 -> IMPLIED_STORES.containsMatchIn(task)
        1 -> false
        else -> true
    }
}

/** [OTHER_PLATFORMS] 里说店也说得通的那一个。 */
private const val SOME_SHOPS = "几家"

/** 不在乎价格的说法:「价格无所谓」「价格贵点没关系」「不用管便宜不便宜」「不看价格」。 */
private val PRICE_DONT_CARE = Regex(
    "($PRICE_WORDS|价|贵点|贵一点|贵些)[^，,。；;]{0,6}(无所谓|没关系|不重要|不在乎|不是问题|随便|都行|不管)|" +
        "(不用|不要|不必|别|不)(管|在乎|考虑|看|计较)[^，,。；;]{0,4}($PRICE_WORDS|价)[^，,。；;]{0,6}",
)

/** 要设闹钟、加手机日历的说法:开局就给经系统标准接口做的那个工具(见 [PhoneCapability.preloadTools])。 */
private val ALARM_TASK = Regex("闹钟|叫醒|起床铃")
/**
 * 明说手机日历的才算(「日历」「加到日历」「手机/系统/自带的日程」)。单说「日程」「行程提醒」是闲晃自己的日程页,
 * 用常驻的 plan_add 记(0.7.1 真机:「帮我记一下明天的日程」开局给了 phone_add_calendar_event,第 1 步就去操作手机)。
 * 和 TaskSpec 的 PHONE_CALENDAR 同一口径。
 */
private val CALENDAR_TASK = Regex("日历|(?:手机|系统|自带)(?:里|上)?(?:的)?日程")
private val WRITE_WORDS = Regex("新建|建一个|建个|添加|加一个|加个|设一个|设个|设置|定一个|定个|创建|记一下|提醒我")
/**
 * 真要给人发短信的说法(发短信给、编辑短信、短信草稿);「发票」里的发、表单里的「短信通知」「短信发送」选项不算。
 */
internal val SMS_TASK = Regex("(发|编写|编辑|写|回)(一|个|条|一条)*短信|短信(草稿|给|告诉|通知(他|她|对方))|给.{1,12}发(一|个|条)*短信")

/** 闹钟、日程的写操作开局给哪些工具:收着时模型常以为只能去时钟、日历的界面里一格格拨。 */
internal fun systemActionTools(task: String): List<String> {
    if (WEB_TASK.containsMatchIn(task)) return emptyList()
    if (SMS_TASK.containsMatchIn(task)) return listOf("phone_compose_sms")
    if (!WRITE_WORDS.containsMatchIn(task)) return listOfNotNull("phone_set_alarm".takeIf { ai.xianhuang.agent.core.agent.InstantReminder.wanted(task) })
    return listOfNotNull(
        // 即时提醒(「40分钟后提醒我拿衣服」「7点叫醒我」)默认定闹钟:开局就给,收着时模型手里没有它只会记日程(0.7.2 c0a46013)
        "phone_set_alarm".takeIf { ALARM_TASK.containsMatchIn(task) || ai.xianhuang.agent.core.agent.InstantReminder.wanted(task) },
        "phone_add_calendar_event".takeIf { CALENDAR_TASK.containsMatchIn(task) },
    )
}
