package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 被拒后换路(F5 B1,0.7.2.12):用户在卡上不允许、或付款保护开关关着拦下的那一类改动,本任务里改用深链、shell 再触发也拒。
 *
 * 反馈正文从「Do not try another route」改成事实句「闲晃 refuses the same change by any other route」,这句话由这里兑现:
 * - 按编号、按坐标再点同一个按钮,由先问关卡本身兜住(付款先问认坐标落点,[ActionExecutor] 的 askFirstDenied 按类别记);
 * - 打开链接(phone_open_link、网页 navigate):付款被拒后打开付款 / 收银台链接,开关、权限被拒后打开系统设置页;
 *   登录、数据授权、发验证码被拒后打开同一个 App 的登录页、授权页、验证码页;单个任务询问的 App 不同意后打开它的任何页面;
 * - 系统命令、沙箱命令:付款被拒后 `am start` 拉起页面、`input tap/swipe/keyevent` 注入点按,或命令里带付款链接;
 *   开关、权限被拒后 `am start` 打开系统设置页(`settings put`、`pm grant` 由 [AskFirst.shell] 按同一类别认);
 *   登录、数据授权、发验证码、单个任务询问被拒后,`am start` 拉起同一个 App 的同类页面,或在那一屏(同一个 App、
 *   登录墙 / 授权框 / 验证码按钮还在)上 `input` 注入点按;
 * - 装 App 不允许后(0.7.3.5):打开应用商店 / 安装包链接、`pm install`,或在还有安装按钮的那一屏上 `input` 注入点按。
 *
 * 只记「不允许」和付款保护拦下([record]);没答、超时、问不到人不记(之后同类照常再问)。只读命令(dumpsys、settings get)
 * 不算换路。纯逻辑,不碰屏幕:命令要看的那一屏由调用方给(最近一次读屏,不另外截屏)。
 */
class RefusedRoutes {
    private val refused = LinkedHashMap<String, Pair<String, AskFirst.Hit>>()

    /** 记一次拦下:[code] 是拒绝码,只认 [RECORDED];登录、数据授权、发验证码、单个任务询问只认用户明确拒绝(「不允许」「不同意」)。 */
    fun record(code: String, hit: AskFirst.Hit) {
        if (code !in RECORDED) return
        val k = when (hit.kind) {
            AskFirst.Kind.Payment -> PAY
            AskFirst.Kind.Toggle, AskFirst.Kind.Permission -> SETTINGS
            AskFirst.Kind.Login, AskFirst.Kind.DataGrant, AskFirst.Kind.SendCode, AskFirst.Kind.AppStep ->
                if (code == Refusals.ASK_FIRST_DECLINED) "${hit.kind.name}:${hit.app.orEmpty()}" else return
            // 电话(0.7.2.12 电话选 A):不分 App,不允许后换 tel: 链接、拨号命令都拒
            AskFirst.Kind.Call -> if (code == Refusals.ASK_FIRST_DECLINED) CALL else return
            // 装 App(0.7.3.5):不允许后换商店链接、安装包链接、pm install、在安装按钮那一屏注入点按都拒
            AskFirst.Kind.InstallApp -> if (code == Refusals.ASK_FIRST_DECLINED) INSTALL else return
            else -> return
        }
        refused.putIfAbsent(k, code to hit)
    }

    /** 记着按 App 分的拒绝(登录、数据授权、发验证码、单个任务询问):命令换路要看那一屏时才值得去取。 */
    fun needsScreen(verb: Verb?): Boolean = (verb == Verb.PhoneCommand || verb == Verb.RunCommand) && refused.keys.any { ':' in it || it == CALL || it == INSTALL }

    /**
     * 这一下是不是在换路做本任务里已被拒的改动:是就返回 (拒绝码, 当时的命中),由调用方按原码拒绝;否则 null。
     * [payStillStopped]:付款保护拦下的,开关此刻是否仍关着(用户在安全中心打开后不再拦)。
     * [screen]:系统命令要注入点按时,此刻(最近一次读到)的那一屏;没有为 null(只按命令本身判)。
     */
    fun retry(
        verb: Verb?, args: JsonObject, payStillStopped: (String) -> Boolean = { true }, screen: ScreenSnapshot? = null,
    ): Pair<String, AskFirst.Hit>? {
        fun s(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
        val pay = refused[PAY]?.takeIf { (code, _) -> code == Refusals.ASK_FIRST_DECLINED || payStillStopped(code) }
        val settings = refused[SETTINGS]
        val perApp = refused.filterKeys { ':' in it }.values
        val call = refused[CALL]
        val install = refused[INSTALL]
        when (verb) {
            Verb.OpenLink, Verb.Navigate -> {
                val link = listOfNotNull(s("uri"), s("url")).joinToString(" ")
                if (call != null && (CALL_LINK.containsMatchIn(link) || CALL_ACTION.containsMatchIn(s("action").orEmpty()))) return call
                if (install != null && INSTALL_LINK.containsMatchIn(link)) return install
                if (pay != null && payLink(link)) return pay
                if (settings != null && (s("action") != null || SETTINGS_LINK.containsMatchIn(link))) return settings
                if (link.isNotBlank()) perApp.firstOrNull { (_, hit) -> sameApp(hit.app, link, s("package")) && pageOf(hit.kind, link) }?.let { return it }
            }
            Verb.PhoneCommand, Verb.RunCommand -> {
                val c = s("command")?.replace(Regex("\\s+"), " ") ?: return null
                if (call != null && (CALL_LINK.containsMatchIn(c) || CALL_ACTION.containsMatchIn(c) || INJECT.containsMatchIn(c) && callShown(screen))) return call
                if (install != null && (InstallAsk.INSTALL_CMD.containsMatchIn(c) || INSTALL_LINK.containsMatchIn(c) || INJECT.containsMatchIn(c) && installShown(screen))) return install
                if (pay != null && (payLink(c) || LAUNCH.containsMatchIn(c) || INJECT.containsMatchIn(c))) return pay
                if (settings != null && LAUNCH.containsMatchIn(c) && SETTINGS_LINK.containsMatchIn(c)) return settings
                if (LAUNCH.containsMatchIn(c)) perApp.firstOrNull { (_, hit) -> sameApp(hit.app, c, null) && pageOf(hit.kind, c) }?.let { return it }
                if (INJECT.containsMatchIn(c)) perApp.firstOrNull { (_, hit) -> stillShown(hit, screen) }?.let { return it }
            }
            else -> Unit
        }
        return null
    }

    companion object {
        val RECORDED = setOf(Refusals.ASK_FIRST_DECLINED, Refusals.PAY_SWITCH_ORDER, Refusals.PAY_SWITCH_PAY)
        private const val PAY = "pay"
        private const val SETTINGS = "settings"
        private const val CALL = "call"
        private const val INSTALL = "install"
        /** 应用商店链接、安装包链接。 */
        private val INSTALL_LINK = Regex(
            "(?:^|[\\s'\"=])(?:market|mimarket|appmarket|samsungapps|vivomarket|oppomarket|heytapmarket|hiapp|honormarket|tmast)://|" +
                "play\\.google\\.com/store/apps|app\\.mi\\.com/details|appgallery\\.huawei\\.com|\\.apk(?:[?#'\"\\s]|$)",
            RegexOption.IGNORE_CASE,
        )

        /** [text] 里有应用商店链接或安装包(.apk)链接。 */
        internal fun installLink(text: String): Boolean = INSTALL_LINK.containsMatchIn(text)

        /** 此刻那一屏上有装 App 的按钮(商店、安装器、「安装“X”」框):这时注入点按就是在换路安装。 */
        internal fun installShown(screen: ScreenSnapshot?): Boolean =
            screen?.elements?.any { InstallAsk.hit(it, screen, emptyList(), null, emptyList()) != null } == true
        /** 拨号链接(tel:、wtai 拨号)。 */
        private val CALL_LINK = Regex("(?:^|[\\s'\"=])(?:tel:|wtai://wp/mc;)", RegexOption.IGNORE_CASE)
        /** 拨号 / 拨出的 intent action(含 service call phone 一类直拨命令)。 */
        private val CALL_ACTION = Regex("android\\.intent\\.action\\.(?:CALL|DIAL|CALL_PRIVILEGED|CALL_EMERGENCY)\\b|\\bservice\\s+call\\s+phone\\b|\\btelecom\\s+(?:place-call|call)\\b", RegexOption.IGNORE_CASE)

        /** 此刻那一屏上有拨出键(拨号盘、App 的拨打按钮):这时注入点按就是在换路拨号。 */
        internal fun callShown(screen: ScreenSnapshot?): Boolean =
            screen?.elements?.any { ai.xianhuang.agent.core.gate.IrreversibleDetector.isCall(it.name, it.resourceId) } == true

        /** 付款、收银台链接:微信支付(同 [PurchaseDispatchBoundary.paymentLink])、支付宝、银联、各家收银台路径。 */
        fun payLink(text: String): Boolean {
            if (text.isBlank()) return false
            if (Regex("\\S+").findAll(text).any { PurchaseDispatchBoundary.paymentLink(it.value.trim('"', '\'')) }) return true
            return PAY_LINK.containsMatchIn(text)
        }

        /**
         * 链接、命令指的是 [app] 这个 App:写了包名(`package` 参数或正文里),或链接的 scheme 是包名里的一段
         * (com.taobao.taobao → taobao://)。网页上被拒的([app] 为 null)不分站点。
         */
        internal fun sameApp(app: String?, text: String, packageArg: String?): Boolean {
            if (app.isNullOrBlank()) return true
            if (packageArg == app || text.contains(app)) return true
            val segments = app.lowercase().split('.').filter { it.length >= 3 && it !in GENERIC_SEGMENTS }.toSet()
            return SCHEME.findAll(text).map { it.groupValues[1].lowercase() }.any { it in segments || KNOWN_SCHEMES[it] == app }
        }

        /** 链接、命令打开的是 [kind] 那一类页面;单个任务询问、用户不同意的 App 打开哪一页都算。 */
        internal fun pageOf(kind: AskFirst.Kind, text: String): Boolean = when (kind) {
            AskFirst.Kind.Login -> LOGIN_LINK.containsMatchIn(text)
            AskFirst.Kind.DataGrant -> GRANT_LINK.containsMatchIn(text)
            AskFirst.Kind.SendCode -> CODE_LINK.containsMatchIn(text) || LOGIN_LINK.containsMatchIn(text)
            AskFirst.Kind.AppStep -> true
            else -> false
        }

        /** 被拒的那一屏还在:同一个 App,且登录墙 / 协议、授权框、验证码按钮还在(单个任务询问:还在那个 App 里)。 */
        internal fun stillShown(hit: AskFirst.Hit, screen: ScreenSnapshot?): Boolean {
            val s = screen ?: return false
            if (hit.app != null && s.packageName != hit.app) return false
            val names = s.elements.map { it.name }
            return when (hit.kind) {
                AskFirst.Kind.Login -> LoginAsk.wallShown(s) || LoginAsk.termsShown(s)
                AskFirst.Kind.DataGrant -> DataGrantAsk.asksForData(names)
                AskFirst.Kind.SendCode -> s.elements.any { SendCodeAsk.sendsCode(it.name, phoneShown = true) }
                AskFirst.Kind.AppStep -> hit.app != null
                else -> false
            }
        }

        /** scheme 和包名对不上的常见 App(看不出是同一个的,按包名、参数判)。 */
        private val KNOWN_SCHEMES = mapOf(
            "alipay" to "com.eg.android.AlipayGphone", "alipays" to "com.eg.android.AlipayGphone",
            "snssdk1128" to "com.ss.android.ugc.aweme", "weixin" to "com.tencent.mm", "tbopen" to "com.taobao.taobao",
            "imeituan" to "com.sankuai.meituan", "openapp.jdmobile" to "com.jingdong.app.mall", "eleme" to "me.ele",
        )
        private val GENERIC_SEGMENTS = setOf("com", "cn", "net", "org", "android", "app", "apps", "mobile", "client", "www", "main")
        private val SCHEME = Regex("""(?:^|[\s'"=])([a-zA-Z][a-zA-Z0-9+.-]{2,})://""")
        private val LOGIN_LINK = Regex("log_?in|sign_?in|sign-in|signup|passport|\\bsso\\b|oauth|/auth(?:[/?#]|$)|account/(?:bind|auth)|登录|登入", RegexOption.IGNORE_CASE)
        private val GRANT_LINK = Regex("oauth|authori[sz]e|/auth(?:[/?#]|$)|consent|grant|授权", RegexOption.IGNORE_CASE)
        private val CODE_LINK = Regex("\\bsms|verif|\\botp\\b|captcha|smscode|验证码", RegexOption.IGNORE_CASE)
        private val PAY_LINK = Regex(
            "alipays?://|weixin://(?:wap|dl)/pay|upwrp://|unionpay://|uppay://|" +
                "[/=.](?:cashier|checkout|pay(?:ment)?|gateway\\.do|trade(?:pay)?)(?:[/?&#.=_-]|$)",
            RegexOption.IGNORE_CASE,
        )
        /** 系统设置页:settings action(android.settings.*)、`package:` 详情页。 */
        private val SETTINGS_LINK = Regex("android\\.settings\\.|\\bpackage:[A-Za-z]|com\\.android\\.settings", RegexOption.IGNORE_CASE)
        /** 拉起页面(am start、cmd activity start、monkey)。 */
        private val LAUNCH = Regex("""(?:^|[;&|(\s'"`])(?:\S*/)?(?:am\s+(?:start|start-activity)\b|cmd\s+activity\s+start(?:-activity)?\b|monkey\b)""")
        /** 注入输入(点、滑、按键、原始事件)。 */
        private val INJECT = Regex("""(?:^|[;&|(\s'"`])(?:cmd\s+)?(?:\S*/)?(?:input\s+(?:\S+\s+)*?(?:tap|swipe|draganddrop|motionevent|press|roll|keyevent|keycombination)\b|sendevent\b)""")
    }
}
