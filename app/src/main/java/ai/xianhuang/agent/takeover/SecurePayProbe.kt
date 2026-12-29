package ai.xianhuang.agent.takeover

/**
 * 付款交接时的只读取证(XH4-001:付完款后微信里截屏被系统拦)。
 *
 * 在付款交出、交回、自动交还那一刻,用内置助手以 shell 身份跑一条只读命令([COMMAND]:`dumpsys window` / `dumpsys display`),
 * 记下三件事写进运行记录:主屏此刻看得见的窗口里有没有带 FLAG_SECURE 的(和主屏焦点窗口是哪个包)、
 * 有没有对别的 App 公开的虚拟屏(不带 FLAG_PRIVATE 的就是 PUBLIC,名字和标志一并记)、付款 App 的任务此刻在哪块屏。
 * 不点、不挪、不改任何东西;只记包名,不记页面上的字。解析是纯函数,单元测试直接测。
 */
object SecurePayProbe {
    /** 分段输出,各段用 [MARK] 开头的一行隔开;每段只留要用的行,输出很小。 */
    val COMMAND = listOf(
        "echo '$MARK windows'",
        "dumpsys window windows | grep -E '^  Window #|^    mDisplayId=|^      fl=|^    isVisible='",
        "echo '$MARK focus'",
        "dumpsys window displays | grep -E '^  Display: mDisplayId=|^  mCurrentFocus='",
        "echo '$MARK displays'",
        "dumpsys display | grep -E '^    mBaseDisplayInfo=' | cut -c1-360",
    ).joinToString("; ")

    /** 只读列出所有窗口的屏号、标志和可见性(小窗黑屏时据此认出是哪个 App 自己设了 FLAG_SECURE)。 */
    const val WINDOWS_COMMAND = "dumpsys window windows | grep -E '^  Window #|^    mDisplayId=|^      fl=|^    isVisible='"

    data class SecureWindow(val displayId: Int, val packageName: String?)
    data class VirtualScreen(val displayId: Int, val name: String, val public: Boolean, val flags: List<String>)

    data class Result(
        /** 主屏上看得见、带 FLAG_SECURE 的窗口;读不到窗口段为 null。 */
        val mainSecure: List<SecureWindow>?,
        /** 主屏焦点窗口所属的包;没有焦点或读不到为 null。 */
        val mainFocus: String?,
        /** 主屏以外的屏(名字、是否公开、标志);读不到显示段为 null。 */
        val screens: List<VirtualScreen>?,
    ) {
        val publicScreens: List<VirtualScreen>? get() = screens?.filter { it.public }
    }

    fun parse(out: String): Result {
        val sections = sections(out)
        return Result(
            sections["windows"]?.let(::secureOnMain),
            sections["focus"]?.let(::mainFocus),
            sections["displays"]?.let(::screens),
        )
    }

    /**
     * 运行记录里的一行,如
     * `stage=handover main_secure=yes(com.tencent.mm) focus=com.tencent.mm public_vd=huanger-agent#5[TRUSTED,OWN_FOCUS] pay_task=com.tencent.mm@0`。
     * [payTask] 是付款 App 的任务此刻所在的屏(-1 为任务已不在),不知道付款 App 为 null。
     */
    fun line(stage: String, r: Result, payPackage: String?, payTaskDisplay: Int?): String = buildString {
        append("stage=").append(stage)
        append(" main_secure=")
        append(when {
            r.mainSecure == null -> "unknown"
            r.mainSecure.isEmpty() -> "no"
            else -> "yes(" + r.mainSecure.mapNotNull { it.packageName }.distinct().joinToString(",").ifEmpty { "?" } + ")"
        })
        append(" focus=").append(r.mainFocus ?: "-")
        append(" public_vd=")
        append(when (val pub = r.publicScreens) {
            null -> "unknown"
            else -> if (pub.isEmpty()) "none" else pub.joinToString(",") { s -> "${s.name}#${s.displayId}[${s.flags.joinToString(",")}]" }
        })
        if (payPackage != null) append(" pay_task=").append(payPackage).append('@').append(payTaskDisplay ?: -1)
    }

    private fun sections(out: String): Map<String, List<String>> {
        val map = LinkedHashMap<String, MutableList<String>>()
        var cur: MutableList<String>? = null
        for (raw in out.lineSequence()) {
            val line = raw.trimEnd('\r')
            if (line.startsWith(MARK)) {
                cur = mutableListOf<String>().also { map[line.removePrefix(MARK).trim()] = it }
                continue
            }
            cur?.add(line)
        }
        return map
    }

    /** 窗口段:每个窗口依次是 `Window #n Window{.. u0 包/页面}:`、`mDisplayId=`、`fl=`、`isVisible=`。 */
    internal fun secureOnMain(lines: List<String>): List<SecureWindow> = secureOn(lines, MAIN)

    /** [displayId] 这块屏上看得见、由 App 自己带了 FLAG_SECURE 的窗口(系统截出来是黑的,闲晃去不掉)。 */
    fun secureOn(lines: List<String>, displayId: Int): List<SecureWindow> {
        val found = ArrayList<SecureWindow>()
        var pkg: String? = null
        var display = -1
        var secure = false
        for (l in lines) {
            val t = l.trim()
            when {
                t.startsWith("Window #") -> {
                    pkg = WINDOW_PKG.find(t)?.groupValues?.get(1)
                    display = -1
                    secure = false
                }
                t.startsWith("mDisplayId=") -> display = t.removePrefix("mDisplayId=").takeWhile { it.isDigit() }.toIntOrNull() ?: -1
                t.startsWith("fl=") -> secure = t.removePrefix("fl=").split(' ').any { it == "SECURE" }
                t.startsWith("isVisible=") -> if (secure && display == displayId && t == "isVisible=true") found += SecureWindow(display, pkg)
            }
        }
        return found
    }

    /**
     * 副屏画面连着全黑时用:[out] 是 [WINDOWS_COMMAND] 的输出,返回 [displayId] 这块屏上看得见、自己带了 FLAG_SECURE 的
     * 那个 App 的包名;读不到输出或这块屏上没有这样的窗口为 null(这时小窗放「暂时取不到画面」的兜底,不下「禁止截屏」的结论)。
     * 只按屏号认,不看主屏、不看焦点窗口:副屏上的窗口从来不是焦点(OPPO Reno10 淘宝登录页在副屏 13 上,焦点在主屏的闲晃)。
     */
    fun secureAppOn(out: String?, displayId: Int): String? =
        out?.let { secureOn(it.lines(), displayId).firstNotNullOfOrNull { w -> w.packageName } }

    /** 焦点段:`Display: mDisplayId=0 ...` 之后那一行 `mCurrentFocus=Window{.. u0 包/页面}`。 */
    internal fun mainFocus(lines: List<String>): String? {
        var display = -1
        for (l in lines) {
            val t = l.trim()
            if (t.startsWith("Display: mDisplayId=")) display = t.removePrefix("Display: mDisplayId=").takeWhile { it.isDigit() }.toIntOrNull() ?: -1
            else if (t.startsWith("mCurrentFocus=") && display == MAIN) return WINDOW_PKG.find(t)?.groupValues?.get(1)
        }
        return null
    }

    /** 显示段:`mBaseDisplayInfo=DisplayInfo{"名字", displayId N, displayGroupId G, FLAG_A, FLAG_B, real ...`。 */
    internal fun screens(lines: List<String>): List<VirtualScreen> = lines.mapNotNull { l ->
        val m = DISPLAY_INFO.find(l) ?: return@mapNotNull null
        val id = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
        if (id == MAIN) return@mapNotNull null
        val flags = FLAG.findAll(l).map { it.groupValues[1] }.distinct().toList()
        VirtualScreen(id, m.groupValues[1], public = "PRIVATE" !in flags, flags = flags)
    }.distinctBy { it.displayId }

    const val MARK = "##xh-probe"
    /** 运行记录里这一条 State 的名字。 */
    const val EVENT = "payment_probe"
    private const val MAIN = 0
    private val WINDOW_PKG = Regex("""Window\{\S+ u\d+ ([A-Za-z0-9_.]+)/""")
    private val DISPLAY_INFO = Regex("""DisplayInfo\{"([^"]*)", displayId (\d+)""")
    private val FLAG = Regex("""\bFLAG_([A-Z_]+)""")
}
