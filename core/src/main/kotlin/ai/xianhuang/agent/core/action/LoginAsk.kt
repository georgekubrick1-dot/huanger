package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates

/**
 * 登录先问(0.7.1.2 S23 抖音):登录、一键登录 / 本机号码登录、第三方账号登录、授权登录、勾选或同意用户协议 / 隐私政策,
 * 都是替用户在别人的 App 里用他的身份、他的号码做决定,晃儿先问用户,不自己点。
 * 此前只有提示词里一句「能做的(勾选同意)自己做」和发验证码先问([SendCodeAsk]),执行层没有登录这一道:
 * 模型单步、do_steps 批里、规则流交还后接着点,哪条路都没人拦(S23 cards=act:点「登录」→ 勾协议 → 一键登录,停在拼图)。
 *
 * 认的是落点元素自己的字(树里认不出落点时看模型给的 target / text / seen):
 * - [LOGIN]:「登录」「立即登录」「一键登录」「本机号码一键登录」「同意并登录」「登录/注册」「微信登录」「Sign in」一类;
 *   只换登录方式的入口(「密码登录」「验证码登录」「登录其他账号」「其他方式登录」)不算,它们只换表单,不登录。
 * - [AUTHORIZE]:「授权登录」「确认授权」「同意授权」「允许授权」一类。
 * - 协议:勾选框 / 名字里有「同意、已阅读」又有「协议、政策、条款、隐私」的(还没勾上的才算,取消勾选不算);
 *   以及屏上有「协议 / 隐私政策」时的「同意」「同意并继续」「我同意」「Agree」按钮。
 * 系统授权框(权限)另由 [AskFirst.permission] 判,先于这里。点输入框不算。
 *
 * 类别是 `login:<包名>`:用户在卡上允许后,本任务里这个 App 的登录步骤(协议、一键登录、授权)不再问;不记成以后都允许,
 * 解除限制也放不开。纯判定,单测见 LoginAskTest。
 */
object LoginAsk {
    /** 类别前缀:`login:<包名>`(读不到包名为 `login:`)。 */
    const val CATEGORY = "login:"

    private val LOGIN = Regex(
        "^(?:点击|点此|去|请|立即|马上|快速|快捷|一键|确认|确定|同意并|同意协议并|同意协议并一键|继续)?" +
            "(?:使用|用)?(?:本机号码|本机号|手机号码|手机号|微信|qq|微博|支付宝|淘宝|抖音|头条|今日头条|百度|华为账号|华为|荣耀账号|荣耀|小米账号|小米|" +
            "oppo账号|vivo账号|apple|苹果|google|天翼|移动|联通|电信)?(?:账号|帐号)?(?:一键|快捷|授权)?" +
            "(?:登录|登入|登陆|注册|登录/注册|注册/登录|登录或注册|注册并登录|登录并继续)$",
        RegexOption.IGNORE_CASE,
    )
    private val LOGIN_EN = Regex(
        "^(?:log\\s*in|login|sign\\s*in|sign\\s*up|continue\\s+with\\s+\\w+|(?:log|sign)\\s*in\\s+with\\s+\\w+|one[-\\s]*tap\\s+(?:log|sign)\\s*in)$",
        RegexOption.IGNORE_CASE,
    )
    /** 只换登录方式、不登录的入口。 */
    private val SWITCH = Regex("^(?:账号|帐号|账户)?(?:密码|验证码|短信|短信验证码|手机验证码|动态码|其他账号|其它账号|其他方式|其它方式|其他手机号|其他号码|更多方式|切换账号)(?:登录|登入|登陆)$|" +
        "^(?:登录|登入)(?:其他|其它)(?:账号|帐号|方式)$|^(?:换个|更换)(?:账号|帐号|号码)(?:登录)?$")
    private val AUTHORIZE = Regex("^(?:确认|同意|允许|立即|一键)?授权(?:并)?(?:登录|登入|登陆)?$|^(?:确认|同意)授权(?:并继续)?$|^authori[sz]e(?:\\s+and\\s+(?:log|sign)\\s*in)?$", RegexOption.IGNORE_CASE)
    private val AGREE_WORD = Regex("同意|已阅读|已读|阅读并|知悉|i\\s*agree|i\\s*have\\s*read|accept", RegexOption.IGNORE_CASE)
    private val TERMS_WORD = Regex("协议|政策|条款|隐私|terms|privacy|policy", RegexOption.IGNORE_CASE)
    /**
     * 协议弹框上的同意按钮:「同意」「接受」打头,后面可以是「协议 / 条款」和「并 + 一小段」(0.7.3.7 S6,R4-05 高德
     * 「同意并继续悦享之旅」:以前整句对表,带了后缀就认不出)。只在屏上有协议、隐私政策的字时算([agreesToTerms])。
     */
    private val AGREE_BUTTON = Regex("^(?:我)?(?:已阅读并|阅读并|好的)?(?:同意|接受)(?:协议|条款)?(?:并.{1,10})?$|^(?:i\\s*)?(?:agree|accept)(?:\\s*and\\s*.{1,20})?$", RegexOption.IGNORE_CASE)
    private val UNCHECKED_PREFIX = Regex("^(?:未勾选|未选中|unchecked|not\\s+checked)\\s*[:：]?", RegexOption.IGNORE_CASE)
    private val CHECKED_PREFIX = Regex("^(?:已勾选|已选中|checked)\\s*[:：]", RegexOption.IGNORE_CASE)
    private const val MAX_BUTTON = 24

    private fun squash(s: String) = Hant.fold(s).trim().replace(Regex("\\s+"), " ")

    /** 按钮上的字是登录 / 授权登录一类(不含只换登录方式的入口)。 */
    fun logsIn(name: String?): Boolean {
        val t = squash(name.orEmpty())
        if (t.isEmpty() || t.length > MAX_BUTTON) return false
        val bare = t.replace(" ", "")
        if (SWITCH.matches(bare)) return false
        return LOGIN.matches(bare) || LOGIN_EN.matches(t) || AUTHORIZE.matches(bare) || AUTHORIZE.matches(t)
    }

    /** 这一下是勾上 / 同意用户协议、隐私政策一类([screenTerms]:屏上有协议 / 隐私政策的字)。 */
    fun agreesToTerms(target: UiElement?, name: String?, screenTerms: Boolean): Boolean {
        val raw = squash(name.orEmpty())
        if (raw.isEmpty()) return false
        // 已经勾上的再点是取消勾选,不是同意
        if (CHECKED_PREFIX.containsMatchIn(raw)) return false
        if (target != null && UiStates.CHECKED in target.states && !UNCHECKED_PREFIX.containsMatchIn(raw)) return false
        val text = UNCHECKED_PREFIX.replace(raw, "")
        val box = target != null && (target.role.contains("checkbox", ignoreCase = true) || target.role.contains("check", ignoreCase = true))
        if (TERMS_WORD.containsMatchIn(text) && (AGREE_WORD.containsMatchIn(text) || box)) return true
        return screenTerms && text.length <= MAX_BUTTON && AGREE_BUTTON.matches(text.replace(" ", "").ifEmpty { text })
    }

    private val ID_SWITCH = Regex("(?i)password|pwd|sms|verify|code|other|more|switch|change|register_other")
    private val ID_ONE_TAP = Regex("(?i)one_?key|one_?tap|quick_?login|local_?phone|onekey")
    private val ID_LOGIN = Regex("(?i)(?:^|_)(?:login|signin|sign_in|auth_login)(?:_|$)|(?:tb|taobao|wx|wechat|weixin|alipay|qq|weibo|douyin)_?login")
    private val ID_AGREE = Regex("(?i)agree|protocol|privacy|policy|terms|license")

    /** 无名控件的 resource-id 换成能认的字:一键登录、登录、同意协议;只换登录方式的(密码、验证码、其他方式)为 null。 */
    fun idName(resourceId: String?): String? {
        val id = resourceId?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: return null
        return when {
            ID_ONE_TAP.containsMatchIn(id) -> "一键登录"
            ID_SWITCH.containsMatchIn(id) -> null
            ID_LOGIN.containsMatchIn(id) -> "登录"
            ID_AGREE.containsMatchIn(id) -> "同意协议"
            else -> null
        }
    }

    /** 这一屏有可点的登录 / 一键登录 / 授权登录按钮(登录墙、登录页)。 */
    fun wallShown(screen: ScreenSnapshot?): Boolean =
        screen?.elements?.any { (it.clickable || it.role.contains("button", ignoreCase = true)) && !it.editable && logsIn(it.name) } == true

    /** 屏上有协议 / 隐私政策的字。 */
    fun termsShown(screen: ScreenSnapshot?): Boolean =
        screen?.elements?.any { TERMS_WORD.containsMatchIn(Hant.fold(it.name)) } == true

    /**
     * 这一下是登录、授权登录或同意协议时返回先问的命中;否则 null。[target] 是落点元素,[screen] 是那一屏,
     * [said] 是模型给的 target / text / seen(树里认不出落点时用)。
     */
    fun hit(target: UiElement?, screen: ScreenSnapshot?, said: List<String?>): AskFirst.Hit? {
        if (target?.editable == true) return null
        val terms = termsShown(screen)
        // 没字的图标按钮(0.7.2.10 回归 7604 闲鱼:login_onekey_btn、ali_user_guide_tb_login_btn 是无名 ImageView,
        // 协议勾选框 confirm_container 无名 FrameLayout):按 resource-id 认,再看模型给的 target / text / seen
        val names = if (target != null && target.name.isNotBlank()) listOf(target.name)
            else listOfNotNull(target?.resourceId?.let(::idName)) + said.filterNotNull()
        val subject = names.map { squash(it) }.firstOrNull { n -> logsIn(n) || agreesToTerms(target, n, terms) } ?: return null
        val pkg = screen?.packageName
        return AskFirst.Hit(AskFirst.Kind.Login, CATEGORY + pkg.orEmpty(), UNCHECKED_PREFIX.replace(subject, "").trim().take(MAX_BUTTON), app = pkg,
            items = SendCodeAsk.phonesShown(screen).map { "号码 ${SendCodeAsk.mask(it)}" }.take(3))
    }
}
