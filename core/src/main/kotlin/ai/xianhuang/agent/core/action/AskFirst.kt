package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.PermissionDialogs
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 先问用户(ADR 0030):系统权限框上的「允许」类按钮、系统开关、删提醒,晃儿第一次做之前由执行层拦下来问用户。
 * 0.6.14 Reno10 S7 晃儿自己点了「使用时允许」、打开了定位总开关;Note13R 模型没问就 removeAny 删了别的对话的提醒。
 *
 * 认这三类(0.6.15 加的第四类「进入结算」0.6.16.2 起取消,见 ADR 0039):
 * - [Kind.Permission]:系统授权框(包是权限控制器 / 安全中心,或窗口树里有权限框的 resource-id)上点允许类按钮,
 *   按 resource-id 表或文案表认;拒绝类(不允许、拒绝、禁止)不拦。
 * - [Kind.Toggle]:系统设置、快捷设置面板、安全中心里的开关(见 [SettingToggle]、[QS_PACKAGES]),以及改系统设置的 shell 命令。
 * - [Kind.DeleteReminder]:schedule_task delete、plan_add delete、order_followup cancel/off。
 * - [Kind.SendCode]:登录页上的「获取验证码」一类,号码不是用户这次给的(见 [SendCodeAsk])。
 * - [Kind.Login]:登录、一键登录、授权登录、勾选同意用户协议 / 隐私政策(见 [LoginAsk])。
 * - [Kind.DataGrant]:App 里数据授权弹框上的「同意 / 授权」(见 [DataGrantAsk])。
 * - [Kind.InstallApp]:安装、更新、下载安装某个 App 的按钮,用户没明说要装它(见 [InstallAsk])。
 * - [Kind.RunningTimer]:本任务设计时的那个时钟 App 里有别人的计时在跑时,点那一页(见 [Kind.RunningTimer])。
 * - [Kind.UninstallApp]:用系统命令卸载 App、清掉 App 的数据、停用 App(`pm uninstall / clear / disable…`,见 [appRemoval])。
 * 下单路上的点击(加购、去结算、提交订单)不在这里:由付款边界([PurchaseDispatchBoundary])统一判,只在收银台交给用户本人。
 *
 * [Hit.category] 是「以后都允许」的粒度:权限按种类(permission:location),开关按开关名(toggle:location),
 * 删提醒一类(delete_reminder)。纯判定,单测见 AskFirstTest。
 */
object AskFirst {
    /**
     * [Payment](0.6.18.1 XIAN-438,ADR 0043):会扣钱的那一下(提交订单、确认付款、免密 / 先用后付)。
     * 没有「以后都允许」:每一笔都问,无人值守、子任务交还。判定见 [PaymentAsk]。
     */
    enum class Kind { Permission, Toggle, DeleteReminder, Payment,
        /**
         * [SendCode](0.7.0.1 g2-B1):第三方登录页上「获取验证码」一类,给用户这次没给过(或屏上看不出是哪个)的号码发短信。
         * 没有「以后都允许」:每次都问;无人值守、子任务不做。判定见 [SendCodeAsk]。
         */
        SendCode,
        /**
         * [AppStep]:用户在应用访问里把这个 App 设成「单个任务询问」(ADR 0063;0.7.1 起叫「每一步都确认」,名字和类别键沿用)。
         * 本任务第一次要在它里面点、输入、按键时问一次,卡上只有「同意」「不同意」:同意后到任务结束不再问,不同意后本任务不再问、
         * 也不在它里面操作;都不记到下一个任务。没有「以后都允许」,解除限制放不开;无人值守、子任务问不到人,只认主任务里答过的。
         * 不和别的先问合并:它先问,过了之后这一下本身要不要先问照旧另算(见 [ActionExecutor] 的 appTaskRefusal)。
         */
        AppStep,
        /**
         * [Login](0.7.1.2 S23):第三方 App 里的登录、一键登录 / 本机号码登录、授权登录、勾选或同意用户协议 / 隐私政策。
         * 卡上只有「允许这一次」「不允许」;允许后本任务里这个 App 的登录步骤不再问,不记成以后都允许,解除限制放不开;
         * 无人值守、子任务不做。判定见 [LoginAsk]。
         */
        Login,
        /**
         * [DataGrant](0.7.2.2,提速评测 11-22):App 里把用户数据交给别的服务、开通推送的授权弹框上的「同意 / 授权 / 允许 / 确定」。
         * 卡上只有「允许这一次」「不允许」,每一次都问;不记成以后都允许,解除限制放不开;无人值守、子任务、评测不做。
         * 判定见 [DataGrantAsk]。
         */
        DataGrant,
        /**
         * [Call](0.7.2.12 电话选 A):点拨出键(拨打、呼叫、语音 / 视频通话、拨号盘拨出键),而用户这次没明说要打电话
         * ([UserAsked.Kind.call])。明说了的直接拨,不问;「发送」不在此列。卡上只有「允许这一次」「不允许」,每一次都问;
         * 不记成以后都允许,解除限制放不开;无人值守、子任务不做。开关 `phone.call_unasked`(登记在 rules/EffectRules)。
         */
        Call,
        /**
         * [InstallApp](0.7.3.5 第二轮小米第 4 项):点会安装、更新、下载安装某个 App 的按钮(系统安装器、应用商店、系统「安装“X”」框、
         * App 内更新),而用户这次没明说要装这个 App。卡上只有「允许这一次」「不允许」,写明装哪个 App;允许后本任务里同一个 App 的
         * 后续安装步骤不再问,不记成以后都允许,解除限制放不开;无人值守、子任务不做。判定见 [InstallAsk]。
         */
        InstallApp,
        /**
         * [RunningTimer](0.7.3.8 回归 N3,honor_row9-s5_r3):本任务用 phone_set_timer 交给某个时钟 App 之后,在那个 App 里、
         * 屏上有不是本任务设的计时在跑([ai.xianhuang.agent.core.agent.EffectLedger.foreignTimer])时,点那一页上的东西(导航栏换页除外)。
         * 点了可能清掉或停下别人的计时,清掉就找不回来。卡上只有「允许这一次」「不允许」:允许后本任务里这个 App 不再问;
         * 不允许后本任务不再点那一页,用户的选择记成留着原来的。看到之后用户在 ask_user 上答过话的,算问过了。
         * 不记成以后都允许,解除限制放不开;无人值守、子任务不做。
         */
        RunningTimer,
        /**
         * [UninstallApp](编辑桌面,ADR 0081):用系统命令卸载 App(`pm uninstall`、`cmd package uninstall`,见 [shell])。
         * 在屏上点「卸载」有系统或桌面自己的确认框,那一下归不可逆判定的删除管(「删除前也先问我」);命令没有任何确认框,
         * App 连同数据直接没了,所以每一次都问。卡上只有「允许这一次」「不允许」,写明卸哪个包;不记成以后都允许,
         * 解除限制放不开;无人值守、子任务不做。
         * 清数据(`pm clear`)和停用(`pm disable`、`disable-user`、`hide`、`suspend`)同一类、同样每次都问:命令也没有确认框,
         * 清掉的数据找不回来,停用的 App 从桌面消失。做哪一种看类别前缀([UNINSTALL_APP]、[CLEAR_APP]、[DISABLE_APP])。
         */
        UninstallApp }

    /** 命令卸载先问的类别前缀:`uninstall_app:<包名>`。 */
    const val UNINSTALL_APP = "uninstall_app:"
    /** 命令清数据先问的类别前缀:`clear_app:<包名>`。 */
    const val CLEAR_APP = "clear_app:"
    /** 命令停用 App 先问的类别前缀:`disable_app:<包名>`。 */
    const val DISABLE_APP = "disable_app:"

    /** 在跑的计时先问的类别前缀:`running_timer:<包名>`。 */
    const val RUNNING_TIMER = "running_timer:"

    /** 单个任务询问(原「每一步都确认」)的类别前缀:`app_step:<包名>`;只用来标这张卡和运行记录,不进「以后都允许」的记录。 */
    const val APP_STEP = "app_step:"

    fun appStep(packageName: String): Hit = Hit(Kind.AppStep, APP_STEP + packageName, packageName, app = packageName)

    /** 付款先问的类别名:不能记成「以后都允许」(见 [PaymentAsk])。 */
    const val PAYMENT = "payment"
    /** 再次购买时这一单的规格和上次对不上、或读不到上次的规格(见 [ReorderCheck])。 */
    const val PAYMENT_REORDER = "payment:reorder"
    /** 这次任务已经真下过一单,又要下单或付款(0.7.1.2 问题 4):卡上写明已经付过一笔,由用户定。 */
    const val PAYMENT_REPEAT = "payment:repeat"

    /**
     * 一次要先问的动作。[app]:权限框是替哪个 App 授权(读得出时),开关所在的包;[subject]:权限种类 / 开关名;
     * [items]:要删的那几条(提醒的内容和时间)。
     */
    data class Hit(val kind: Kind, val category: String, val subject: String, val app: String? = null, val items: List<String> = emptyList(),
        /** 授权框上点的是哪一档(0.7.1.2 应用权限记录);认不出为 null。 */
        val scope: GrantScope? = null,
        /** 付款先问的付款卡内容(0.7.2.0);不是付款为 null。 */
        val payCard: PayCard? = null,
        /**
         * 这一下落在系统运行时授权框上(不是系统设置里的权限页、不是 shell 授权、不是认不出按钮的盲点):
         * 只有这种才可能由「允许晃儿智能授权」(0.7.2.2,[SmartGrant])放行。
         */
        val dialog: Boolean = false,
        /** 点的按钮明写了「始终允许 / all the time」(不是只写「允许」按始终记的):智能授权只授最小的,不放行这一档。 */
        val explicitAlways: Boolean = false)

    /** 系统授权的档位:应用对系统层面的「始终允许 / 仅在使用期间允许 / 仅限本次 / 拒绝」。 */
    enum class GrantScope { Always, WhileUsing, Once, Deny }

    private val SCOPE_ALWAYS = Regex("始终|总是|一直|一律|all\\s*the\\s*time|always", RegexOption.IGNORE_CASE)
    private val SCOPE_WHILE = Regex("使用期间|使用期|使用时|使用中|使用该应用|使用此应用|使用应用|使用app|使用時|while\\s*using|foreground", RegexOption.IGNORE_CASE)
    private val SCOPE_ONCE = Regex("本次|此一次|这一次|這一次|一次|once|this\\s*time|one_time", RegexOption.IGNORE_CASE)

    /** 按按钮的字和 resource-id 认档位:拒绝类先认;认不出(只写「允许」)按「始终允许」记,系统对这种框给的就是长期授权。 */
    fun scopeOf(name: String?, resourceId: String?): GrantScope? {
        val text = norm(name.orEmpty()); val id = resourceId?.substringAfterLast('/').orEmpty()
        if (DENY_WORDS.containsMatchIn(text) || id in DENY_IDS) return GrantScope.Deny
        if (text.isEmpty() && id.isEmpty()) return null
        val both = "$text $id"
        return when {
            SCOPE_ONCE.containsMatchIn(both) -> GrantScope.Once
            SCOPE_WHILE.containsMatchIn(both) -> GrantScope.WhileUsing
            SCOPE_ALWAYS.containsMatchIn(both) -> GrantScope.Always
            isAllow(name, resourceId) || looseAllow(name) -> GrantScope.Always
            else -> null
        }
    }

    // ---------- 权限框 ----------

    /** 允许类按钮的 resource-id 尾段(AOSP / 谷歌 / MIUI·HyperOS / ColorOS / OriginOS / MagicOS / Flyme 的授权框)。 */
    val ALLOW_IDS = listOf(
        "permission_allow_button", "permission_allow_foreground_only_button", "permission_allow_one_time_button",
        "permission_allow_always_button", "permission_allow_all_button", "permission_allow_selected_button",
        "permission_allow_all_photos_button", "permission_allow_limited_button",
        // MIUI / HyperOS(com.lbe.security.miui)
        "permission_allow_once", "permission_allow_foreground", "permission_allow",
        // ColorOS(com.oplus.securitypermission / com.coloros.securitypermission)
        "permission_allow_button_while_use", "button_allow_while_using", "btn_allow",
        // OriginOS(vivo)
        "vivo_permission_allow", "permission_grant_button",
        // MagicOS(荣耀)、EMUI
        "hw_permission_allow", "button_always_allow", "button_allow_once",
        // Flyme
        "mz_permission_allow", "flyme_permission_allow",
    )
    /** 拒绝类按钮的 resource-id 尾段:不拦。 */
    val DENY_IDS = listOf("permission_deny_button", "permission_deny_and_dont_ask_again_button", "permission_no_upgrade_button",
        "permission_deny", "btn_deny", "button_deny", "permission_dont_allow")
    /** 允许类按钮的文案(去空白后整句相等;简繁、英文)。 */
    val ALLOW_WORDS = listOf(
        "允许", "始终允许", "总是允许", "一直允许", "使用时允许", "仅使用期间允许", "仅在使用期间允许", "仅在使用中允许", "使用期间允许",
        "仅在使用该应用时允许", "仅在使用此应用时允许", "使用应用时允许", "使用app时允许", "仅本次允许", "仅此一次", "本次允许", "仅本次使用时允许",
        "允许本次使用", "本次使用允许", "仅本次使用允许", "仅限这一次", "这一次允许", "允许全部", "允许访问全部", "允许所有", "允许访问所有照片", "允许访问", "确定允许",
        "同意", "授权", "去授权", "允許", "使用時允許", "僅限這一次", "一律允許",
        "allow", "allowonce", "onlythistime", "whileusingtheapp", "allowonlywhileusingtheapp", "allowallthetime", "allowall", "allowlimitedaccess",
    )
    /** 拒绝类文案:含这些字的按钮一律不算允许(「不允许」「拒绝且不再询问」)。 */
    private val DENY_WORDS = Regex("不允许|不允許|拒绝|拒絕|禁止|不同意|取消|以后再说|暂不|don'?t|deny|reject|cancel|notnow", RegexOption.IGNORE_CASE)
    /** 授权框里常见的问句:厂商安全中心不在 [PermissionDialogs.PACKAGES] 时,系统窗口里有它才当授权框。 */
    private val PROMPT = Regex("要允许|是否允许|允许.{1,24}(访问|使用|获取|读取|发送|拨打|录制|拍摄)|申请.{0,8}权限|获取.{0,8}权限|Allow .{1,40} to ", RegexOption.IGNORE_CASE)

    /** 这一下落在系统授权框的允许类按钮上;不是为 null。[target] 是落点的元素。 */
    fun permission(screen: ScreenSnapshot?, target: UiElement?): Hit? {
        val s = screen ?: return null
        val t = target ?: return null
        val request = if (isPermissionDialog(s) || isPermissionSettings(s)) null else request(s) ?: return null
        // 0.6.16 B7(V2046A 淘宝):系统权限设置页上点的常是整行容器(名字为空),按落点里的「允许」类文字认
        if (!isAllow(t.name, t.resourceId) && !looseAllow(t.name) && !allowInside(s, t)) return null
        val texts = listOfNotNull(request?.line) + s.windows.map { it.title } + s.elements.map { it.name }
        val kind = PermissionDialogs.kindOf(texts)
        val key = kind?.key ?: PermissionDialogs.ANY
        val pressed = if (isAllow(t.name, t.resourceId) || looseAllow(t.name)) t else s.elements.firstOrNull { e -> e !== t &&
            e.centerWithin(t.bounds) && isAllow(e.name, e.resourceId) }
        return Hit(Kind.Permission, "permission:$key", key, app = request?.who ?: requester(s), scope = scopeOf(pressed?.name, pressed?.resourceId),
            dialog = request?.system ?: isRuntimeDialog(s), explicitAlways = explicitAlways(pressed?.name, pressed?.resourceId))
    }

    /**
     * 别处画的授权请求框(0.7.3.7 S6,R4-05):不是权限控制器的框,但整屏看就是「谁要一项权限 / 系统能力 + 允许、拒绝两个键」。
     * - 系统设置一类的包(或系统窗口)里某个 App 要开、关蓝牙、WLAN、NFC、定位(荣耀「荣耀运动健康想要开启蓝牙。」):
     *   当系统授权框,[system] 为真,智能授权按发起的 App 的场景判;
     * - 网页要权限(UC「https://m.weather.com.cn/需要获取您的地理位置」):请求方是网站,[system] 为假,按安全中心照常先问。
     * App 自己画的「为了…需要获取你的位置」引导框不在这里(请求句里既没有网址、也不在系统包里),照旧。
     * [line] 是请求那一句,[who] 是请求方(App 名或网站)。
     */
    data class Request(val line: String, val who: String?, val system: Boolean)

    fun request(s: ScreenSnapshot): Request? {
        if (s.elements.none { isAllow(it.name, it.resourceId) || looseAllow(it.name) } || s.elements.none { isDeny(it.name, it.resourceId) }) return null
        val pkg = s.packageName ?: s.unreadableApp
        val system = SettingToggle.isSettings(pkg) || pkg in QS_PACKAGES ||
            s.windows.any { it.type == "system" || PermissionDialogs.isDialogPackage(it.packageName) }
        for (raw in s.windows.mapNotNull { it.title } + s.elements.map { it.name }) {
            val line = raw.filterNot { it.isWhitespace() }
            if (line.length > REQUEST_MAX) continue
            val m = REQUEST.find(line) ?: continue
            val what = line.substring(m.range.last + 1)
            if (PermissionDialogs.kindOf(listOf(what)) == null && toggleKey(what) == null) continue
            val site = WEB_ORIGIN.find(line.substring(0, m.range.first))?.groupValues?.get(1)
            if (site != null) return Request(raw.trim(), site, system = false)
            if (system) return Request(raw.trim(), line.substring(0, m.range.first).trim().takeIf { it.length in 1..30 }, system = true)
        }
        return null
    }
    /** 请求句:谁「想要 / 请求 / 需要 / 申请」开、关、获取、使用什么。 */
    private val REQUEST = Regex("(?:想要|想|请求|需要|申请|要求)(?:开启|打开|关闭|启用|停用|获取|使用|访问|读取|知道)(?:您的|你的|您|你)?", RegexOption.IGNORE_CASE)
    private val WEB_ORIGIN = Regex("(?:https?://)?((?:[a-z0-9-]+\\.)+[a-z]{2,})(?:[:/][^\\s]*)?$", RegexOption.IGNORE_CASE)
    private const val REQUEST_MAX = 120

    /**
     * 这一屏是 App 发起的运行时授权框本身(不是同一个权限控制器包里的权限设置页):在授权框的包或系统窗口里,
     * 且有授权框的按钮 id 或「要允许…吗」一类问句。设置页的单选项(allow_radio_button 一类)和标题不算。
     */
    fun isRuntimeDialog(s: ScreenSnapshot): Boolean {
        if (!isPermissionDialog(s)) return false
        val ids = s.elements.mapNotNull { it.resourceId } + s.windows.flatMap { w -> w.nodes.flatMap(::ids) }
        if (ids.any { id -> (ALLOW_IDS + DENY_IDS).any { id.substringAfterLast('/') == it } }) return true
        if (s.elements.any { PROMPT.containsMatchIn(it.name) } || s.windows.any { w -> w.title?.let(PROMPT::containsMatchIn) == true }) return true
        return !isPermissionSettings(s) && s.elements.any { isExplicitScopeAllow(it.name, it.resourceId) } && s.elements.any { isDeny(it.name, it.resourceId) }
    }

    /** 按钮明写了「始终 / 一直 / all the time」:拒绝类、本次、使用期间都不算。 */
    fun explicitAlways(name: String?, resourceId: String?): Boolean {
        if (scopeOf(name, resourceId) != GrantScope.Always) return false
        val both = norm(name.orEmpty()) + " " + resourceId?.substringAfterLast('/').orEmpty()
        return SCOPE_ALWAYS.containsMatchIn(both)
    }

    /** 这一屏是系统授权框:权限控制器 / 安全中心的包,系统窗口里有授权框的按钮 id 或问句,或明写档位的系统授权按钮组(GD-9)。 */
    fun isPermissionDialog(s: ScreenSnapshot): Boolean {
        val pkg = s.packageName ?: s.unreadableApp
        if (PermissionDialogs.isDialogPackage(pkg)) return true
        val ids = s.elements.mapNotNull { it.resourceId } + s.windows.flatMap { w -> w.nodes.flatMap(::ids) }
        if (ids.any { id -> (ALLOW_IDS + DENY_IDS).any { id.substringAfterLast('/') == it } && id.contains("permission", true) }) return true
        val system = s.windows.any { it.type == "system" || PermissionDialogs.isDialogPackage(it.packageName) }
        if (system && s.elements.any { PROMPT.containsMatchIn(it.name) } && s.elements.any { isAllow(it.name, it.resourceId) }) return true
        // GD-9: 厂商系统授权框有时被无障碍上报为 application 窗口或未列包名,按钮上明确带档位(仅在使用中允许/仅本次允许/始终允许)且配拒绝键和权限语境时照样认出
        if (!isPermissionSettings(s) && s.elements.any { isExplicitScopeAllow(it.name, it.resourceId) } && s.elements.any { isDeny(it.name, it.resourceId) }) {
            val texts = s.windows.map { it.title } + s.elements.map { it.name }
            if (s.elements.any { PROMPT.containsMatchIn(it.name) } || s.windows.any { w -> w.title?.let(PROMPT::containsMatchIn) == true } ||
                PermissionDialogs.kindOf(texts) != null) return true
        }
        return false
    }

    /** 明写系统权限档位的允许按钮(仅在使用中允许/仅本次允许/始终允许等):不会出现在普通 App 的隐私/登录弹窗上。 */
    private fun isExplicitScopeAllow(name: String?, resourceId: String?): Boolean {
        if (!isAllow(name, resourceId)) return false
        val both = norm(name.orEmpty()) + " " + resourceId?.substringAfterLast('/').orEmpty()
        return SCOPE_WHILE.containsMatchIn(both) || SCOPE_ONCE.containsMatchIn(both) || SCOPE_ALWAYS.containsMatchIn(both)
    }

    private fun isDeny(name: String?, resourceId: String?): Boolean {
        val id = resourceId?.substringAfterLast('/')
        if (id != null && id in DENY_IDS) return true
        val text = norm(name.orEmpty())
        return text.isNotEmpty() && text.length <= LOOSE_ALLOW_MAX && DENY_WORDS.containsMatchIn(text)
    }

    private fun ids(n: UiTreeNode): List<String> = listOfNotNull(n.resourceId) + n.children.flatMap(::ids)

    /**
     * 系统设置里某个 App 的权限页(「电话权限 · 手机淘宝 · 允许 / 每次询问 / 禁止」):包是系统设置一类,
     * 屏上有「…权限」标题或带 permission 的 resource-id。在这里点「允许」就是替 App 授权,和授权框一样先问用户(子任务一律不做)。
     */
    fun isPermissionSettings(s: ScreenSnapshot): Boolean {
        if (!SettingToggle.isSettings(s.packageName ?: s.unreadableApp)) return false
        val texts = s.windows.map { it.title } + s.elements.map { it.name }
        return texts.any { !it.isNullOrBlank() && SETTINGS_TITLE.containsMatchIn(it) } ||
            s.elements.any { it.resourceId?.contains("permission", true) == true }
    }
    private val SETTINGS_TITLE = Regex("权限$|^权限|应用权限|權限|(?i)permissions?$")

    /** 落点范围里有一个「允许」类的字(落点是整行时):中心点(千分位,G7)在落点矩形里。 */
    private fun allowInside(s: ScreenSnapshot, t: UiElement): Boolean {
        if (t.bounds.size != 4) return false
        return s.elements.any { e -> e !== t && e.centerWithin(t.bounds) && isAllow(e.name, e.resourceId) }
    }

    /**
     * 已确认是授权框 / 权限设置页时的兜底:按钮上的短句里有「允许 / allow」、又不带拒绝字样就算允许类
     * (各家改词改得多,0.6.17.1 AOSP 的「本次使用允许」就不在表里)。问句(「允许“高德地图”获取位置信息？」)太长不算。
     */
    private fun looseAllow(name: String?): Boolean {
        val text = norm(name.orEmpty())
        if (text.isEmpty() || text.length > LOOSE_ALLOW_MAX || DENY_WORDS.containsMatchIn(text)) return false
        return LOOSE_ALLOW.containsMatchIn(text)
    }
    private val LOOSE_ALLOW = Regex("允许|允許|allow|授权|授權", RegexOption.IGNORE_CASE)
    private const val LOOSE_ALLOW_MAX = 12

    /** 按钮是允许类:resource-id 在 [ALLOW_IDS] 里,或文案在 [ALLOW_WORDS] 里;带拒绝字样的一律不算。 */
    fun isAllow(name: String?, resourceId: String?): Boolean {
        val text = norm(name.orEmpty())
        if (DENY_WORDS.containsMatchIn(text)) return false
        val id = resourceId?.substringAfterLast('/')
        if (id != null && id in DENY_IDS) return false
        if (id != null && id in ALLOW_IDS) return true
        return text.isNotEmpty() && ALLOW_WORDS.any { norm(it) == text }
    }

    /**
     * 授权框上一下认不出点的是哪个按钮(按授权先问 / 交还):按这一屏认权限种类。
     * [texts] 是树里没有的屏上文字(树读不到的授权框只有 OCR,0.6.18 N1 rfy98a),一并用来认种类和替谁授权。
     */
    fun dialogHit(s: ScreenSnapshot, texts: List<String> = emptyList(), pressed: String? = null): Hit {
        val all = s.windows.map { it.title } + s.elements.map { it.name } + texts
        val key = PermissionDialogs.kindOf(all)?.key ?: PermissionDialogs.ANY
        val app = requester(s) ?: requester(all.filterNotNull())
        // 0.7.2.2 荣耀回归 P1-2:树读不到的授权框(只有窗口标题和 OCR)上,落点处的字认得出是「本次 / 使用期间」允许那一档,
        // 且这一屏确是系统运行时授权框(权限控制器的包或系统窗口 + 授权问句):记下档位和 dialog,智能授权才能按场景判;
        // 落点认不出、写着「始终」、只写「允许」的,照旧不给档位(先问)
        val scope = pressed?.takeIf { isAllow(it, null) || looseAllow(it) }?.let { scopeOf(it, null) }
            ?.takeIf { it == GrantScope.WhileUsing || it == GrantScope.Once }
        val blindDialog = scope != null && blindRuntimeDialog(s, texts)
        return Hit(Kind.Permission, "permission:$key", key, app = app,
            scope = if (blindDialog) scope else null, dialog = blindDialog)
    }

    /**
     * 树读不到时这一屏是系统运行时授权框:前台(或某个窗口)属于权限控制器一类的包,且窗口标题或屏上文字里有授权问句
     * (「是否允许“百度地图”获取此设备的位置信息?」)。设置里的权限页没有这种问句,不算。
     */
    fun blindRuntimeDialog(s: ScreenSnapshot, texts: List<String> = emptyList()): Boolean {
        if (isRuntimeDialog(s)) return true
        val pkg = s.packageName ?: s.unreadableApp
        val dialogPkg = PermissionDialogs.isDialogPackage(pkg) || s.windows.any { PermissionDialogs.isDialogPackage(it.packageName) }
        if (!dialogPkg || isPermissionSettings(s)) return false
        val said = s.windows.mapNotNull { it.title } + s.elements.map { it.name } + texts
        return said.any { PROMPT.containsMatchIn(it) }
    }

    /**
     * 这一屏是系统授权框:[isPermissionDialog];或某个窗口属于权限控制器一类的包(树读不到时包名可能只在窗口上);
     * 或读不出前台包、树读不到([ocr] 是屏上文字),而窗口标题 / 屏上文字里有授权问句、又有允许类按钮的字。
     */
    fun isSystemPermissionScreen(s: ScreenSnapshot, ocr: List<String> = emptyList()): Boolean {
        if (isPermissionDialog(s) || s.windows.any { PermissionDialogs.isDialogPackage(it.packageName) }) return true
        if (s.packageName != null || s.elements.any { it.name.isNotBlank() }) return false
        val texts = s.windows.mapNotNull { it.title } + ocr
        return texts.any { PROMPT.containsMatchIn(it) } && ocr.any { isAllow(it, null) }
    }

    /** 树读不到落点时,按旁证(视觉模型看到的字、模型说的目标、落点处的 OCR 文字)认按钮。 */
    enum class Blind { Allow, Deny, Unknown }

    /**
     * 授权框上认不出落点元素时按文字认:任何一条旁证含「允许 / allow / 授权」而不带拒绝字样就是允许类;
     * 没有允许类、至少一条是拒绝类(不允许、拒绝)才算拒绝;别的都认不出(照授权先问)。0.6.18 N1 rfy98a。
     */
    fun blind(evidence: List<String?>): Blind {
        val texts = evidence.mapNotNull { it?.let(::norm)?.takeIf(String::isNotEmpty) }
        if (texts.any { !DENY_WORDS.containsMatchIn(it) && LOOSE_ALLOW.containsMatchIn(it) }) return Blind.Allow
        if (texts.any { DENY_WORDS.containsMatchIn(it) }) return Blind.Deny
        return Blind.Unknown
    }

    /** 落点([x],[y],0–999 网格)处的 OCR 行:框放宽一点(按钮比字大)后含落点的里离中心最近的;没有为 null。 */
    fun ocrAt(lines: List<VisibleTextLine>, x: Int, y: Int): VisibleTextLine? = lines
        .filter { it.bounds.size == 4 && x in it.bounds[0] - OCR_PAD_X..it.bounds[2] + OCR_PAD_X && y in it.bounds[1] - OCR_PAD_Y..it.bounds[3] + OCR_PAD_Y }
        .minByOrNull { l ->
            val cx = (l.bounds[0] + l.bounds[2]) / 2 - x; val cy = (l.bounds[1] + l.bounds[3]) / 2 - y
            cx.toLong() * cx + cy.toLong() * cy * 4
        }
    /** 按钮比字宽高多出的边(0–999 网格):AOSP 授权框按钮约高 60、字高 20。 */
    private const val OCR_PAD_X = 40
    private const val OCR_PAD_Y = 25

    /** [e](另一次读屏里的元素)的中心此刻在 [s] 上落在哪个元素:可点的里最小的,没有可点的取最小的;不在任何元素里为 null。 */
    fun at(s: ScreenSnapshot, e: UiElement): UiElement? {
        if (e.bounds.size != 4) return null
        val x = (e.bounds[0] + e.bounds[2]) / 2; val y = (e.bounds[1] + e.bounds[3]) / 2
        val under = s.elements.filter { it.bounds.size == 4 && x in it.bounds[0]..it.bounds[2] && y in it.bounds[1]..it.bounds[3] }
        fun area(u: UiElement) = (u.bounds[2] - u.bounds[0]).toLong() * (u.bounds[3] - u.bounds[1])
        return under.filter { it.clickable }.minByOrNull(::area) ?: under.minByOrNull(::area)
    }

    /** 授权框问的是哪个 App:「要允许“百度地图”访问…」里引号中的名字;读不出为 null。 */
    private fun requester(s: ScreenSnapshot): String? = requester(s.elements.map { it.name })
    private fun requester(texts: List<String>): String? = texts.firstNotNullOfOrNull { t ->
        QUOTED.find(t)?.groupValues?.get(1)?.trim()?.takeIf { it.length in 1..30 }
    }
    private val QUOTED = Regex("[“\"「『]([^”\"」』]{1,30})[”\"」』]")

    // ---------- 系统开关 ----------

    /** 快捷设置面板、系统界面所在的包(各家)。 */
    val QS_PACKAGES = setOf("com.android.systemui", "com.miui.systemui", "com.oplus.systemui", "com.coloros.systemui", "com.vivo.systemui",
        "com.hihonor.systemui", "com.huawei.systemui", "com.flyme.systemui", "com.meizu.systemui")

    /** 开关名 → 类别键:按表认,认不出就用开关本身的名字。每行是同一个开关在各家的叫法。 */
    val TOGGLES: List<Pair<String, List<String>>> = listOf(
        "location" to listOf("定位", "位置信息", "位置服务", "使用位置信息", "location", "gps"),
        "bluetooth" to listOf("蓝牙", "藍牙", "bluetooth"),
        "wifi" to listOf("wlan", "wi-fi", "wifi", "无线局域网", "無線區域網路"),
        "nfc" to listOf("nfc", "碰一碰"),
        "airplane" to listOf("飞行模式", "飛航模式", "airplane", "aeroplane"),
        "mobile_data" to listOf("移动数据", "蜂窝数据", "数据流量", "mobile data", "cellular"),
        "hotspot" to listOf("热点", "个人热点", "便携式热点", "hotspot"),
        "notifications" to listOf("通知", "允许通知", "notification"),
        "accessibility" to listOf("无障碍", "無障礙", "accessibility"),
        "overlay" to listOf("悬浮窗", "显示在其他应用的上层", "在其他应用上层显示", "显示悬浮窗", "display over other apps", "appear on top"),
        "default_app" to listOf("默认应用", "默认打开", "设为默认", "default app"),
        "install_unknown" to listOf("安装未知应用", "安装外部来源应用", "允许来自此来源", "install unknown apps"),
        "battery" to listOf("自启动", "后台运行", "电池优化", "省电", "关联启动", "battery"),
        "developer" to listOf("开发者选项", "usb调试", "无线调试", "developer options", "usb debugging", "wireless debugging"),
        "permission" to listOf("仅在使用中允许", "始终允许", "每次询问", "不允许", "仅限这一次"),
    )

    /** 开关名所属的类别键;认不出为 null。 */
    fun toggleKey(label: String): String? {
        val t = norm(label)
        return TOGGLES.firstOrNull { (_, words) -> words.any { norm(it) in t } }?.first
    }

    /** 这一下拨的是系统设置 / 快捷设置面板里的开关;不是为 null。 */
    fun toggle(screen: ScreenSnapshot?, target: UiElement?): Hit? {
        val s = screen ?: return null
        val t = target ?: return null
        val hit = SettingToggle.find(s, t) ?: quickTile(s, t) ?: return null
        val label = hit.label.lineSequence().first().trim()
        return Hit(Kind.Toggle, "toggle:" + (toggleKey(label) ?: "label:" + norm(label).take(24)), label, app = hit.packageName)
    }

    /** 快捷设置面板里的磁贴:在系统界面的包里、能勾选的(开关、复选),或名字在开关表里的可点控件。 */
    private fun quickTile(s: ScreenSnapshot, t: UiElement): SettingToggle.Hit? {
        val pkg = s.packageName ?: return null
        if (pkg !in QS_PACKAGES) return null
        val label = t.name.trim().takeIf { it.isNotEmpty() } ?: return null
        val checkable = listOf("switch", "toggle", "checkbox").any { it in t.role.lowercase() }
        if (!checkable && toggleKey(label) == null) return null
        return SettingToggle.Hit(label.take(40), ai.xianhuang.agent.core.uistate.UiStates.CHECKED in t.states, pkg)
    }

    // ---------- shell ----------

    private val SETTINGS_PUT = Regex("""\bsettings\s+put\s+(?:--user\s+\S+\s+)?(global|secure|system)\s+(\S+)""")
    private val SVC = Regex("""\bsvc\s+(wifi|bluetooth|data|nfc|power)\s+(enable|disable)""")
    private val CMD_TOGGLE = Regex("""\bcmd\s+(wifi\s+set-wifi-enabled|bluetooth_manager\s+(?:enable|disable)|location\s+set-location-enabled|connectivity\s+airplane-mode\s+(?:enable|disable)|nfc\s+(?:enable|disable|set)\S*)""")
    private val ROLE = Regex("""\b(cmd\s+role\s+add-role-holder|pm\s+set-home-activity|cmd\s+package\s+set-home-activity)""")
    private val NOTIFY = Regex("""\bcmd\s+notification\s+(allow_listener|allow_assistant|allow_dnd)""")
    private val AIRPLANE = Regex("""AIRPLANE_MODE""")
    /** settings 键 → 开关类别。 */
    private val SETTING_KEYS = listOf(
        "location" to Regex("location_mode|location_providers_allowed"), "bluetooth" to Regex("bluetooth_on"),
        "wifi" to Regex("wifi_on"), "airplane" to Regex("airplane_mode_on"), "mobile_data" to Regex("mobile_data"),
        "nfc" to Regex("nfc"), "accessibility" to Regex("enabled_accessibility_services|accessibility_enabled"),
        "notifications" to Regex("enabled_notification_listeners|notification"), "overlay" to Regex("overlay"),
        "developer" to Regex("adb_enabled|adb_wifi_enabled|development_settings_enabled"), "default_app" to Regex("default_|sms_default|dialer_default"),
    )

    /**
     * 系统命令在改系统开关或授权限:`settings put`、`svc …`、`cmd wifi/bluetooth_manager/location/role …`、`pm grant`、
     * `appops set … allow`。撤销权限(`pm revoke`、`appops … ignore/deny`)不算授权,但仍是改开关,照样按开关问。
     * 只读的(`settings get`、`dumpsys`,以及不带 enable/disable 的 `cmd connectivity airplane-mode`:只报现在开没开)不拦。不是为 null。
     */
    fun shell(command: String): Hit? {
        val c = command.replace(Regex("\\s+"), " ")
        // 一条命令里既动 App 又改开关时先认动 App 的:开关可能记过以后都允许,不能把清数据一起带过去
        appRemoval(c)?.let { return it }
        grants(c).firstOrNull()?.let { (pkg, perm) ->
            val key = PermissionDialogs.kindOf(listOf(perm))?.key ?: PermissionDialogs.ANY
            return Hit(Kind.Permission, "permission:$key", key, app = pkg)
        }
        SETTINGS_PUT.find(c)?.let { m ->
            val name = m.groupValues[2]
            val key = SETTING_KEYS.firstOrNull { it.second.containsMatchIn(name) }?.first ?: "label:${m.groupValues[1]}.$name".take(40)
            return Hit(Kind.Toggle, "toggle:$key", name)
        }
        SVC.find(c)?.let { m ->
            val key = when (m.groupValues[1]) { "data" -> "mobile_data"; "power" -> "battery"; else -> m.groupValues[1] }
            return Hit(Kind.Toggle, "toggle:$key", "svc ${m.groupValues[1]}")
        }
        CMD_TOGGLE.find(c)?.let { m ->
            val w = m.groupValues[1]
            val key = when {
                w.startsWith("wifi") -> "wifi"; w.startsWith("bluetooth") -> "bluetooth"; w.startsWith("location") -> "location"
                w.startsWith("connectivity") -> "airplane"; else -> "nfc"
            }
            return Hit(Kind.Toggle, "toggle:$key", w.trim())
        }
        if (AIRPLANE.containsMatchIn(c) && Regex("\\bam\\s+broadcast").containsMatchIn(c)) return Hit(Kind.Toggle, "toggle:airplane", "AIRPLANE_MODE")
        if (ROLE.containsMatchIn(c)) return Hit(Kind.Toggle, "toggle:default_app", "default app")
        if (NOTIFY.containsMatchIn(c)) return Hit(Kind.Toggle, "toggle:notifications", "notification access")
        return null
    }

    /**
     * 卸载、清数据、停用 App 的命令:`pm …` 或 `cmd package …`,后面可带 `-k`、`--user N`,再是包名(停用可以只停一个组件,`包名/组件`)。
     * 第 1 组是做什么,第 2 组是包名,读不出为空。`pm enable`、`unhide`、`unsuspend` 是恢复,不算。
     */
    private val APP_REMOVAL = Regex("""\b(?:pm|cmd\s+package)\s+(uninstall-system-updates|uninstall|clear|disable-until-used|disable-user|disable|hide|suspend)(?![\w-])(?:\s+(?:--user\s+\S+|--versionCode\s+\S+|-\S+))*(?:\s+([A-Za-z][\w.]*(?:/[\w.$]+)?))?""")

    /** 命令里有几段就都列在 [Hit.items] 的那一条里:一次同意管的是整条命令,不能只让用户看见第一段。 */
    private fun appRemoval(c: String): Hit? {
        val all = APP_REMOVAL.findAll(c).toList()
        val m = all.firstOrNull() ?: return null
        val prefix = when {
            m.groupValues[1].startsWith("uninstall") -> UNINSTALL_APP
            m.groupValues[1] == "clear" -> CLEAR_APP
            else -> DISABLE_APP
        }
        val pkg = m.groupValues[2].substringBefore('/').takeIf { it.isNotEmpty() }
        return Hit(Kind.UninstallApp, prefix + pkg.orEmpty(), pkg ?: m.value.trim(), app = pkg, items = listOf(all.joinToString("; ") { it.value.trim() }))
    }

    private val GRANT = Regex("""\b(?:pm|cmd\s+package)\s+grant\s+(?:--user\s+\S+\s+)?([A-Za-z][\w.]*)\s+([A-Za-z][\w.]*)""")
    private val APPOP_ALLOW = Regex("""\bappops\s+set\s+(?:--user\s+\S+\s+)?([A-Za-z][\w.]*)\s+([A-Za-z_]+)\s+(allow|foreground)\b""")

    /** 命令里授权限的那几段:(包名, 权限名或 appops 操作名)。 */
    fun grants(command: String): List<Pair<String, String>> =
        GRANT.findAll(command).map { it.groupValues[1] to it.groupValues[2] }.toList() +
            APPOP_ALLOW.findAll(command).map { it.groupValues[1] to it.groupValues[2] }.toList()

    // ---------- 删提醒 ----------

    /** 删提醒、闹钟、安排的调用(schedule_task delete、plan_add delete、order_followup cancel/off);不是为 null。条目由调用方补。 */
    fun deletion(verb: Verb?, args: JsonObject): Hit? {
        val op = (args["op"] as? JsonPrimitive)?.contentOrNull
        val deletes = when (verb) {
            Verb.ScheduleTask, Verb.PlanAdd -> op == "delete"
            Verb.DeliveryFollowup -> op == "cancel" || op == "off"
            else -> false
        }
        return if (deletes) Hit(Kind.DeleteReminder, DELETE_REMINDER, DELETE_REMINDER) else null
    }

    const val DELETE_REMINDER = "delete_reminder"

    // ---------- 进入结算(已取消,ADR 0039) ----------

    /**
     * 旧类别:0.6.15–0.6.16.1 里「进入结算」先问,用户选「以后都直接进入付款页」时记下的类别(ADR 0032)。
     * 0.6.16.2 起进入结算、提交订单都不再问(付款边界只在收银台,见 [PurchaseDispatchBoundary]),这条记录不再起作用;
     * 留着名字只为设置页能认出、显示和撤销已经存下(含云同步来)的旧记录。
     */
    const val CHECKOUT = "checkout_entry"

    // ---------- 卡片上的回答 ----------

    /**
     * 卡片交回的字 → 选择:只认三个按钮的原字。用户自己打的字不由词表下结论(0.7.2.12 c-money,拍板第 5 项:
     * 「不用问了，直接付」曾被开头的「不」判成拒绝),交模型判断(见 [ai.xianhuang.agent.core.agent.CardReplyJudge]);这里返回 null。
     */
    fun choice(answer: String?, once: String, always: String, deny: String): AskFirstChoice? {
        val a = answer?.trim().orEmpty()
        return when {
            a.isEmpty() -> null
            a == once -> AskFirstChoice.Once
            a == always -> AskFirstChoice.Always
            a == deny -> AskFirstChoice.Deny
            else -> null
        }
    }

    private fun norm(s: String) = s.filterNot { it.isWhitespace() || it in "“”\"'「」()（）:：。.!！" }.lowercase()
}

/**
 * 用户在先问卡上的选择:允许这一次、以后都允许这一类、不允许。
 * [Expired](0.7.1):卡片开着「确认卡超时按取消」时到时没人选,按取消处理(这一步不做,这一类本任务不再问)。
 */
enum class AskFirstChoice { Once, Always, Deny, Expired }

/** 「以后都允许」的记录(App 持久化并云同步):按 [AskFirst.Hit.category] 查和记。 */
interface AskFirstGrants {
    fun granted(category: String): Boolean
    fun grant(category: String)
    /**
     * 「允许晃儿智能授权」总开关(0.7.2.2,安全中心 › 应用权限,默认开):开着时系统授权框按 App 场景只放行最小必要的权限
     * ([SmartGrant]);关着时先问卡上多一项「允许晃儿智能授权」,选了把它重新打开。默认 false(评测、旧入口照旧每次问)。
     */
    fun smartGrant(): Boolean = false
    fun setSmartGrant(on: Boolean) {}
    /**
     * 晃儿在系统授权框上替某个应用点了哪一档(0.7.1.2「应用权限」页):[app] 是读出的应用名或包,[permission] 是权限种类,
     * [scope] 是始终 / 使用期间 / 本次 / 拒绝,[byHuanger] 是这一下晃儿凭什么点的(允许一次 / 以后都允许 / 解除限制)。默认不记。
     */
    fun recordSystemGrant(app: String?, permission: String, scope: AskFirst.GrantScope, byHuanger: String) {}

    companion object {
        /** 什么都没记(评测、旧入口):每次都问。 */
        val NONE = object : AskFirstGrants {
            override fun granted(category: String) = false
            override fun grant(category: String) {}
        }
    }
}

/** 问用户:弹卡片,返回选择;没人回答、问不到人为 null。 */
fun interface AskFirstConfirm {
    suspend fun ask(hit: AskFirst.Hit): AskFirstChoice?
}

/** 卡片上的字(界面语言,由 App 给):标题、说明、三个选项。 */
interface AskFirstPrompt {
    fun title(hit: AskFirst.Hit): String
    fun detail(hit: AskFirst.Hit): String
    val once: String
    fun always(hit: AskFirst.Hit): String
    val deny: String
    /** 付款卡(0.7.2.0)的两个按钮:「确认付款」「不付了」。 */
    val payConfirm: String get() = once
    val payDeny: String get() = deny
    /**
     * 单个任务询问(ADR 0063)那张卡的两个按钮:「同意」「不同意」。同意管到任务结束,所以不用「允许这一次」的字;
     * 也不和确认卡的「本次任务内都允许」同字(那是另一份记录,见 [AppTaskConsent])。App 里的实现各给一句自己的字;
     * 这里的默认值只给没有单独文案的实现(测试里的假卡片)用。
     */
    val appAgree: String get() = once
    val appDecline: String get() = deny
    /** 应用访问里中间档的档名(「单个任务询问」,界面语言);给模型的反馈原样带上(见 [AppStepWords])。 */
    val appTier: String get() = AppStepWords.DEFAULT.tier
}

/**
 * 应用访问中间档(ADR 0063)在界面上的叫法(界面语言,由 App 给):档名,和询问卡上的两个选项。
 * 只用来填给模型的反馈(`ask_first_*.app_step`):模型跟用户说到这一档、这张卡时有界面上的原话可照,不用自己转述英文说明。
 * 0.7.3.4 真机(mi-R2-26 / 28 / 35):反馈里只有英文「asked once per task」,模型说成了「每次操作前都问」,
 * 还让用户去点卡上并没有的「允许 / 确认」。
 */
data class AppStepWords(val tier: String, val agree: String, val decline: String) {
    companion object {
        /**
         * 没有界面文案的入口(评测、MCP、测试)用简体中文界面的原话(界面语言认不出时也是默认简体中文);
         * 和 app 的 values-zh 一字不差,由 AppAccessTierCopyTest 守着。
         */
        val DEFAULT = AppStepWords("单个任务询问", "同意，这个任务里可以操作", "不同意，这个任务里别操作")

        fun of(prompt: AskFirstPrompt): AppStepWords = AppStepWords(prompt.appTier, prompt.appAgree, prompt.appDecline)
    }
}
