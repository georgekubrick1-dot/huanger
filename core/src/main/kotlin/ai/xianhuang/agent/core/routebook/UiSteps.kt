package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteStep
import ai.xianhuang.agent.core.tool.ToolIndex
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.PressKeys
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 路书只记「界面上怎么走」:分享门槛([RoutebookRules.MIN_STEPS])按界面步数算,不按路线的原始步数。
 * 路线本身照常记全部步骤(回放要用),上传格式不变;只是够不够格按这里数。
 *
 * 界面步数 = 下面两类步之和:
 * - 改变状态的动作:点击、输入、清空、拨滚轮、非导航的按键(回车等);认不出动作的工具也按这一类(宁可多数,不误拦);
 * - 纯导航步(返回、滚动、滑动、返回 / Esc / 翻页 / 方向键一类按键)只在路线里最后一个改变状态的动作**之前**才算;
 *   之后的是办完后回看确认,不算。
 *
 * 打开 App、打开链接([Verb.LaunchApp]、[Verb.OpenLink])在哪儿都不算。
 * 闹钟、计时器、日程这类直达工具([DIRECT])不是 routable,本来就不进路线。
 */
object UiSteps {
    /** 打开类:不论在哪儿都不算一步。 */
    private val OPENS = setOf(Verb.LaunchApp, Verb.OpenLink)
    /** 纯导航:在最后一个改变状态的动作之前算一步,之后不算。 */
    private val NAVIGATION = setOf(Verb.Back, Verb.Scroll, Verb.Swipe)
    /** 返回、Esc、主页、翻页、方向键、到行首行尾:和返回、滚动一样只是看。 */
    private val NAV_KEYS = setOf(3, 4, 111, 92, 93, 19, 20, 21, 22, 122, 123)

    /** 直达工具:经系统标准接口一步办成,不在界面上走。 */
    val DIRECT = setOf(Verb.SetAlarm, Verb.SetTimer, Verb.AddCalendarEvent, Verb.BulkAddCalendarEvents)

    /**
     * 能记进路线的工具都是 `<屏>_<动作>`(`phone_tap`、`phone_launch_app`……),按后缀认动作;脱敏、录制这几处拿不到工具表,
     * 各处都用同一个认法,门槛才一致。认不出为 null(按改变状态算)。
     */
    fun verbByName(tool: String): Verb? = BY_SUFFIX[tool.substringAfter('_', tool)]

    private val BY_SUFFIX = mapOf(
        "launch_app" to Verb.LaunchApp, "open_link" to Verb.OpenLink,
        "back" to Verb.Back, "scroll" to Verb.Scroll, "swipe" to Verb.Swipe, "press_key" to Verb.PressKey,
        "tap" to Verb.Tap, "type_text" to Verb.TypeText, "clear_text" to Verb.ClearText, "set_wheel" to Verb.SetWheel,
    )

    fun count(route: Route): Int = count(route.steps)

    fun count(steps: List<RouteStep>): Int {
        val kinds = steps.map(::kind)
        val lastChange = kinds.indexOfLast { it == Kind.Change }
        return kinds.withIndex().count { (i, k) -> k == Kind.Change || (k == Kind.Navigate && i < lastChange) }
    }

    /** 够不够格分享(界面步数不少于 [RoutebookRules.MIN_STEPS])。 */
    fun enough(route: Route): Boolean = enough(route.steps)

    fun enough(steps: List<RouteStep>): Boolean = count(steps) >= RoutebookRules.MIN_STEPS

    /** 这一段单独发布够不够步数(服务端按上传的整条步数算,见 [RoutebookRules.SCENE_MIN_SEGMENT_STEPS]);都不够时拼场景路书。 */
    fun publishable(route: Route): Boolean = route.steps.size >= RoutebookRules.SCENE_MIN_SEGMENT_STEPS

    /**
     * 这次运行里有没有直达工具(设闹钟、计时器、加日程)成功办成过(工具结果 `ok:true`)。失败、不可用的(厂商系统不认
     * EXTRA_SKIP_UI、没有默认时钟)不算:那之后在界面上手点办成的,按界面步数照常可分享。
     */
    fun directDone(events: List<RunEvent>, tools: ToolIndex): Boolean = events.any { e ->
        e is RunEvent.ToolResult && tools.verb(e.tool) in DIRECT && OK.containsMatchIn(e.resultJson)
    }

    private val OK = Regex("\"ok\"\\s*:\\s*true")

    private enum class Kind { Open, Navigate, Change }

    private fun kind(s: RouteStep): Kind = when (verbByName(s.tool)) {
        in OPENS -> Kind.Open
        in NAVIGATION -> Kind.Navigate
        Verb.PressKey -> if (navKey(s.argsJson)) Kind.Navigate else Kind.Change
        else -> Kind.Change
    }

    private fun navKey(args: String): Boolean {
        val key = try {
            ((Json.parseToJsonElement(args) as? JsonObject)?.get("key") as? JsonPrimitive)?.contentOrNull?.trim()
        } catch (e: Exception) { null } ?: return false
        if (key == "KEYCODE_HOME") return true
        val code = key.toIntOrNull() ?: PressKeys.BY_NAME[key] ?: return false
        return code in NAV_KEYS
    }
}
