package ai.xianhuang.agent.core.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 工具结果里能看出是登录墙的几种:网页读正文判成 needs_sign_in,读屏/诊断判成要人接管且原因是登录,
 * 地址跳到了 passport/login/signin 一类的页。只看结构化字段和地址,不按页面文字猜。
 */
internal object LoginWall {
    /** 同一地方撞上几次就提醒停下。 */
    const val STOP_AFTER = 2

    private val LOGIN_URL = Regex("""(?i)://(passport|login|signin|sso|account|accounts)\.|/(login|signin|sign-in|passport)([/?#.]|$)""")

    fun hit(content: JsonObject): Boolean {
        if (str(content["verdict"]) == "needs_sign_in") return true
        if (str(content["takeoverReason"]) == "login" && content["needsHuman"] == JsonPrimitive(true)) return true
        val url = str(content["url"]) ?: str((content["screen"] as? JsonObject)?.get("url"))
        if (url != null && LOGIN_URL.containsMatchIn(url)) return true
        val barrier = content["barrier"] as? JsonObject
        return str(barrier?.get("reason")) == "login"
    }

    private fun str(e: JsonElement?): String? = (e as? JsonPrimitive)?.contentOrNull ?: (e as? JsonArray)?.let { null }
}
