package ai.xianhuang.agent.takeover

/**
 * 0.7.1.2「我来操作」换屏时的色域差(CONFIG_COLOR_MODE):主屏是广色域(widecg,有的还有 hdr),晃儿的虚拟副屏不是,
 * 系统按屏算配置,任务换屏就差出 colorMode;最上面的页面没在清单里声明处理它(configChanges 不含 colorMode)时,
 * 系统把页面销毁重建,B 站、美团、淘宝首页这类页面回到开头。
 *
 * 系统层面改不了(真机核实):虚拟屏的 supportedColorModes 由
 * VirtualDisplayAdapter 写死为 [0];requestColorMode 要 CONFIGURE_DISPLAY_COLOR_MODE(shell 没有);WindowContainerTransaction
 * 的配置覆盖只收 CONTROLLABLE_CONFIGS(不含 colorMode),塞进去也被系统丢掉。所以只做兜底:挪之前判断会不会重建,
 * 会的话卡片如实说「这个 App 换屏会刷新页面」,交回时记下用户停下的那页,晃儿先回到那一页再往下做。
 */
object ColorModeGap {
    /** ActivityInfo.CONFIG_COLOR_MODE。 */
    const val CONFIG_COLOR_MODE = 0x4000

    /** 交回时记下的那页字最多几条、每条多长(给晃儿认页面用,不是读屏)。 */
    const val PAGE_KEY_MAX = 8
    const val PAGE_KEY_CHARS = 30

    /**
     * 两块屏算出来的 colorMode 不同,且页面没声明处理 colorMode([configChanges] 读不到为 null,按不重建算,免得乱报)时会重建。
     */
    fun relaunches(main: Gamut, agent: Gamut, configChanges: Int?): Boolean =
        configChanges != null && configChanges and CONFIG_COLOR_MODE == 0 && main != agent

    /** 用户停下那页上的关键字:去空白、去重、截短,取前 [PAGE_KEY_MAX] 条。 */
    fun pageKey(texts: List<String>): List<String> =
        texts.asSequence().map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.length >= 2 }
            .map { it.take(PAGE_KEY_CHARS) }.distinct().take(PAGE_KEY_MAX).toList()

    /** 一块屏和 colorMode 有关的两项(Display.isWideColorGamut / isHdr)。 */
    data class Gamut(val wide: Boolean, val hdr: Boolean)
}
