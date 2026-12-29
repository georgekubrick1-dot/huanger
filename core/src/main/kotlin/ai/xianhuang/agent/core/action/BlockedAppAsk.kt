package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 任务要用的 App 在「应用访问」里被用户禁用时,问用户一句(见 [ActionExecutor]):开启权限,还是不让晃儿用它。
 * [ask] 弹卡片并按回答处理:开启时由实现在应用访问里放行该 App 后返回 true;不开返回 false;没人回答、问不到人为 null。
 * 用户放行之前被禁用的 App 照旧不读、不点,卡片只问不看屏。
 */
fun interface BlockedAppConfirm {
    /** [notYetAllowed]:不是被禁用,而是默认不授权、还没授权过(0.7.2.7),卡上是「授权该应用 / 授权全部应用 / 取消」。 */
    suspend fun ask(packageName: String, notYetAllowed: Boolean): Boolean?
}

/**
 * 那张卡片上的字(界面语言,由 App 给)和放行动作:问话([text],写明哪个 App 在应用访问里被禁用了)、
 * 两个按钮([allow] 开启权限、[decline] 不开),以及用户选开启时在应用访问里放行这个 App([unblock])。
 */
interface BlockedAppPrompt {
    fun text(packageName: String): String
    val allow: String
    val decline: String
    fun unblock(packageName: String)

    /** 还没授权过的 App(默认不授权,0.7.2.7)那张决策卡:问话和三个按钮;授权全部等同安全中心「全部允许」。 */
    fun textNotAllowed(packageName: String): String = text(packageName)
    val allowOne: String get() = allow
    val allowAll: String? get() = null
    val cancel: String get() = decline
    fun allowEverything() {}
}

/** 卡片问过之后交给模型的结果。 */
internal object BlockedAppRefusals {
    /** 用户刚在卡片上开启了权限:这次调用被禁用挡下,之后可以用这个 App。 */
    const val ALLOWED = "app_access_allowed"
    /** 用户选了不开:本任务不再用这个 App,也不再问。 */
    const val DECLINED = "app_access_declined"
    /**
     * 卡片没得到回答(用户没点、打了别的字,或等超时,0.7.3.7 D4,R2-04):App 仍不能用,但用户并没有拒绝。
     * 原来照「问过、没允许」交给模型,模型对用户说「你没授权」;现在如实说没回答,用户再答过话后还会再问。
     */
    const val UNANSWERED = "app_access_unanswered"

    fun content(code: String, packageName: String): JsonObject = buildJsonObject {
        put("ok", false); put("error", code); put("executed", false); put("package", packageName)
        put("message", Feedback.format(code, "app" to packageName))
        put("retryable", code == ALLOWED); put("counts_as_failure", false)
    }

    /**
     * 用户选了开启、被挡的这一步是打开那个 App:执行器当场照做,结果就是这次打开的真实结果(模型不用再调一次)。
     * 读屏、点、输入等其余动作照旧交回 [ALLOWED]:放行前模型没看过这一屏,让它先看再做。
     */
    fun redoesAfterAllow(answer: JsonObject, verb: Verb?): Boolean =
        (answer["error"] as? kotlinx.serialization.json.JsonPrimitive)?.content == ALLOWED && verb in REDO_AFTER_ALLOW

    private val REDO_AFTER_ALLOW = setOf(Verb.LaunchApp)
}
