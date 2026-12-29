package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.run.SKIPPED_FOR_NEW_MESSAGE
import ai.xianhuang.agent.core.tool.FAILURE_MESSAGES
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.fail
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 这个网站本任务里看的页、这个 App 换的屏到了上限:不再换页、换屏(见 [PageLimitReached])。 */
const val PAGE_LIMIT = "page_limit"

/** 换页、换屏之前的停留没让这个动作做:调用方不做它,按 [code] 报(见 [dwellStopped])。网页([ai.xianhuang.agent.core.cap.web.PageDwell])和 App 里(手机能力的停留)共用。 */
internal sealed class DwellStop(message: String) : Exception(message) {
    abstract val code: String
    /** 附在说明后面的细节;没有为 null。 */
    open val detail: String? get() = null
}

/**
 * 本任务里这个网站来的页、限制浏览快慢的这个 App 换的屏到了上限:不再换页、换屏,先回答或问用户。
 * [site] 是网站主机名或 App 包名;[scope] 说是哪一种上限,结果里连同已用次数和上限一起交给模型(见 [dwellStopped])。
 */
internal class PageLimitReached(val site: String, val pages: Int, val cap: Int, val scope: Scope) :
    DwellStop("Per-task ${scope.label} limit reached for $site: $pages of $cap used.") {
    /** 哪一种上限:[wire] 是结果里 navigationLimit.scope 的值。 */
    enum class Scope(val wire: String, val label: String) {
        /** 限制浏览快慢的 App 里换的屏([ai.xianhuang.agent.core.cap.phone.AppDwell])。 */
        APP_SCREENS("app_screens", "app screen"),
        /** 同一个网站来的页([ai.xianhuang.agent.core.cap.web.PageDwell])。 */
        WEB_PAGES("web_pages", "web page"),
    }

    override val code get() = PAGE_LIMIT
    override val detail get() = message
}

/** 停留中用户插了话:这次不做,先读那句话。 */
internal class DwellInterrupted : DwellStop("The pause before this action was cut short by a new message from the user.") {
    override val code get() = SKIPPED_FOR_NEW_MESSAGE
}

/**
 * 不做这个动作的工具结果:说明为什么停、接下来怎么办。到上限时另附 navigationLimit
 * {scope, target, used, limit},让模型知道是哪个上限停下的、用了几次。
 */
internal fun dwellStopped(e: DwellStop): ToolExecution {
    val failure = fail(e.code, listOfNotNull(FAILURE_MESSAGES.getValue(e.code), e.detail).joinToString(" "))
    if (e !is PageLimitReached) return failure
    val budget = buildJsonObject {
        put("scope", e.scope.wire)
        put("target", e.site)
        put("used", e.pages)
        put("limit", e.cap)
    }
    return failure.with(content = JsonObject(failure.content + ("navigationLimit" to budget)))
}
