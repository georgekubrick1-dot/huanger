package ai.xianhuang.agent.core.knowledge

enum class Surface { Android, Web, Desktop }

/** 一份 App(APP.md,[Surface.Android])或站点(SITE.md,[Surface.Web])知识。 */
data class KnowledgeEntry(
    val name: String,
    val display: String,
    val surface: Surface,
    val packages: List<String>,
    val domains: List<String>,
    val aliases: List<String>,
    val open: String?,
    val description: String,
    val body: String?,
    /** 同一 App 有多个包名时,别名到各自包名的对应(如“美团外卖”→外卖独立包)。 */
    val packageAliases: Map<String, String> = emptyMap(),
    /** 真机验证过、可用 open_link 直达的页面;头部写作 `links: ["名称 | uri", "名称 | uri | 包名", …]`。 */
    val links: List<Link> = emptyList(),
    /** 同一服务另一种运行面的条目名:App 条目写它的站点,站点条目写它的 App。 */
    val related: List<String> = emptyList(),
    /** 站点命令的声明(只有站点有);脚本正文由 [GuideCatalog.siteCommands] 取。 */
    val commands: List<SiteCommandDecl> = emptyList(),
    /** 正文附了 Huanger 自学、还没核实的 App 知识试用稿。 */
    val trial: Boolean = false,
) {
    /** 同一服务的 App 与站点共用的名字:站点关联了 App 时取 App 的名字。 */
    val service: String get() = if (surface == Surface.Web) related.firstOrNull() ?: name else name
}

/** 一条可直达的链接;网页链接要带 [packageName](由哪个 App 打开)。 */
data class Link(val name: String, val uri: String, val packageName: String? = null) {
    /** 带 [KEYWORD] 空位的搜索链接:打开时把关键词编码后填进去(如淘宝、拼多多的搜索结果页),不受提速开关 deepLinks 限制。 */
    val template: Boolean get() = KEYWORD in uri

    /** 把 [keyword] 按网址编码填进空位;不是模板时原样返回。 */
    fun fill(keyword: String): String = uri.replace(KEYWORD, encode(keyword))

    companion object {
        const val KEYWORD = "{keyword}"
        /** 空格写成 %20(App 内的搜索页不一定认 +)。 */
        fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}
