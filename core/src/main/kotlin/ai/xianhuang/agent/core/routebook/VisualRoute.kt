package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.privacy.Pii
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/*
 * 视觉路书(`SharedRoute.visual`,可选):游戏、自绘画面这类读不到按钮的 App,不记坐标,记「看得见的样子」——
 * 页面地图、每步按钮的字 + 外观 + 区域、走不通的地方、办成的样子。只有文字,不带截图。
 * 字段名、上限与服务端 routebook-rules.ts 的 visual schema 一一对应(服务端照 [VisualRules] 写 TS 版);旧服务端和旧 App 忽略整块。
 */

/** 屏幕朝向和长宽比(如 `20:9`);拿不到时整项不写。 */
@Serializable
data class VisualScreen(val orientation: String, val aspect: String)

/** 页面地图里的一页:[id] 形如 `p1`,[name] ≤12 字,[signs] 认法(屏上读得到的字)最多 4 个,[looks] 外观 ≤20 字可空。 */
@Serializable
data class VisualPage(val id: String, val name: String, val signs: List<String> = emptyList(), val looks: String = "")

/**
 * 一步的视觉说明:[i] 是原路线里第几步(从 0 起),[page] 在哪一页,[label] 按钮上的字(可空),[look] 外观,[region] 区域词,
 * [order] 同排第几个,[grid] 九宫格(只作提示,不当坐标),[to] 点后去哪一页,[expect] 点后应出现的字。
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class VisualStep(
    val i: Int,
    val page: String,
    val label: String = "",
    val look: String = "",
    val region: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val order: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val grid: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val to: String? = null,
    val expect: List<String> = emptyList(),
)

/** 走不通的地方:[kind] 见 [VisualRules.KINDS];付费入口只能在这里(kind=paid),不能出现在步骤里。 */
@Serializable
data class VisualDeadEnd(val page: String, val label: String = "", val region: String, val kind: String, val note: String = "")

/** 办成的样子:屏上应出现的字(最多 3 个)和一句说明。 */
@Serializable
data class VisualDone(val signs: List<String> = emptyList(), val note: String = "")

/** 常见干扰:弹窗、广告。 */
@Serializable
data class VisualNoise(val kind: String, val note: String = "")

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class VisualRoute(
    val v: Int = VisualRules.VERSION,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val screen: VisualScreen? = null,
    val pages: List<VisualPage> = emptyList(),
    val steps: List<VisualStep> = emptyList(),
    val deadEnds: List<VisualDeadEnd> = emptyList(),
    val done: VisualDone = VisualDone(),
    val noise: List<VisualNoise> = emptyList(),
) {
    fun page(id: String?): VisualPage? = pages.firstOrNull { it.id == id }

    /** 有视觉说明的原路线步号。 */
    val covered: Set<Int> get() = steps.map { it.i }.toSet()
}

/**
 * 视觉路书的规矩:长度、枚举、付费词表。App 端解析下发的路书时用它;
 * 服务端照同一份写 TS 版,改这里要同步告诉后端。
 */
object VisualRules {
    const val VERSION = 1
    const val MAX_PAGES = 12
    const val PAGE_NAME_MAX = 12
    const val SIGNS_MAX = 4
    const val SIGN_MAX = 12
    const val LOOKS_MAX = 20
    const val LABEL_MAX = 12
    const val LOOK_MAX = 20
    const val EXPECT_MAX = 3
    const val DEAD_ENDS_MAX = 10
    const val NOTE_MAX = 30
    const val DONE_SIGNS_MAX = 3
    const val NOISE_MAX = 5
    const val ORDER_MAX = 20

    val ORIENTATIONS = setOf("portrait", "landscape")
    /** 区域词(固定枚举)。 */
    val REGIONS = listOf("顶栏", "底栏", "左栏", "右栏", "左上", "右上", "左下", "右下", "中间", "弹窗中间", "弹窗底部")
    /** 九宫格词:由坐标换算,只作提示。 */
    val GRIDS = listOf("左上", "上中", "右上", "左中", "正中", "右中", "左下", "下中", "右下")
    val KINDS = setOf("empty", "wrong", "exit", "paid", "ad", "popup")
    val NOISE_KINDS = setOf("popup", "ad")
    /** 付费词表:命中的入口只能是 deadEnds 的 kind=paid,出现在步骤里整块作废。 */
    val PAID_WORDS = listOf("充值", "首充", "购买", "礼包", "商城", "抽奖", "祈愿", "点券", "钻石", "¥", "元", "月卡", "通行证", "战令", "皮肤购买")

    /** 页 id:小写字母开头、最长 8 位的字母数字(如 `p1`)。 */
    val PAGE_ID = Regex("^[a-z][a-z0-9]{0,7}$")
    val ASPECT = Regex("^[0-9]{1,2}:[0-9]{1,2}$")

    fun paid(text: String?): Boolean = text != null && PAID_WORDS.any { it in text }

    /** 0–999 的坐标换成九宫格词。 */
    fun grid(x: Int, y: Int): String {
        val col = (x.coerceIn(0, 999) * 3 / 1000)
        val row = (y.coerceIn(0, 999) * 3 / 1000)
        return GRIDS[row * 3 + col]
    }

    /** 宽高(像素)换成朝向和最简长宽比(长边在前,如 `20:9`)。 */
    fun screen(width: Int, height: Int): VisualScreen? {
        if (width <= 0 || height <= 0) return null
        val long = maxOf(width, height); val short = minOf(width, height)
        // 常见比例里挑最近的,避免 2400:1080 这种不好读的写法
        val known = listOf(16 to 9, 18 to 9, 19 to 9, 20 to 9, 21 to 9, 4 to 3, 3 to 2, 16 to 10)
        val r = long.toDouble() / short
        val (a, b) = known.minByOrNull { (p, q) -> kotlin.math.abs(p.toDouble() / q - r) }!!
        return VisualScreen(if (width > height) "landscape" else "portrait", "$a:$b")
    }

    /**
     * 和服务端 parseVisual(routebook-rules.ts visualSchema)同一口径:形状、长度、枚举、引用、文字([textOk])、付费词。
     * [routeSteps] 是原路线的步数。合格为 null,否则返回哪里不合格(只给日志和测试看)。
     */
    fun problem(v: VisualRoute, routeSteps: Int): String? {
        if (v.v != VERSION) return "version"
        v.screen?.let { if (it.orientation !in ORIENTATIONS || !ASPECT.matches(it.aspect)) return "screen" }
        if (v.pages.isEmpty() || v.pages.size > MAX_PAGES) return "pages"
        val ids = v.pages.map { it.id }
        if (ids.toSet().size != ids.size || ids.any { !PAGE_ID.matches(it) }) return "page id"
        for (p in v.pages) {
            if (!text(p.name, PAGE_NAME_MAX, 1) || p.signs.size > SIGNS_MAX || p.signs.any { !text(it, SIGN_MAX, 1) } || !text(p.looks, LOOKS_MAX)) return "page ${p.id}"
        }
        if (v.steps.isEmpty() || v.steps.size > RoutebookRules.MAX_STEPS) return "steps"
        val seen = mutableSetOf<Int>()
        for (s in v.steps) {
            if (s.i !in 0 until minOf(routeSteps, RoutebookRules.MAX_STEPS) || !seen.add(s.i)) return "step index ${s.i}"
            if (s.page !in ids || (s.to != null && s.to !in ids)) return "step page ${s.i}"
            if (!text(s.label, LABEL_MAX) || !text(s.look, LOOK_MAX, 1)) return "step text ${s.i}"
            if (s.region !in REGIONS) return "step region ${s.i}"
            if (s.grid != null && s.grid !in GRIDS) return "step grid ${s.i}"
            if (s.order != null && s.order !in 1..ORDER_MAX) return "step order ${s.i}"
            if (s.expect.size > EXPECT_MAX || s.expect.any { !text(it, SIGN_MAX, 1) }) return "step expect ${s.i}"
        }
        if (v.deadEnds.size > DEAD_ENDS_MAX) return "deadEnds"
        for (d in v.deadEnds) {
            if (d.page !in ids || d.region !in REGIONS || d.kind !in KINDS || !text(d.label, LABEL_MAX) || !text(d.note, NOTE_MAX)) return "deadEnd"
            if (d.kind != "paid" && (paid(d.label) || paid(d.note))) return "deadEnd paid"
        }
        if (v.done.signs.size > DONE_SIGNS_MAX || v.done.signs.any { !text(it, SIGN_MAX, 1) } || !text(v.done.note, NOTE_MAX)) return "done"
        if (v.noise.size > NOISE_MAX || v.noise.any { it.kind !in NOISE_KINDS || !text(it.note, NOTE_MAX, 1) }) return "noise"
        // 付费词只能出现在 kind=paid 的走不通的地方里
        if (outside(v).any(::paid)) return "paid outside deadEnds"
        return null
    }

    /** deadEnds 之外的全部文字(付费词不能出现在这里)。 */
    fun outside(v: VisualRoute): List<String> =
        v.pages.flatMap { listOf(it.name, it.looks) + it.signs } +
            v.steps.flatMap { listOf(it.label, it.look) + it.expect } +
            v.done.signs + v.done.note + v.noise.map { it.note }

    /** 码点数在 [min]..[max]、首尾无空白、没有换行、[textOk]。 */
    private fun text(s: String, max: Int, min: Int = 0): Boolean {
        val n = s.codePointCount(0, s.length)
        return n in min..max && s == s.trim() && '\n' !in s && (s.isEmpty() || textOk(s))
    }

    private val DIGIT = Regex("\\p{Nd}")
    private val LINKISH = Regex("[@＠]|https?:|www\\.", RegexOption.IGNORE_CASE)

    /** 服务端 visualTextOk:不许有数字(含全角)、@、链接,不命中服务器敏感正则。 */
    fun textOk(s: String): Boolean = !DIGIT.containsMatchIn(s) && !LINKISH.containsMatchIn(s) && Pii.SERVER_RULES.none { it.containsMatchIn(s) }

    /** 付费词兜底:走不通的地方里命中付费词的,一律标成 paid。 */
    fun withPaidMarked(v: VisualRoute): VisualRoute = v.copy(deadEnds = v.deadEnds.map { d ->
        if (d.kind != "paid" && (paid(d.label) || paid(d.note))) d.copy(kind = "paid") else d
    })

    private val json = Json { ignoreUnknownKeys = true; isLenient = false; encodeDefaults = true; explicitNulls = false }

    /** 从 JSON 读;读不出为 null(不校验,校验用 [problem])。 */
    fun parse(e: JsonElement?): VisualRoute? = e?.let { runCatching { json.decodeFromJsonElement(VisualRoute.serializer(), it) }.getOrNull() }

    fun parse(text: String): VisualRoute? = runCatching { json.decodeFromString(VisualRoute.serializer(), text) }.getOrNull()

    fun encode(v: VisualRoute): String = json.encodeToString(VisualRoute.serializer(), v)
}
