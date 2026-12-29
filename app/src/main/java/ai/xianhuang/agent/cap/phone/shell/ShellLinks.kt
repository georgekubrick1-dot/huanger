package ai.xianhuang.agent.cap.phone.shell

import ai.xianhuang.agent.core.tool.LinkPolicy

/** 外壳服务打开链接前的两项判断,不依赖安卓类,单元测试直接调。 */
internal object ShellLinks {
    /** 链接不允许打开时返回 [ShellService.START_INVALID_LINK],允许为 null。分发器已查过,这里再查一次。 */
    fun refuse(action: String?, uri: String?, pkg: String?): Int? =
        if (LinkPolicy.check(action, uri, pkg) != null) ShellService.START_INVALID_LINK else null

    /** 能打开链接的 App 里有一个在主屏有任务就算在用;一个都解析不出时看不清,也按在用处理。 */
    fun inUse(candidates: List<String>, onMainScreen: Set<String>): Boolean =
        candidates.isEmpty() || candidates.any { it in onMainScreen }

    /**
     * 直接指定由哪个页面打开链接。能接的页面都在同一个 App 里时取系统排在最前的那个([candidates] 照系统匹配的先后,(包名, 类名)):
     * 不指定的话系统会在那几个页面之间弹「打开方式」,选哪个都是这个 App(0.7.3.20 UC 浏览器有两个页面都接网页链接)。
     * 分属几个 App 时为 null,照旧交给系统(用户设过默认的用默认的,没设过的问一次)。
     */
    fun pick(candidates: List<Pair<String, String>>): Pair<String, String>? =
        candidates.firstOrNull()?.takeIf { first -> candidates.all { it.first == first.first } }
}
