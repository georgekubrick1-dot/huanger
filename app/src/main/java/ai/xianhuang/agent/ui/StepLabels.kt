package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.tool.PACKAGE_NAME_RE
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.i18n.tr

/**
 * 运行过程里一步「做了什么」的说法,吊顶的步骤列表和「运行过程」页共用一套(规则见 docs/dev/chat-work-panel.md「步骤说明」):
 * 动作词([Kind])+ 对象,如「调用工具 · 保存路线」「使用技能 · 本地路线」「打开应用 · 美团」「点击按钮 · 去结算」。
 *
 * - 工具、技能写给人看的名字([ToolLabels.label]、技能的 display),不写内部 id(biz_route_save、phone_tap);
 * - 应用写应用名,不写包名;按钮写按钮上的字;都不知道时只写动作词(它本身就是泛称,如「点击按钮」「调用工具」);
 * - 不写元素编号、坐标。
 */
enum class StepKind(val res: Int) {
    Tool(R.string.step_kind_tool),
    Skill(R.string.step_kind_skill),
    Api(R.string.step_kind_api),
    OpenApp(R.string.step_kind_open_app),
    ViewApp(R.string.step_kind_view_app),
    LookScreen(R.string.step_kind_look),
    FindOnScreen(R.string.step_kind_find),
    Tap(R.string.step_kind_tap),
    Type(R.string.step_kind_type),
    Clear(R.string.step_kind_clear),
    Swipe(R.string.step_kind_swipe),
    Back(R.string.step_kind_back),
    Key(R.string.step_kind_key),
    Phone(R.string.step_kind_phone),
    OpenPage(R.string.step_kind_open_page),
    ViewPage(R.string.step_kind_view_page),
    Web(R.string.step_kind_web),
    Files(R.string.step_kind_files),
    Knowledge(R.string.step_kind_knowledge),
    Memory(R.string.step_kind_memory),
    Ask(R.string.step_kind_ask),
    HandOver(R.string.step_kind_hand),
    Explain(R.string.step_kind_explain),
    Wait(R.string.step_kind_wait),
    Check(R.string.step_kind_check),
    Think(R.string.step_kind_think),
    ;

    val word: String get() = tr(res)
}

/** 一步的说法:动作词 + 对象(可为空)。 */
data class StepLine(val kind: StepKind, val name: String? = null) {
    val text: String get() = listOfNotNull(kind.word, name?.takeIf(String::isNotBlank)).joinToString(" · ")
}

/** 主循环自己的控制工具(不在能力组里,见 knownToolNames)。 */
const val CHECK_RESULTS_TOOL = "check_results"
const val DO_STEPS_NAME = "do_steps"

/** 业务工具(后端清单,`/v1/tools/{name}`)和本地写的 biz_batch、biz_show_cards:内部名 → 界面名。没登记的新工具写「调用工具」。 */
val BIZ_TOOL_NAMES: Map<String, Int> = mapOf(
    "biz_geocode" to R.string.biz_tool_geocode,
    "biz_hotel_deals" to R.string.biz_tool_hotel_deals,
    "biz_hotel_detail" to R.string.biz_tool_hotel_detail,
    "biz_hotels_search" to R.string.biz_tool_hotels_search,
    "biz_membership" to R.string.biz_tool_membership,
    "biz_messages" to R.string.biz_tool_messages,
    "biz_my_routes" to R.string.biz_tool_my_routes,
    "biz_my_trips" to R.string.biz_tool_my_trips,
    "biz_research_submit" to R.string.biz_tool_research_submit,
    "biz_route_apply" to R.string.biz_tool_route_apply,
    "biz_route_applications" to R.string.biz_tool_route_applications,
    "biz_route_brief" to R.string.biz_tool_route_brief,
    "biz_route_decide" to R.string.biz_tool_route_decide,
    "biz_route_detail" to R.string.biz_tool_route_detail,
    "biz_route_match" to R.string.biz_tool_route_match,
    "biz_route_order_record" to R.string.biz_tool_route_order_record,
    "biz_route_publish" to R.string.biz_tool_route_publish,
    "biz_route_refund_record" to R.string.biz_tool_route_refund_record,
    "biz_route_save" to R.string.biz_tool_route_save,
    "biz_route_split_status" to R.string.biz_tool_route_split_status,
    "biz_routes_search" to R.string.biz_tool_routes_search,
    "biz_scenic_detail" to R.string.biz_tool_scenic_detail,
    "biz_scenic_search" to R.string.biz_tool_scenic_search,
    "biz_scenic_tickets" to R.string.biz_tool_scenic_tickets,
    "biz_shop_branches" to R.string.biz_tool_shop_branches,
    "biz_shop_deals" to R.string.biz_tool_shop_deals,
    "biz_shop_detail" to R.string.biz_tool_shop_detail,
    "biz_shops_curation" to R.string.biz_tool_shops_curation,
    "biz_shops_search" to R.string.biz_tool_shops_search,
    "biz_transit" to R.string.biz_tool_transit,
    "biz_amap_open" to R.string.biz_tool_amap_open,
    "biz_union_search" to R.string.biz_tool_union_search,
    "biz_weather" to R.string.biz_tool_weather,
    "biz_batch" to R.string.biz_tool_batch,
    "biz_show_cards" to R.string.biz_tool_show_cards,
)

/** 工具声明里没写 label 的工具和主循环的控制工具:内部名(手机、网页两套去掉前缀后的动词)→ 界面名。 */
val EXTRA_TOOL_NAMES: Map<String, Int> = mapOf(
    "view_past_screens" to R.string.tool_view_past_screens,
    "view_user_screen" to R.string.tool_view_user_screen,
    "memory_search" to R.string.tool_memory_search,
    "memory_save" to R.string.tool_memory_save,
    "memory_forget" to R.string.tool_memory_forget,
    "profile_edit" to R.string.tool_profile_edit,
    "history_read" to R.string.tool_history_read,
    "notices_read" to R.string.tool_notices_read,
    "schedule_task" to R.string.tool_schedule_task,
    "get_location" to R.string.tool_get_location,
    "spawn_agent" to R.string.tool_spawn_agent,
    "describe" to R.string.tool_describe,
    "find_visually" to R.string.tool_find_visually,
    "open_link" to R.string.tool_open_link,
    "script" to R.string.tool_web_script,
    "interact" to R.string.tool_web_interact,
    CHECK_RESULTS_TOOL to R.string.tool_check_results,
    DO_STEPS_NAME to R.string.tool_do_steps,
)

/**
 * 内置 App 知识里登记的包名 → App 名:手机上查不到这个包(卸了、记录从别的设备来)时用它,仍不写包名。
 */
internal val BUNDLED_APP_NAMES: Map<String, String> by lazy {
    runCatching {
        KnowledgeStore.loadBundled().filter { it.packages.isNotEmpty() }
            .flatMap { e -> e.packages.map { it to e.display } }.toMap()
    }.getOrDefault(emptyMap())
}

/**
 * 动作对象给人看的说法:包名换成 App 名(手机上查,查不到用内置知识里的名字,都没有为 null),「网站 域名」只留域名,
 * 元素编号(@e3)、坐标(12,34)不写。
 */
fun readableTarget(target: String?, appLabel: (String) -> String): String? {
    val t = target?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (t.startsWith(SITE_PREFIX)) return t.removePrefix(SITE_PREFIX).trim().takeIf(String::isNotEmpty)
    val pkg = t.substringBefore(" (user ").trim()
    if (PACKAGE_NAME_RE.matches(pkg)) {
        val shown = runCatching { appLabel(pkg) }.getOrNull()?.trim()
        return shown?.takeIf { it.isNotEmpty() && !PACKAGE_NAME_RE.matches(it) } ?: BUNDLED_APP_NAMES[pkg]
    }
    if (INTERNAL_TARGET.matches(t)) return null
    return t
}

/** 只对模型有意义的对象:元素编号、坐标、内部工具名。 */
private val INTERNAL_TARGET = Regex("""^(@[a-z]\d+|-?\d+(\.\d+)?\s*,\s*-?\d+(\.\d+)?|(phone|web|biz|mcp)_[a-z0-9_]+)$""")

/**
 * 一步的说法。[tool] 是工具名(可以是改名前的旧名),[subject] 是工具报的对象(按钮上的字、技能名),
 * [target] 是活动记下的地方(包名或「网站 域名」)。
 */
fun ToolLabels.step(
    tool: String?, subject: String? = null, target: String? = null, appLabel: (String) -> String = { it },
    /** 输入类动作写进普通框的字(活动里记的 [ai.xianhuang.agent.core.record.RunEvent.Activity.input],敏感框没有)。 */
    input: String? = null,
): StepLine {
    if (tool.isNullOrBlank()) return StepLine(StepKind.Think)
    val info = info(tool)
    val place = readableTarget(target, appLabel)
    val what = subject?.trim()?.takeIf { it.isNotEmpty() && readableTarget(it, appLabel) == it }
    if (info == null) return when {
        tool == CHECK_RESULTS_TOOL -> StepLine(StepKind.Check)
        tool == DO_STEPS_NAME -> StepLine(StepKind.Phone, name(tool))
        tool.startsWith("biz_") -> StepLine(StepKind.Tool, name(tool))
        tool.startsWith("mcp_") -> StepLine(StepKind.Api)
        else -> StepLine(StepKind.Tool, name(tool))
    }
    val web = info.capability == "web"
    val toolName = name(tool)
    return when (info.verb) {
        Verb.LaunchApp, Verb.OpenLink -> StepLine(StepKind.OpenApp, place)
        Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.Describe -> when {
            place == null -> StepLine(StepKind.LookScreen)
            web -> StepLine(StepKind.ViewPage, place)
            else -> StepLine(StepKind.ViewApp, place)
        }
        Verb.ReadPage, Verb.EvaluateJs, Verb.Capture -> StepLine(StepKind.ViewPage, place)
        Verb.Navigate -> StepLine(StepKind.OpenPage, place)
        Verb.FindVisually, Verb.Query, Verb.PhoneFind -> StepLine(StepKind.FindOnScreen, what)
        // 检查、提取这些也是在看那个 App / 网页:知道在哪就和看屏幕写成一样(连着看同一处合成一行)
        Verb.Diagnose, Verb.PhoneDialog, Verb.PhoneExtract, Verb.Collect -> when {
            place == null -> StepLine(StepKind.LookScreen, toolName)
            web -> StepLine(StepKind.ViewPage, place)
            else -> StepLine(StepKind.ViewApp, place)
        }
        Verb.ViewPastScreens, Verb.ViewUserScreen -> StepLine(StepKind.LookScreen, toolName)
        Verb.Tap -> StepLine(StepKind.Tap, what)
        Verb.TypeText -> StepLine(StepKind.Type, listOfNotNull(what, input?.trim()?.takeIf(String::isNotEmpty)).joinToString(" · ").ifEmpty { null })
        Verb.ClearText -> StepLine(StepKind.Clear, what)
        Verb.Scroll, Verb.Swipe, Verb.PhoneGesture, Verb.PhoneDrag, Verb.SetWheel -> StepLine(StepKind.Swipe)
        Verb.Back -> StepLine(StepKind.Back)
        Verb.PressKey -> StepLine(StepKind.Key)
        Verb.WaitFor, Verb.PhoneEvent, Verb.Wait -> StepLine(StepKind.Wait)
        Verb.SkillRead, Verb.SkillSave -> StepLine(StepKind.Skill, what)
        Verb.SkillSearch -> StepLine(StepKind.Skill)
        Verb.KnowledgeRead -> StepLine(StepKind.Knowledge, what)
        Verb.KnowledgeSearch -> StepLine(StepKind.Knowledge)
        Verb.MemorySearch, Verb.MemorySave, Verb.MemoryForget, Verb.ProfileEdit, Verb.HistoryRead, Verb.NoticesRead, Verb.TaskMemorySearch, Verb.TaskMemoryRead ->
            StepLine(StepKind.Memory, toolName)
        Verb.AskUser, Verb.RequestConfirmation -> StepLine(StepKind.Ask, toolName)
        Verb.HandToUser -> StepLine(StepKind.HandOver)
        Verb.HandleObstacle, Verb.EndNotDone -> StepLine(StepKind.Explain, toolName)
        Verb.RunCommand, Verb.RunBundledScript, Verb.ReadFile, Verb.WriteFile, Verb.SearchFiles, Verb.ShareFile, Verb.ViewImage, Verb.Upload, Verb.Downloads ->
            StepLine(StepKind.Files, toolName)
        Verb.Tabs, Verb.SiteMode, Verb.KeepOpen, Verb.SiteCommand, Verb.Script, Verb.Interact -> StepLine(StepKind.Web, toolName)
        Verb.PhoneRun, Verb.PhoneCommand, Verb.ListApps, Verb.ShareText, Verb.AppAfterTask, Verb.SetAlarm, Verb.SetTimer, Verb.ShowAlarms,
        Verb.ComposeSms, Verb.AddCalendarEvent, Verb.BulkAddCalendarEvents, Verb.VaultFill, Verb.PhoneIntent, Verb.HomeScreen -> StepLine(StepKind.Phone, toolName)
        else -> StepLine(StepKind.Tool, toolName)
    }
}

/** 运行记录里一个活动的说法:动作词 + 对象;读到的那一页标题([title])接在后面。 */
fun ToolLabels.activity(
    tool: String, subject: String?, target: String?, title: String? = null, appLabel: (String) -> String = { it }, input: String? = null,
): String {
    val line = step(tool, subject, target, appLabel, input)
    val page = title?.trim()?.takeIf { it.isNotEmpty() && line.kind in PAGE_KINDS && it != line.name }
    return listOfNotNull(line.text, page).joinToString(" · ")
}

private val PAGE_KINDS = setOf(StepKind.ViewApp, StepKind.ViewPage)

/**
 * 步骤编号列的宽度(0.6.16):按这一列里最大的编号([maxStep],「第 12 步」)用 [style] 实际量出来,同一列表的编号都用这个宽度、
 * 数字用等宽数字(tnum),正文左边对齐——一位数和两位数编号混排时正文起点不再错开。
 */
@androidx.compose.runtime.Composable
internal fun stepNumberWidth(res: Int, maxStep: Int, style: androidx.compose.ui.text.TextStyle): androidx.compose.ui.unit.Dp {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val label = androidx.compose.ui.res.stringResource(res, maxStep.coerceAtLeast(1))
    val px = androidx.compose.runtime.remember(label, style, density) {
        measurer.measure(label, style.tnum(), maxLines = 1).size.width
    }
    return with(density) { px.toDp() }
}

/** 等宽数字:编号一位数、两位数各位对齐。 */
internal fun androidx.compose.ui.text.TextStyle.tnum(): androidx.compose.ui.text.TextStyle = copy(fontFeatureSettings = "tnum")
