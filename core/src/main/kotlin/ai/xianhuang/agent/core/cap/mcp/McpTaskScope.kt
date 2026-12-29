package ai.xianhuang.agent.core.cap.mcp

/**
 * 任务开头连哪些「连接应用」:只连和这次任务对得上的,对不上的这次不连(上报 1a70953a,0.7.2:
 * 让晃儿去淘宝、京东、拼多多比价,开局把用户连过的腾讯文档、云效、高德、滴滴全连了一遍,腾讯文档没连上,
 * 任务卡片上出了「MCP 服务器连接失败:腾讯文档」,用户以为晃儿去连了文档 MCP)。
 *
 * 对得上 = 下面任一条出现在这次的话或同一对话前几轮用户的话里(不分大小写):
 * - 点名:配置名、目录中文名/英文名、目录编号;
 * - 目录说明里的能力短语、已连接官方服务的常用说法(和开局预载同一套,见 [mcpOfficialMatches]);
 * - 这个条目所在分类的常用说法([CATEGORY_WORDS],如文档类的「文档」「表格」)。
 *
 * 用户在「MCP 服务器」里手动填地址加的(目录里没有这个条目)看不出能做什么,照旧每次都连。
 */
object McpTaskScope {
    /** 分类的常用说法:用户不点名应用、只说要做的事时靠它认。只放这一类专有的词,不放「查」「买」这类哪儿都有的。 */
    private val CATEGORY_WORDS: Map<String, List<String>> = mapOf(
        "docs" to listOf("文档", "表格", "云文档", "在线文档", "云盘", "网盘", "文件夹", "笔记", "知识库", "word", "excel", "docs", "sheet"),
        "office" to listOf("会议", "日程", "日历", "待办", "清单", "审批", "邮件", "邮箱", "表单", "问卷", "工作项", "工单", "看板", "群聊", "群里"),
        "maps" to listOf("导航", "路线", "怎么走", "怎么去", "附近", "多远", "天气", "路况"),
        "travel" to listOf("打车", "叫车", "网约车", "机票", "航班", "火车票", "高铁", "动车", "酒店", "门票"),
        "search" to listOf("联网搜索", "搜一下网上", "网上查", "新闻", "资讯", "热点"),
        "finance" to listOf("股票", "行情", "持仓", "工商信息", "企业信息", "查公司", "股东", "诉讼"),
        "dev" to listOf("代码", "仓库", "github", "gitlab", "分支", "流水线", "部署", "合并请求"),
        "design" to listOf("设计稿", "原型", "白板", "3d 模型", "生成视频"),
    )

    /**
     * [connector] 是这条配置在目录里的条目(手动添加的为 null);[name] 是配置名;[texts] 是这次的话和前几轮用户的话。
     */
    fun relevant(texts: List<String>, connector: McpConnector?, name: String): Boolean {
        if (connector == null) return true
        val text = texts.filter { it.isNotBlank() }.joinToString("\n")
        if (text.isBlank()) return false
        val names = listOfNotNull(name, connector.nameZh, connector.name, connector.id)
        if (names.any { mcpNamedIn(text, it) }) return true
        if (mcpOfficialMatches(text, connector.id)) return true
        val phrases = connector.description.zh.split(Regex("[、，,；;与和及或（）() ：:]+")).filter { it.length >= 3 }
        if (phrases.any { mcpNamedIn(text, it) }) return true
        return CATEGORY_WORDS[connector.category].orEmpty().any { mcpNamedIn(text, it) }
    }
}
