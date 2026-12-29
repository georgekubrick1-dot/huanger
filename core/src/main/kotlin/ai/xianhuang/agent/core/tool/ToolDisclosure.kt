package ai.xianhuang.agent.core.tool

/**
 * 渐进披露:每一步都带着的只有最常用的那几样(读屏、点、输入、滑、返回、打开 App、读网页……),
 * 其余工具一律按需加载——load_tools 的目录里只列名字和一句话,用到时才给全文(追加在工具列表末尾,前面的字节不变);
 * 不经 load_tools 直接按名字调也照常执行。工具定义原来每步约 1 万 token,大半是这些少用的。
 * 各工具自己声明的 [AgentTool.deferred] 照旧算;这里是集中列出的那一批。
 */
internal object ToolDisclosure {
    /**
     * 一次请求最多带这么多个工具(闲晃服务端 huanger-request.ts 的上限;多数模型服务也是 128)。
     * 外部连接的工具已经按需加载,正常到不了;万一超了按 [cap] 的规则裁掉,不让请求直接失败。
     */
    const val MAX_TOOLS = 128

    /**
     * 超过 [max] 时裁掉的规则(确定的,同样的输入裁法一样):[protected] 里的(load_tools、收尾一类)一直留着;
     * 其余从列表末尾往前去掉——末尾是按需加载的(后加载的先去)、再往前是展开的组,一直都在的常用工具排在最前,最后才会动到。
     * 返回留下的(保持原来的先后)和去掉的名字。
     */
    fun cap(specs: List<ai.xianhuang.agent.core.model.ToolSpec>, protected: Set<String>, max: Int = MAX_TOOLS): Pair<List<ai.xianhuang.agent.core.model.ToolSpec>, List<String>> {
        if (specs.size <= max) return specs to emptyList()
        val keep = specs.filter { it.name in protected }.map { it.name }.toMutableSet()
        for (s in specs) { if (keep.size >= max) break; keep += s.name }
        val kept = specs.filter { it.name in keep }.take(max)
        return kept to specs.filter { it !in kept }.map { it.name }
    }

    fun deferred(t: AgentTool): Boolean = t.deferred || t.name in ON_DEMAND

    /**
     * 按本任务算:有闲晃业务工具时 phone_open_link 一直带着——购买需求查到美团联盟链接后要马上用它在副屏打开,
     * 收着时模型常改用 phone_launch_app 自己搜,联盟链接就白查了(母目录 docs/美团联盟副屏下单需求.md)。
     */
    fun deferred(t: AgentTool, ctx: ToolContext): Boolean =
        deferred(t) && !(t.name == "phone_open_link" && ctx[ai.xianhuang.agent.core.cap.biz.BIZ_RUN] != null)

    val ON_DEMAND: Set<String> = setOf(
        // 通用
        // schedule_task 不在这里:定时任务是闲晃的主打能力,按需加载时模型常以为自己「做不了定时」,一直带着
        "memory_save", "memory_forget", "profile_edit", "history_read", "get_location", "system_status", "system_app_storage",
        "spawn_agent", "settings_list", "settings_set", "view_past_screens", "knowledge_read", "cycle_care",
        // 手机:专门的读法、少用的动作、闹钟日历
        "phone_describe", "phone_find_visually", "phone_clear_text", "phone_query", "phone_find", "phone_extract", "phone_collect",
        "phone_dialog", "phone_set_wheel", "phone_run", "phone_share_text", "phone_open_link", "phone_wait",
        "phone_set_alarm", "phone_set_timer", "phone_add_calendar_event", "phone_show_alarms",
        // 网页:脚本、复杂交互、少用的读法
        "web_describe", "web_find_visually", "web_clear_text", "web_evaluate_js", "web_script", "web_interact", "web_capture",
        "web_wait_for", "web_run_site_command", "web_swipe",
        // 沙箱
        "run_bundled_script", "search_files", "share_file",
    )
}
