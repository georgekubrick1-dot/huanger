package ai.xianhuang.agent.rn

import ai.xianhuang.agent.settings.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * RN 业务页能做的导航(由 Compose 宿主,即 `BizHost()`,在显示期间登记)。全部在主线程调用。
 * 页面用字符串说话([openPage] 收 `BizPage.encode` 的那一行),这一层不认识业务页的类型。
 */
interface RnNavigator {
    /** 打开一张业务页(`BizPage` 的编码,如 `membership`、`user|<id>`);认不出返回 false。 */
    fun openPage(encoded: String): Boolean
    /** 在业务页栈上压一张 RN 页。 */
    fun openRnPage(component: String, propsJson: String)
    /** 返回上一页;已是第一页时退出业务页。 */
    fun back()
    /** 回晃儿对话页。 */
    fun huanger()
    /** 回晃儿对话页,把 [text] 填进输入框(不自动发)。 */
    fun askHuanger(text: String) = huanger()
    /** 回晃儿对话页,替用户直接发出 [text];发不出时退回填进输入框。默认同 [askHuanger]。 */
    fun sendToHuanger(text: String) = askHuanger(text)
    /** 回对话页并打开这个对话。 */
    fun conversation(id: String)
    /** 回对话页打开这个对话,并滚到 [focus](定位串,见 `ChatFocus`)指的那条消息闪烁几下;找不到就停在末尾并提示。0.7.2.1 起必须实现。 */
    fun conversationAt(id: String, focus: String?)
    /** 打开设置页(Compose)。 */
    fun settings()
    /** 安排页切到了 `Timeline` / `Repeating`(`PlanView` 的名字);认不出的不理。 */
    fun planView(view: String) {}
    /** 会员中心「推荐行动」:`SubmitTip` / `ShareRoutebook` / `AskHuanger`(`MemberAction` 的名字),同 Compose 会员中心;认不出的不理。 */
    fun memberAction(action: String) {}
}

/**
 * 原生桥和 Compose 宿主之间的共享状态(进程内一份):当前的深浅色、谁在管导航。
 * 深浅色由宿主按 `HuangerTheme` 写进来([setDark]),桥模块([XhHostModule])与覆盖后的 Appearance 模块都读它、跟它变。
 */
object RnBridge {
    private val _dark = MutableStateFlow(false)
    /** 业务页此刻是不是深色(跟随设置里的外观:跟随系统 / 一直浅色 / 一直深色)。 */
    val dark: StateFlow<Boolean> = _dark.asStateFlow()

    @Volatile var navigator: RnNavigator? = null

    private val schemeListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    fun setDark(dark: Boolean) {
        if (_dark.value == dark) return
        _dark.value = dark
        schemeListeners.forEach { it() }
    }

    fun scheme(): String = RnScheme.name(_dark.value)

    internal fun addSchemeListener(l: () -> Unit) { schemeListeners += l }
    internal fun removeSchemeListener(l: () -> Unit) { schemeListeners -= l }
}

/** 深浅色的取法(纯逻辑,单测覆盖)。 */
object RnScheme {
    const val LIGHT = "light"
    const val DARK = "dark"

    fun name(dark: Boolean): String = if (dark) DARK else LIGHT

    /** 与 `appearanceDark()` 同一规则:跟随系统时看系统,否则照设置。 */
    fun dark(mode: ThemeMode, systemDark: Boolean): Boolean = when (mode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
}

/** 桥上 `request` 的路径检查(纯逻辑):只许接在后端根地址后面的绝对路径,带令牌的请求不能被引到别的主机。 */
object RnPaths {
    private val methods = setOf("GET", "POST", "PUT", "PATCH", "DELETE")

    fun method(m: String): String? = m.uppercase().takeIf { it in methods }

    fun safe(path: String): Boolean =
        path.startsWith("/") && !path.startsWith("//") && "://" !in path && '\\' !in path &&
            path.none { it.isWhitespace() || it.code < 0x20 } &&
            path.substringBefore('?').split('/').none { it == ".." || it == "." }

    /**
     * 页面能自己带的请求头:幂等键(报名、发布、开私聊、投稿)与业务工具的调用方式(`biz_geocode`)。
     * 令牌、设备头由 App 的业务 HTTP 统一带,页面不能写;别的头、带换行的值一律不收。
     */
    val headerNames: Set<String> = setOf("Idempotency-Key", "X-Invoke-Mode")

    /** `{"Idempotency-Key":"…"}` 这样的 JSON 对象 → 请求头;有不许的头、值不是字符串或带控制字符时为 null。 */
    fun headers(json: String): Map<String, String>? {
        val obj = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
        val out = linkedMapOf<String, String>()
        for ((k, v) in obj) {
            val name = headerNames.firstOrNull { it.equals(k, ignoreCase = true) } ?: return null
            val p = v as? kotlinx.serialization.json.JsonPrimitive ?: return null
            if (!p.isString) return null
            val value = p.content
            if (value.isEmpty() || value.length > 200 || value.any { it.code < 0x20 || it.code == 0x7f }) return null
            out[name] = value
        }
        return out
    }

    /** `requestImage` 一张图最多这么大(路线静态图后端最大 1024×1024,实际几百 KB)。 */
    const val IMAGE_MAX_BYTES = 4 * 1024 * 1024

    /**
     * 图片字节 → `data:<类型>;base64,…`,给 RN 的 Image 直接显示。只收 image/png、image/jpeg、image/webp
     * (类型缺省按 png);空、太大、别的类型为空串(页面当作取失败)。
     */
    fun imageDataUri(contentType: String?, bytes: ByteArray): String {
        val type = (contentType?.lowercase()?.trim() ?: "image/png").ifEmpty { "image/png" }
        if (type !in setOf("image/png", "image/jpeg", "image/webp")) return ""
        if (bytes.isEmpty() || bytes.size > IMAGE_MAX_BYTES) return ""
        return "data:$type;base64," + java.util.Base64.getEncoder().encodeToString(bytes)
    }
}
