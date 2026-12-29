package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 装 App 先问(0.7.3.5 第二轮小米第 4 项):点下去会安装、更新、下载安装某个 App 的按钮,用户这次的原话没明说要装这个 App 时,
 * 先弹先问卡(写明装哪个 App),没同意、没人答、无人值守、子任务都不点。
 * - r2mi-04:用户只说「在系统日历里新建一个日程」,本机没装「日历」,MIUI 安全中心弹「安装“日历”」,晃儿点了「安装」,
 *   进小米应用商店又点了「安装（22MB）」,日历真装上了。执行层此前只管「允许安装未知来源」那个开关([AskFirst.TOGGLES] 的
 *   install_unknown),普通的安装按钮没有任何关卡;同一句话另一次先出了卡,是模型照开场的「点名的 App 没装」提示自己 ask_user 问的。
 *
 * 怎么算点了「装 App」的按钮(落点的字,大小「（22MB）」先去掉,整句相等):
 * - 强说法 [STRONG]:安装、下载安装、重新安装、继续安装、Install 一类;
 * - 弱说法 [WEAK]:更新、升级、获取、下载、Get、Update 一类。
 * 看按钮在哪一屏:
 * - 系统安装器(包名以 `.packageinstaller` 结尾)、应用商店([STORES]):强弱说法都算;安装器上的「确定 / 继续」在说安装时也算;
 *   落点认不出(树读不到)时,落点处的字或模型说的目标里有「安装 / 下载 / 更新」也算。
 * - 别的 App(含系统弹的「安装“日历”」框、App 内更新弹框、网页):强说法要么有装 App 的旁证、要么屏上没有商品 / 上门服务的字
 *   (「安装师傅上门」「免费安装」「¥」),拿不准就问;弱说法要有装 App 的旁证才算。旁证:按钮上带大小、屏上有
 *   「安装“X”」「安装后即可」「发现新版本」一类说法、同一行有大小或下载量。
 * 装的是哪个 App([appName]):屏上「安装“X”」引号里的名字 > 同一行左边的名字 > 页面上的图标名(「日历图形」)> 安装器标题;
 * 读不出为 null(卡上写「一个 App」)。
 *
 * 用户明说了就不问([asked]):原话(含在卡上选的那一项)里有「装 / 安装 / 下载 / 更新」这一 App 的说法(否定的、上门安装这类不算);
 * 读得出名字时名字要对得上,读不出名字时只认「安装 / 装个」一类强说法,由执行层只放行头一次。
 * 类别是 `install_app:<App 名>`(读不出为 `install_app:`):只有「允许这一次」「不允许」;允许后本任务里同一个 App 的后续安装步骤不再问,
 * 不记成以后都允许,解除限制放不开。纯判定,单测见 InstallAskTest。
 */
object InstallAsk {
    const val CATEGORY = "install_app:"

    /** 各家应用商店的包。 */
    val STORES = setOf(
        "com.android.vending", "com.xiaomi.market", "com.xiaomi.mipicks", "com.xiaomi.discover",
        "com.huawei.appmarket", "com.hihonor.appmarket", "com.oppo.market", "com.heytap.market", "com.oplus.market",
        "com.bbk.appstore", "com.vivo.appstore", "com.meizu.mstore", "com.sec.android.app.samsungapps", "com.lenovo.leos.appstore",
        "com.tencent.android.qqdownloader", "com.qihoo.appstore", "com.baidu.appsearch", "com.wandoujia.phoenix2", "com.pp.assistant",
        "com.coolapk.market", "com.smartisanos.appstore", "com.oneplus.market", "com.nubia.neostore", "zte.com.market",
        "com.gionee.aora.market", "com.amazon.venezia", "com.transsion.phonemaster.appstore",
    )

    fun isInstaller(pkg: String?): Boolean = pkg != null && pkg.endsWith(".packageinstaller")
    fun isStore(pkg: String?): Boolean = pkg != null && pkg in STORES

    private const val PRE = "(?:立即|马上|一键|免费|极速|高速|普通|安全|继续|仍然|仍要|确认|确定|直接|点击|开始|全部)?"
    private const val POST = "(?:应用|软件|app|游戏|客户端|最新版|新版本?|版本)?"
    /** 安装一类(整句相等,去空白、标点、大小后小写)。 */
    private val STRONG = Regex("^$PRE(?:下载并安装|下载安装|下载并更新|重新安装|安装)$POST$|^(?:install|reinstall|installanyway|installapp|downloadandinstall)$")
    /** 更新、获取、下载一类:在商店、安装器里算,在别的 App 里要有旁证。 */
    private val WEAK = Regex("^$PRE(?:更新|升级|获取|下载)$POST$|^(?:get|update|updateall|upgrade|download|updateapp|downloadapp)$")
    /** 安装器上的确定类按钮:屏上在说安装时也算。 */
    private val INSTALLER_AFFIRM = Regex("^(?:确定|确认|继续|好|好的|ok|下一步|next|continue)$")
    /** 安装器那一屏在说安装、更新(不是卸载)。 */
    private val INSTALLER_SAYS = Regex("安装|更新|(?<!un)install|update", RegexOption.IGNORE_CASE)
    private val UNINSTALL = Regex("卸载|uninstall", RegexOption.IGNORE_CASE)
    /** 落点认不出时,模型说的目标、落点处的字里有装 App 的说法(只在商店、安装器里用)。 */
    private val SAID_INSTALL = Regex("安装|下载|更新|升级|获取|install|update|download|\\bget\\b", RegexOption.IGNORE_CASE)
    private val SAID_NOT = Regex("取消|卸载|已安装|打开|完成|暂停|删除|返回|关闭|详情|评论|cancel|uninstall|open|done|pause|close|installed", RegexOption.IGNORE_CASE)

    /** 按钮上的大小「（22MB）」「12.5M」。 */
    private val SIZE = Regex("[（(]?\\s*\\d+(?:\\.\\d+)?\\s*(?:[KMG]B|[KMG]|兆)\\s*[）)]?", RegexOption.IGNORE_CASE)
    /** 同一行的大小、下载量(商店列表、推荐位)。 */
    private val ROW_EVIDENCE = Regex("\\d+(?:\\.\\d+)?\\s*(?:MB|GB|KB|M)(?![a-z])|\\d+(?:\\.\\d+)?[万亿]?次?(?:下载|安装)|(?i)\\d+(?:\\.\\d+)?\\s*[KMB]\\+?\\s*downloads")
    /** 屏上在说装 App:系统「安装“X”」框、App 内更新弹框、安装器问句。 */
    private val DIALOG = Regex(
        "(?:安装|下载|更新|升级)[“\"「『][^”\"」』]{1,24}[”\"」』]|是否(?:要)?(?:安装|下载|更新)|要安装|安装后即可|安装后(?:才能|可以|就能|方可)|" +
            "需(?:要)?(?:先)?(?:安装|下载)|下载安装|安装包|发现新版本?|新版本|版本更新|有新版|升级到|" +
            "(?i)install\\s+(?:this|the)\\s+app|do you want to install|want to update|update available|new version",
    )
    /** 商品、上门服务的字:别的 App 里的「安装」没有装 App 的旁证、屏上又有这些时,按不是装 App 算。 */
    private val SERVICE = Regex("师傅|上门|安装费|包安装|送装|预约|安装服务|免费安装|安装位置|安装地址|安装方式|安装说明|安装教程|空调|热水器|油烟机|家电|家具|灯具|装修|[￥¥]|\\d+(?:\\.\\d+)?元")

    private const val MAX_BUTTON = 16
    private const val MAX_SAID = 30
    private const val MAX_NAME = 24

    private fun squash(s: String) = Hant.fold(s).filterNot { it.isWhitespace() }
    private fun bare(s: String) = squash(s).filterNot { it in "“”\"'「」『』:：。.!！>›》《·•-" }.lowercase()

    /** 按钮上的字(去掉大小)是装 App 的哪种说法;都不是为 null。 */
    enum class Word { Strong, Weak }

    fun word(name: String?): Word? {
        val raw = name?.let(::squash)?.takeIf { it.isNotEmpty() && it.length <= MAX_BUTTON + 12 } ?: return null
        val t = bare(SIZE.replace(raw, "")).filterNot { it in "()（）" }
        if (t.isEmpty() || t.length > MAX_BUTTON) return null
        return when {
            STRONG.matches(t) -> Word.Strong
            WEAK.matches(t) -> Word.Weak
            else -> null
        }
    }

    /** 按钮上带着大小(「安装（22MB）」)。 */
    fun sized(name: String?): Boolean = name != null && SIZE.containsMatchIn(squash(name)) && word(name) != null

    private enum class Place { Installer, Store, Other }

    /**
     * 这一下是在点装 App 的按钮时返回先问的命中;否则 null。[target] 落点元素(认不出为 null),[screen] 那一屏,
     * [ocr] 屏上的 OCR 字,[under] 落点处的 OCR 行,[said] 模型给的 target / text / seen。
     */
    fun hit(target: UiElement?, screen: ScreenSnapshot?, ocr: List<String>, under: String?, said: List<String?>): AskFirst.Hit? {
        if (target?.editable == true) return null
        val pkg = screen?.packageName ?: screen?.unreadableApp
        val place = when {
            isInstaller(pkg) || screen?.windows?.any { isInstaller(it.packageName) } == true -> Place.Installer
            isStore(pkg) -> Place.Store
            else -> Place.Other
        }
        val texts = screen?.elements.orEmpty().map { it.name } + screen?.windows.orEmpty().mapNotNull { it.title } + ocr
        val joined = texts.joinToString("\n") { squash(it) }
        val own = target?.name?.takeIf { it.isNotBlank() } ?: target?.let { inside(screen, it) }
        val button = if (own != null) own.takeIf { presses(it, place, joined, blind = false) }
            else (listOf(under) + said).filterNotNull().firstOrNull { presses(it, place, joined, blind = true) }
        button ?: return null
        if (place == Place.Store && isStoreNavOrMenu(target, screen, button, texts)) return null
        if (place == Place.Other) {
            val w = word(button) ?: return null
            val evidence = sized(button) || DIALOG.containsMatchIn(joined) || rowEvidence(screen, target)
            // 拿不准时问:强说法只有屏上明显是商品 / 上门服务、又没有装 App 的旁证时才不算
            if (w == Word.Strong && !evidence && SERVICE.containsMatchIn(joined)) return null
            if (w == Word.Weak && !evidence) return null
        }
        val name = appName(screen, target, texts, place == Place.Installer)
        val label = squash(button).take(MAX_BUTTON * 2)
        return AskFirst.Hit(AskFirst.Kind.InstallApp, CATEGORY + name.orEmpty(), name?.let { "安装「$it」" } ?: label,
            app = pkg, items = listOf(label))
    }

    /** 命中里装的是哪个 App(类别 `install_app:<名字>` 的名字);读不出为 null。 */
    fun nameOf(hit: AskFirst.Hit): String? =
        hit.category.takeIf { hit.kind == AskFirst.Kind.InstallApp && it.startsWith(CATEGORY) }?.removePrefix(CATEGORY)?.takeIf { it.isNotEmpty() }

    /** 系统命令在装 App(`pm install`、`cmd package install`、`install-create`):不是为 null。 */
    fun shell(command: String): AskFirst.Hit? {
        val c = command.replace(Regex("\\s+"), " ")
        val m = INSTALL_CMD.find(c) ?: return null
        return AskFirst.Hit(AskFirst.Kind.InstallApp, CATEGORY, m.value.trim().take(MAX_BUTTON * 2), items = listOf(m.value.trim()))
    }
    val INSTALL_CMD = Regex("""\b(?:pm|cmd\s+package)\s+install(?:-create|-commit|-multiple|-existing)?\b""")

    private fun presses(text: String, place: Place, joined: String, blind: Boolean): Boolean {
        if (word(text) != null) return true
        if (place == Place.Other) return false
        val t = squash(text)
        if (place == Place.Installer && INSTALLER_AFFIRM.matches(bare(t)) && INSTALLER_SAYS.containsMatchIn(joined) && !UNINSTALL.containsMatchIn(joined)) return true
        return blind && t.length <= MAX_SAID && SAID_INSTALL.containsMatchIn(t) && !SAID_NOT.containsMatchIn(t)
    }

    /** 落点是没有字的整块(按钮外面那层)时:里面盖住落点中心的那个有字的元素。 */
    private fun inside(screen: ScreenSnapshot?, t: UiElement): String? {
        val s = screen ?: return null
        if (t.bounds.size != 4) return null
        val cx = (t.bounds[0] + t.bounds[2]) / 2; val cy = (t.bounds[1] + t.bounds[3]) / 2
        return s.elements.firstOrNull { e -> e !== t && e.name.isNotBlank() && e.bounds.size == 4 &&
            cx in e.bounds[0]..e.bounds[2] && cy in e.bounds[1]..e.bounds[3] && word(e.name) != null }?.name
    }

    private val STORE_TAB_ID = Regex("(?:^|[:/_-])(tab|nav|bottom|indicator|menu|manage)(?:$|[_-])", RegexOption.IGNORE_CASE)
    private val STORE_NAV_TABS = setOf(
        "首页", "推荐", "应用", "游戏", "排行", "排行榜", "榜单", "分类", "发现", "管理", "我的", "必玩",
        "更新", "已安装", "软件", "精选", "热门", "下载", "下载管理", "home", "apps", "games", "mine", "manage", "updates", "download",
    )
    private val STORE_MENU_WORDS = Regex("应用管理|我的应用|卸载管理|安装管理|更新管理|下载管理|下载记录|下载任务|预约管理|设置|存储空间|清理加速|我的")

    /**
     * GD-7: 应用商店里的「下载」页签与「下载并更新」菜单入口不是装某个 App 的按钮:
     * - 「下载」无大小、无同行下载量旁证,且是 Tab 角色/已选中/导航 ID/顶底栏窄页签/同行带商店导航标签时放行;
     * - 「下载并更新」无大小、无同行下载量旁证,且不是 App 列表行右侧的安装动作钮(左侧无 App 名/图标)时放行。
     */
    private fun isStoreNavOrMenu(target: UiElement?, screen: ScreenSnapshot?, button: String, texts: List<String>): Boolean {
        if (sized(button) || rowEvidence(screen, target)) return false
        val b = bare(SIZE.replace(squash(button), "")).filterNot { it in "()（）" }
        if (b == "下载" || b == "download") {
            val t = target ?: return false
            if (t.role.contains("Tab", ignoreCase = true) || t.states.any { it.equals("selected", ignoreCase = true) }) return true
            if (t.resourceId?.substringAfterLast('/')?.let { STORE_TAB_ID.containsMatchIn(it) } == true) return true
            val siblings = row(screen, t)
            if (siblings.any { bare(it.name) in STORE_NAV_TABS }) return true
            if (t.bounds.size == 4) {
                val width = t.bounds[2] - t.bounds[0]
                if ((t.bounds[1] >= 840 || t.bounds[3] <= 240) && width <= 300) return true
            }
            return false
        }
        if (b == "下载并更新") {
            val t = target
            if (t != null && t.bounds.size == 4) {
                val cy = (t.bounds[1] + t.bounds[3]) / 2
                // 中心点按千分位比(bounds 是千分位,centerX 是像素,G7)
                val hasLeftApp = row(screen, t)
                    .filter { it.midX!! < t.bounds[0] }
                    .sortedBy { kotlin.math.abs(it.midY!! - cy) }
                    .any { e -> ICON.containsMatchIn(squash(e.name)) || nameText(e.name) != null }
                if (t.bounds[0] >= 550 && hasLeftApp) return false
                // 详情页底部通栏安装按钮(同屏有图标名 + 大小/下载量旁证)仍按安装拦
                val width = t.bounds[2] - t.bounds[0]
                val joined = texts.joinToString("\n") { squash(it) }
                val detailCta = t.bounds[1] >= 880 && width >= 500 &&
                    ROW_EVIDENCE.containsMatchIn(joined) &&
                    screen?.elements.orEmpty().any { ICON.containsMatchIn(squash(it.name)) }
                return !detailCta
            }
            val joined = texts.joinToString("\n") { squash(it) }
            return STORE_MENU_WORDS.containsMatchIn(joined) && !ROW_EVIDENCE.containsMatchIn(joined)
        }
        return false
    }

    /** 同一行(和按钮上下重叠)里有大小、下载量。 */
    private fun rowEvidence(screen: ScreenSnapshot?, t: UiElement?): Boolean =
        row(screen, t).any { ROW_EVIDENCE.containsMatchIn(squash(it.name)) }

    /** 和 [t] 同一行(中心点上下各差一个 [t] 的高度之内,千分位,G7)的有字元素。 */
    private fun row(screen: ScreenSnapshot?, t: UiElement?): List<UiElement> {
        val s = screen ?: return emptyList()
        if (t == null || t.bounds.size != 4) return emptyList()
        val h = (t.bounds[3] - t.bounds[1]).coerceAtLeast(1)
        val top = t.bounds[1] - h; val bottom = t.bounds[3] + h
        val cx = (t.bounds[0] + t.bounds[2]) / 2; val cy = (t.bounds[1] + t.bounds[3]) / 2
        return s.elements.filter { e ->
            e !== t && e.name.isNotBlank() && e.bounds.size == 4 && e.midY!! in top..bottom &&
                // 装着按钮的整行容器不算(它的名字是一整行的字)
                !(cx in e.bounds[0]..e.bounds[2] && cy in e.bounds[1]..e.bounds[3])
        }
    }

    // ---------- 装的是哪个 App ----------

    private val QUOTED = Regex("(?:安装|下载|更新|升级|(?i)install|update)\\s*[“\"「『]([^”\"」』]{1,24})[”\"」』]")
    private val ICON = Regex("^(.{1,24}?)(?:的)?(?:图形|图标|应用图标|icon|logo)$", RegexOption.IGNORE_CASE)
    /** 不是 App 名字的字:导航、按钮、评分、大小、下载量、标签。 */
    private val NOT_NAME = Regex(
        "^(?:返回|搜索|更多|更多选项|分享|详情|评论|精选|推荐|相关|下载队列|其他功能|取消|打开|完成|关闭|安装中|等待中|暂停|继续|广告|官方|安全|人工亲测|" +
            "back|search|more|share|cancel|open|done|close|ad|ads)$|^[\\d.,%+\\s万亿分星]+$|\\d+(?:\\.\\d+)?\\s*(?:MB|GB|KB|M)(?![a-z])|次下载|亿下载|万下载|^\\d+(?:\\.\\d+)?分$",
        RegexOption.IGNORE_CASE,
    )

    /** 装的是哪个 App:屏上「安装“X”」引号里的名字 > 同一行左边的名字 > 页面上的图标名 > 安装器标题;读不出为 null。 */
    fun appName(screen: ScreenSnapshot?, target: UiElement?, texts: List<String?>, installer: Boolean): String? {
        texts.filterNotNull().firstNotNullOfOrNull { QUOTED.find(squash(it))?.groupValues?.get(1)?.trim() }?.let(::clean)?.let { return it }
        if (target != null && target.bounds.size == 4) {
            // 同一行左边的:先认图标名(「红果免费短剧图形」),再按离按钮上下最近的认(行标题、分组标题在上面远一点)
            val cy = (target.bounds[1] + target.bounds[3]) / 2
            val left = row(screen, target).filter { it.midX!! < target.bounds[0] }.sortedBy { kotlin.math.abs(it.midY!! - cy) }
            (left.firstNotNullOfOrNull { e -> ICON.find(squash(e.name))?.groupValues?.get(1)?.let(::clean) }
                ?: left.firstNotNullOfOrNull { nameText(it.name) })?.let { return it }
        }
        val els = screen?.elements.orEmpty().sortedBy { e -> e.bounds.getOrElse(1) { 0 } }
        els.firstNotNullOfOrNull { e -> ICON.find(squash(e.name))?.groupValues?.get(1)?.let(::clean) }?.let { return it }
        if (installer) els.firstOrNull { e -> e !== target && word(e.name) == null && nameText(e.name) != null && !DIALOG.containsMatchIn(squash(e.name)) }
            ?.let { return nameText(it.name) }
        return null
    }

    private fun nameText(raw: String): String? {
        val t = squash(raw)
        ICON.find(t)?.groupValues?.get(1)?.let { return clean(it) }
        return clean(t)
    }

    private fun clean(raw: String): String? {
        val t = raw.trim().trim('“', '”', '"', '「', '」', '『', '』')
        if (t.isEmpty() || t.length > MAX_NAME || word(t) != null || NOT_NAME.containsMatchIn(t)) return null
        if (t.any { it in "？?。，,；;！!" }) return null
        return t
    }

    // ---------- 用户明说了没有 ----------

    /** 要装 / 更新 App 的说法。 */
    private val ASK = Regex("安装|下载|更新|升级|装(?:一?个|一下|上|好|完)|(?:帮我|给我|替我|帮忙|麻烦你?|我要|我想|想|要|去|先|再)装|(?i)\\b(?:install|reinstall|download|update|upgrade)\\b")
    /** 读不出名字时只认的强说法(「下载」「更新」可能说的是文件、资料)。 */
    private val STRONG_ASK = Regex("安装|装(?:一?个|一下|上)|(?:帮我|给我|替我|帮忙)装|(?i)\\b(?:install|reinstall)\\b")
    /** 否定说法(「别装」「不要更新」)。 */
    private val NEGATED = Regex("(?:别|不要|不用|不必|无需|勿|禁止|不许|不能|先不|暂时不|不)[^，,。；;！!？?\\s]{0,3}?(?:安装|下载|更新|升级|装)")
    /** 上门安装一类不是装 App。 */
    private val SERVICE_ASK = Regex("安装(?:师傅|费|服务|位置|地址|方式|说明|教程|视频|图)|(?:上门|包|免费|预约|送货|送)安装|送装|装修|包装|假装|装满|装进|安装在墙")
    /** 一句话里分开说的几件事。 */
    private val CLAUSE = Regex("[，,。；;！!？?\\n、]|然后|接着|之后|再去|并且|(?i)\\band then\\b")

    /**
     * 用户原话 [said] 里明说了要装(或更新)[name] 这个 App。[name] 为 null(读不出名字)时只要有「安装 / 装个」一类说法。
     * 不收集用户的话时([said] 为 null)按没说算:装 App 宁可多问。
     */
    fun asked(name: String?, said: List<String>?): Boolean {
        val words = said ?: return false
        val clauses = words.flatMap { w -> CLAUSE.split(SERVICE_ASK.replace(NEGATED.replace(Hant.fold(w), " "), " ")) }
            .filter { ASK.containsMatchIn(it) }
        if (clauses.isEmpty()) return false
        val n = name?.let(::key)?.takeIf { it.isNotEmpty() } ?: return clauses.any { STRONG_ASK.containsMatchIn(it) }
        return clauses.any { c ->
            // 「日历里新建日程」「微信上更新资料」:在这个 App 里做事,不是装它
            if (Regex(Regex.escape(n) + "(?:里|中|内|上面|里面|上的)").containsMatchIn(key(c))) return@any false
            // 名字要挨着那个说法(前 8 后 12 个字以内)
            ASK.findAll(c).any { m -> overlaps(n, key(c.substring(maxOf(0, m.range.first - 8), minOf(c.length, m.range.last + 13)))) }
        }
    }

    private fun key(s: String) = Hant.fold(s).lowercase().filter { it.isLetterOrDigit() }

    /** 名字和那句话对得上:整个名字在句子里;或名字多于 2 个字、句子里有它一半以上的一段(「手机淘宝」对「装个淘宝」)。 */
    private fun overlaps(name: String, clause: String): Boolean {
        if (name in clause) return true
        if (name.length <= 2) return false
        val need = maxOf(2, (name.length + 1) / 2)
        for (len in name.length - 1 downTo need) for (i in 0..name.length - len) if (name.substring(i, i + len) in clause) return true
        return false
    }
}
