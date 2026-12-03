package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.privacy.Pii
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteStep
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * 路书 v3 上传体(PUT /v1/huanger/routebook/drafts,后端 docs/routebook-v3-contract.md):原始控件树,服务端在内存里去隐私。
 * 字段名、上限照抄后端 routebook-scrub.ts 的 rawTreeSchema 与 draftBody(strict,多一个键 400)。
 * 上传前本机只用 Pii 规则遮盖格式类敏感信息(号码、证件、卡号、邮箱、密钥……),其余交给服务端。
 */

/** 一段界面文字和它的来源:label 控件名 / App 固定文字;input、chat、notification、list 整段遮盖;other 只过规则和模型。 */
@Serializable
data class DraftNode(val text: String, val kind: String)

@Serializable
data class DraftScreen(val packageName: String?, val nodes: List<DraftNode>)

/** 点的控件。[editable] 输入框为 true(它的名字可能就是用户填的值);[value] 输入框里的值,只用于服务端遮盖与检查,不入库。 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DraftTarget(
    val role: String,
    val name: String,
    val resourceId: String?,
    val bounds: List<Int>,
    val ordinal: Int,
    val uniqueAtRecord: Boolean = false,
    val editable: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val value: String? = null,
)

@Serializable
data class DraftStep(val tool: String, val args: JsonObject, val target: DraftTarget?, val before: DraftScreen, val after: DraftScreen)

@Serializable
data class DraftTree(val packages: List<String>, val appVersions: Map<String, String>, val steps: List<DraftStep>)

/** 上传体的达成判定:[achieved] App 判定是否达成(停在付款确认页也算),[judge] 判定模型名。 */
@Serializable
data class SharedGoal(val achieved: Boolean, val judge: String)

/** 分享时的手机(设备头缺的项用它补)。 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DraftDevice(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val brand: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val model: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val osVersion: String? = null,
)

/**
 * 一段(一段一个 App,0.7.2 契约 §2.2):按 tree.steps 的下标区间 [from, to)(左闭右开)引用,不重复传控件。
 * [goal] 是这一段的原话(服务端和 task 一样去隐私);[outputs] 只有键名和类型,没有值;
 * [money]、[result] 是引擎实际记下的(见 [CardWire]、[StepResult]),是卡片 steps[].money / result 的唯一来源。
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DraftSegment(
    val n: Int,
    @kotlinx.serialization.SerialName("package") val packageName: String,
    val from: Int,
    val to: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val goal: String? = null,
    val outputs: List<CardOutput> = emptyList(),
    val money: String = CardWire.MONEY_NONE,
    val result: String = StepResult.OK,
)

/**
 * 这次怎么触发的(App 原样上报,服务端粗化,契约 §2.3):now / at(精确时刻 [at] 毫秒)/ recurring([days]、[timeOfDay])/
 * after([anchor]、[offset]、[window])/ condition([describe])。[days] 是 "daily|weekdays|weekends" 或周几数组。
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DraftTrigger(
    val kind: String = CardWire.TRIGGER_NOW,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val at: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val days: JsonElement? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val timeOfDay: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val anchor: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val offset: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val window: TriggerWindow? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val describe: String? = null,
) {
    companion object {
        val NOW = DraftTrigger()
    }
}

/** 没办成时卡在哪(契约 §1.1 Failure):[stuckStep] 是段号(1 起),[stuckReason] 见 [StuckReason]。 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DraftFailure(
    val stuckStep: Int,
    val stuckReason: String,
    val stuckApp: String,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val appVersion: String? = null,
) {
    val userCancel: Boolean get() = stuckReason == StuckReason.USER_CANCEL
}

/**
 * 上传请求体。[session]、[source]、[device] 没有时不写这个键。
 * 0.7.2 起新 App 一律带 [outcome](带了才算新 App 上传,没办成的也收)、[engine]、[segments]、[trigger];
 * 没办成的还带 [failure](契约 §2.1)。老形状(这几个键都不写)服务端照旧处理。
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DraftBody(
    val consent: String = RoutebookRules.CONSENT,
    val task: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val session: String? = null,
    val goal: SharedGoal,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val source: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val device: DraftDevice? = null,
    val tree: DraftTree,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val outcome: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val engine: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val segments: List<DraftSegment>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val trigger: DraftTrigger? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val failure: DraftFailure? = null,
)

/** 本机路线 → 原始控件树与给用户看的预览。 */
object RouteDraft {
    /** 一次读屏内的编号、点坐标时的自由说明、给模型的理由:不上传(和服务端无关,也没用)。 */
    private val DROPPED = setOf("ref", "snapshotId", "reason", "located", "label", "seen")
    /** 参数里这些键是用户原样输入(与服务端 INPUT_KEYS 一致)。 */
    private val INPUT_KEYS = Regex("^(text|query|value|content|input|keyword|keywords|message)$", RegexOption.IGNORE_CASE)
    private val PACKAGE = RoutebookRules.PACKAGE

    /** 聊天、社交类 App:屏上文字按聊天内容(chat)标,服务端整段遮盖。 */
    val CHAT_APPS = listOf("com.tencent.mm", "com.tencent.mobileqq", "com.tencent.tim", "com.tencent.wework", "com.alibaba.android.rimet", "com.ss.android.lark")
    fun chatApp(pkg: String?): Boolean = pkg != null && CHAT_APPS.any { pkg == it || pkg.startsWith("$it.") }

    private val json = Json { encodeDefaults = true; explicitNulls = true }
    fun encode(body: DraftBody): String = json.encodeToString(DraftBody.serializer(), body)

    /** 任务标签:原话(槽值照原样,服务端会去隐私),格式类敏感信息先遮盖;长度按服务端 2–200 字截。 */
    fun task(goal: String): String = Pii.mask(goal.trim()).take(RoutebookRules.TASK_MAX).let { if (it.length < RoutebookRules.TASK_MIN) "$it▢" else it }

    /**
     * 0721:这次用户搜过、输过的具体词(「小米手环9」「iPhone Duo 512G」)。上传时原话、段原话、控件名、屏上文字里的这些词
     * 一律换成 ▢(填空,服务端 routebook-scrub.ts premask 的 MASK;卡片生成再把 ▢ 写成〈商品〉这类槽,用的人在对话里补)。
     * 来源:路线每步、以及整轮运行里(并行比价子任务、没记进这条路线的段)输入框里填的文字,槽换回这次的值。
     * 服务端只认「这条路线里」填过的值是用户输入:路线里没有输入那一步的段(读价的段)原话照留商品名,会被检查模型打回(真机 run3)。
     */
    fun typedWords(route: Route, goal: String, events: List<ai.xianhuang.agent.core.record.RunEvent> = emptyList()): List<String> {
        val values = PrivacyRules.slotValues(route.template, goal, route.slots).orEmpty()
        val fromRoute = route.steps.mapNotNull { typedOf(it.argsJson)?.let { t -> fill(t, values) } }
        val fromRun = events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.ActionTarget>().mapNotNull { typedOf(it.argsJson) }
        return (fromRoute + fromRun + values).map { it.trim() }
            .filter { it.codePointCount(0, it.length) >= MIN_BLANK && !SLOT.matches(it) && it != Pii.MASK }
            .distinct().sortedByDescending { it.length }
    }

    /** 把 [words] 换成 ▢(长的先换,连着的 ▢ 合成一个,和服务端 collapse 同口径)。 */
    fun blank(text: String, words: List<String>): String =
        if (words.isEmpty()) text else words.fold(text) { acc, w -> acc.replace(w, Pii.MASK, ignoreCase = true) }.replace(COLLAPSE, Pii.MASK)

    private fun typedOf(argsJson: String): String? =
        (runCatching { Json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull())?.entries
            ?.firstOrNull { INPUT_KEYS.matches(it.key) }?.let { (it.value as? JsonPrimitive)?.contentOrNull }

    /** 上传体里的公开文字(原话、段原话、控件名、屏上文字)把这次填过的词换成 ▢;参数里的输入原样上传(服务端按键名整段遮,并据此核对残留)。 */
    fun blanked(tree: DraftTree, words: List<String>): DraftTree {
        if (words.isEmpty()) return tree
        fun screen(s: DraftScreen) = s.copy(nodes = s.nodes.map { it.copy(text = blank(it.text, words)) })
        return tree.copy(steps = tree.steps.map { st ->
            st.copy(target = st.target?.let { t -> t.copy(name = blank(t.name, words)) }, before = screen(st.before), after = screen(st.after))
        })
    }

    fun blankedTask(task: String, words: List<String>): String =
        blankSpoken(task, words).let { if (it.length < RoutebookRules.TASK_MIN) "$it▢" else it }

    /**
     * 原话、段原话:先按整词换;整词对不上时(语音转写「iPhone多512G」vs 输入的「iPhone Duo 512G」)
     * 再把词里 ≥3 个字的片段(按空格、中英文边界切)各自换成 ▢。只用于原话,不碰控件名(免得把规格按钮「512G」误遮)。
     */
    fun blankSpoken(text: String, words: List<String>): String {
        var out = blank(text, words)
        for (w in words) if (!out.contains(w, ignoreCase = true)) {
            TOKEN.findAll(w).map { it.value }.filter { it.codePointCount(0, it.length) >= MIN_TOKEN }.sortedByDescending { it.length }
                .forEach { t -> out = out.replace(t, Pii.MASK, ignoreCase = true) }
        }
        return out.replace(COLLAPSE, Pii.MASK)
    }

    /** 路线 → 控件树;认不出 App(没有合格包名)为 null。 */
    fun tree(route: Route, goal: String): DraftTree? {
        val values = PrivacyRules.slotValues(route.template, goal, route.slots).orEmpty()
        val stepPackages = route.steps.flatMap { listOfNotNull(it.before.packageName, it.after.packageName) }
        val packages = (route.packages + stepPackages).filter { PACKAGE.matches(it) }.distinct().take(RoutebookRules.MAX_PACKAGES)
        if (packages.isEmpty()) return null
        val chat = packages.any(::chatApp)
        val versions = route.appVersions.filter { (k, v) -> k in packages && v.length <= RoutebookRules.APP_VERSION_MAX }
        val steps = route.steps.take(RoutebookRules.MAX_STEPS).map { step(it, values, chat) }
        return DraftTree(packages, versions, steps)
    }

    private fun fill(text: String, values: List<String>): String =
        SLOT.replace(text) { m -> values.getOrNull(m.groupValues[1].toInt() - 1) ?: m.value }

    private fun step(s: RouteStep, values: List<String>, chat: Boolean): DraftStep {
        val raw = runCatching { Json.parseToJsonElement(s.argsJson) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
        val args = JsonObject(raw.filterKeys { it !in DROPPED }.mapValues { (k, v) -> arg(k, v, values) })
        val typed = raw.entries.firstOrNull { INPUT_KEYS.matches(it.key) }?.let { (it.value as? JsonPrimitive)?.contentOrNull }?.let { fill(it, values) }
        val editable = typed != null || UiSteps.verbByName(s.tool) == ai.xianhuang.agent.core.tool.Verb.TypeText
        val target = s.target?.let { t ->
            DraftTarget(t.role.take(RoutebookRules.ROLE_MAX), Pii.mask(fill(t.name, values)).take(NAME_MAX), t.resourceId?.take(RoutebookRules.RESOURCE_ID_MAX)?.takeIf { it.isNotBlank() },
                t.bounds.take(RoutebookRules.BOUNDS_MAX), t.ordinal.coerceIn(0, RoutebookRules.ORDINAL_MAX), t.uniqueAtRecord,
                editable, typed?.let { Pii.mask(it).take(VALUE_MAX) })
        }
        val stepChat = chat || chatApp(s.before.packageName) || chatApp(s.after.packageName)
        return DraftStep(s.tool.take(RoutebookRules.TOOL_MAX), args, target, screen(s.before, stepChat), screen(s.after, stepChat))
    }

    /** 文字参数:槽换回这次的值(服务端按键名认用户输入、整段遮盖),格式类敏感信息先遮盖。 */
    private fun arg(@Suppress("UNUSED_PARAMETER") k: String, v: JsonElement, values: List<String>): JsonElement {
        val p = v as? JsonPrimitive ?: return v
        if (!p.isString) return p
        val text = fill(p.content, values)
        return JsonPrimitive(Pii.mask(text))
    }

    private fun screen(a: Anchors, chat: Boolean): DraftScreen = DraftScreen(
        a.packageName?.takeIf { PACKAGE.matches(it) },
        a.texts.filter { it.isNotBlank() }.take(NODES_MAX).map { DraftNode(Pii.mask(it).take(NODE_TEXT_MAX), if (chat) "chat" else "other") },
    )

    /** 给用户看的逐步说明(输入的内容写成 ▢,服务端也会整段遮盖)。 */
    fun preview(route: Route): List<PreviewStep> = route.steps.take(RoutebookRules.MAX_STEPS).map(::previewStep)

    fun previewStep(s: RouteStep): PreviewStep {
        val args = runCatching { Json.parseToJsonElement(s.argsJson) as? JsonObject }.getOrNull()
        fun arg(k: String) = (args?.get(k) as? JsonPrimitive)?.contentOrNull
        val what = s.target?.name?.takeIf { it.isNotEmpty() }?.let { if (SLOT.containsMatchIn(it)) Pii.MASK else Pii.mask(it) } ?: arg(DESCRIBED_ELEMENT)?.let(Pii::mask)
        return when (s.tool.substringAfter('_', s.tool)) {
            "launch_app" -> PreviewStep("打开 App", "打开 App ${arg("package") ?: s.after.packageName ?: ""}".trim())
            "open_link" -> PreviewStep("打开", "打开${arg("action")?.let { "系统设置页" } ?: "App 详情页"}")
            "tap" -> PreviewStep("点击", what?.let { "点击『$it』" } ?: unnamedTap(s.target?.role, s.target?.bounds, args, s.before.texts, s.after.texts))
            "type_text" -> PreviewStep("输入", "输入${Pii.MASK}" + (what?.let { "到『$it』" } ?: ""))
            "clear_text" -> PreviewStep("清空", "清空输入框")
            "scroll" -> PreviewStep("滚动", "向${dir(arg("direction"))}滚动")
            "swipe" -> PreviewStep("滑动", "在屏幕上滑动")
            "back" -> PreviewStep("返回", "返回上一页")
            "press_key" -> PreviewStep("按键", "按键 ${arg("key") ?: ""}".trim())
            else -> PreviewStep("操作", s.tool)
        }
    }

    private fun dir(d: String?) = when (d) { "up" -> "上"; "down" -> "下"; "left" -> "左"; "right" -> "右"; else -> "下" }

    /** 预览和模型参考共用:位置来自记录的几何值,锚点只说看见什么,不冒充页面名或按钮外观。 */
    internal fun unnamedTap(role: String?, bounds: List<Int>?, args: JsonObject?, before: List<String>, after: List<String>, forModel: Boolean = false): String {
        val label = roleLabel(role, forModel)
        val box = bounds?.takeIf { it.size == 4 && it.all { n -> n in 0..999 } && it[0] < it[2] && it[1] < it[3] }
            ?.takeIf { (it[2] - it[0]).toDouble() * (it[3] - it[1]) < BlindSteps.FULL_SCREEN_AREA * 999 * 999 }
        val grid = box?.let { VisualRules.grid((it[0] + it[2]) / 2, (it[1] + it[3]) / 2) }
            ?: args?.let { RoutebookRules.gridOf(it.toString()) }
        val region = grid?.let { if (forModel) Feedback[REGION_KEYS[VisualRules.GRIDS.indexOf(it)]] else it }
        var action = when {
            region != null && label != null -> if (forModel) Feedback.format("routebook.tap_region", "region" to region, "role" to label)
                else "点击屏幕${region}区域的${label}（未记录具体外观）"
            region != null -> if (forModel) Feedback.format("routebook.tap_point", "region" to region)
                else "点击屏幕${region}区域（未识别具体目标或外观）"
            label != null -> if (forModel) Feedback.format("routebook.tap_unlocated", "role" to label)
                else "点击${label}（未记录具体位置和外观）"
            else -> if (forModel) Feedback["routebook.tap_unknown"] else "点击目标未识别（未记录具体位置和外观）"
        }
        val at = before.firstOrNull { it.isNotBlank() && it != Pii.MASK }?.let(Pii::mask)
        val previous = before.map { it.trim() }.toSet()
        val seen = after.firstOrNull { it.isNotBlank() && it != Pii.MASK && it.trim() !in previous }?.let(Pii::mask)
        if (at != null) action = if (forModel) Feedback.format("routebook.tap_before", "text" to at, "action" to action) else "页面可见『$at』，$action"
        if (seen != null) action = if (forModel) Feedback.format("routebook.tap_after", "action" to action, "text" to seen) else "$action；操作后出现『$seen』"
        return action
    }

    private val REGION_KEYS = listOf("routebook.region_top_left", "routebook.region_top_center", "routebook.region_top_right",
        "routebook.region_middle_left", "routebook.region_center", "routebook.region_middle_right",
        "routebook.region_bottom_left", "routebook.region_bottom_center", "routebook.region_bottom_right")

    private fun roleLabel(r: String?, forModel: Boolean): String? {
        val (label, key) = when (r?.trim()?.substringAfterLast('.')?.lowercase()) {
            null, "", "surfaceview", "textureview", "glsurfaceview" -> return null
            "button" -> "按钮" to "routebook.target_button"
            "edit", "edittext", "textbox", "searchbox" -> "输入框" to "routebook.target_input"
            "checkbox", "switch" -> "开关" to "routebook.target_switch"
            "tab" -> "标签" to "routebook.target_tab"
            "imageview", "image", "imagebutton" -> "图标" to "routebook.target_icon"
            "text", "textview" -> "文字控件" to "routebook.target_text"
            else -> "控件" to "routebook.target_control"
        }
        return if (forModel) Feedback[key] else label
    }

    private val SLOT = Regex("\\{(\\d+)\\}")
    private val COLLAPSE = Regex("▢(\\s*▢)+")
    /** 服务端 premask addUser:≥2 个字才算用户输入。 */
    private const val MIN_BLANK = 2
    /** 词里的片段:一串字母数字,或一串汉字。 */
    private val TOKEN = Regex("[A-Za-z0-9]+|[\\u4e00-\\u9fa5]+")
    private const val MIN_TOKEN = 3
    private const val DESCRIBED_ELEMENT = "element"
    /** 服务端上限:控件名、节点文字 ≤400,输入值 ≤2000,每屏 ≤80 个节点。 */
    private const val NAME_MAX = 400
    private const val NODE_TEXT_MAX = 400
    private const val VALUE_MAX = 2000
    private const val NODES_MAX = 80
}
