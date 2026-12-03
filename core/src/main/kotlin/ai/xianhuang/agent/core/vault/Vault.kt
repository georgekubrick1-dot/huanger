package ai.xianhuang.agent.core.vault

/**
 * 密码箱(设计见 docs/dev/vault.md):用户在对话卡片里录入的密码、证件号、卡号、账号、API Key 只加密存在这台手机上,
 * 没有查看、编辑入口;只有晃儿在用户每次当面验证(6 位校验码,或用户另开的指纹)之后,才把它填进闲晃的副屏上那个 App 的框里。
 * 模型只知道条目的名字(如「支付宝支付密码」),永远拿不到明文。
 */

/**
 * 一段明文密码,只在内存里短暂存在:用完调 [wipe] 把字清成 0。[toString] 不给明文(免得被日志、字符串模板带出去);
 * 要把字交给系统接口时用 [withChars] 当场取用。
 */
class SecretText(chars: CharArray) : CharSequence {
    private val chars: CharArray = chars
    @Volatile var wiped: Boolean = false
        private set

    override val length: Int get() = chars.size
    override fun get(index: Int): Char = chars[index]
    /** 不给子串:子串也是明文,清不到。 */
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = throw UnsupportedOperationException("secret")
    override fun toString(): String = "SecretText(${chars.size} chars)"
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)

    /** 全是数字(能在自绘数字键盘上一个个按出来)。 */
    val digitsOnly: Boolean get() = chars.isNotEmpty() && chars.all { it in '0'..'9' }

    /** 当场取用明文;不要把数组存下来。 */
    fun <T> withChars(block: (CharArray) -> T): T {
        check(!wiped) { "secret already wiped" }
        return block(chars)
    }

    /** 清成 0;可重复调用。 */
    fun wipe() {
        chars.fill('\u0000')
        wiped = true
    }
}

/** 用一次:在 [app]([packageName])里填 [entry];[reason] 是模型写的用途(如「为 ¥36.50 的订单付款」)。卡片上原样写出。 */
data class VaultUseRequest(
    val entry: String, val app: String?, val packageName: String?, val reason: String?,
    /** 聊天输入框时不为空:卡片先展示收件人线索,用户核对确认后再验证 6 位校验码。 */
    val recipient: VaultRecipient? = null,
    /** 填进的那个框的名字(提示字、描述),卡片上写「填进『…』框」;读不到为 null。 */
    val field: String? = null,
)

/**
 * 一项的种类(0.6.19 起,见 ADR 0047):[Digits] 是原来的数字密码(支付密码,4–16 位);其余是文本条目。
 * [wire] 是工具参数和落盘时的写法;[keypad] 为 true 的在卡片自带键盘上录入(输入法收不到),其余用系统输入法的密码输入类型;
 * [twice] 为 true 的录两遍核对(没有校验位可查);[plainField] 为 true 的可以填进普通输入框(不只密码框,见 [VaultFillTargets])。
 */
enum class VaultKind(val wire: String, val keypad: Boolean, val twice: Boolean, val plainField: Boolean, val maxChars: Int) {
    Digits("digits", keypad = true, twice = true, plainField = false, maxChars = 16),
    Password("password", keypad = false, twice = true, plainField = true, maxChars = 128),
    Account("account", keypad = false, twice = false, plainField = true, maxChars = 128),
    IdNumber("id_number", keypad = true, twice = false, plainField = true, maxChars = 18),
    CardNumber("card_number", keypad = true, twice = false, plainField = true, maxChars = 19),
    ApiKey("api_key", keypad = false, twice = false, plainField = true, maxChars = 256);

    /** 录入的字合不合这一种的规矩(不生成 String)。 */
    fun valid(c: CharArray): Boolean = when (this) {
        Digits -> c.size in 4..16 && c.all { it in '0'..'9' }
        IdNumber -> VaultFormats.idNumber(c)
        CardNumber -> VaultFormats.cardNumber(c)
        Password, Account -> c.size in 1..maxChars && c.none { it == '\n' || it == '\r' } && c.any { !it.isWhitespace() }
        ApiKey -> c.size in 1..maxChars && c.none(Char::isWhitespace)
    }

    /**
     * 卡片上「要存的是哪一个」的示意:证件号、卡号只露后 4 位,API Key 只露常见前缀,密码和账号全是圆点(不露位数)。
     * 只用来画在卡片上,不进日志、不交给模型。
     */
    fun mask(c: CharArray): String = when (this) {
        IdNumber, CardNumber -> if (c.size > 4) "•••• " + String(c, c.size - 4, 4) else DOTS
        ApiKey -> (API_PREFIXES.firstOrNull { p -> c.size > p.length + 4 && (p.indices).all { c[it] == p[it] } }.orEmpty()) + DOTS
        else -> DOTS
    }

    companion object {
        private const val DOTS = "••••••"
        private val API_PREFIXES = listOf("sk-", "AIza", "ghp_", "gho_", "AQ.")
        fun of(wire: String?): VaultKind? = entries.firstOrNull { it.wire == wire }
        /** [ai.xianhuang.agent.core.memory.SensitiveFilter] 的类别能存进密码箱的那几种;验证码、CVV 等不在此列(null)。 */
        fun ofSensitive(category: String?): VaultKind? = when (category) {
            "password" -> Password
            "id_number" -> IdNumber
            "card_number" -> CardNumber
            "api_key" -> ApiKey
            else -> null
        }
    }
}

/** 证件号与卡号的校验(和 [ai.xianhuang.agent.core.memory.SensitiveFilter] 同一套规矩,在字数组上做,不生成 String)。 */
object VaultFormats {
    private val ID_WEIGHTS = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    private const val ID_CHECK = "10X98765432"

    /** 18 位居民身份证号:前 17 位数字、出生日期是真实日期、末位(数字或 X)符合 ISO 7064 MOD 11-2。 */
    fun idNumber(c: CharArray): Boolean {
        if (c.size != 18 || (0 until 17).any { c[it] !in '0'..'9' } || c[0] == '0') return false
        fun num(from: Int, len: Int) = (from until from + len).fold(0) { acc, i -> acc * 10 + (c[i] - '0') }
        val y = num(6, 4); val m = num(10, 2); val d = num(12, 2)
        if (y < 1900 || m !in 1..12 || d < 1 || d > java.time.YearMonth.of(y, m).lengthOfMonth()) return false
        val sum = (0 until 17).sumOf { (c[it] - '0') * ID_WEIGHTS[it] }
        return ID_CHECK[sum % 11] == c[17].uppercaseChar()
    }

    /** 13–19 位、过 Luhn 的卡号(只收数字)。 */
    fun cardNumber(c: CharArray): Boolean {
        if (c.size !in 13..19 || c.any { it !in '0'..'9' }) return false
        var sum = 0
        for (i in c.indices) {
            var d = c[c.size - 1 - i] - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }
}

/**
 * 填入时端口找到的那个框(见 [ai.xianhuang.agent.core.uistate.ScreenPort.fillSecret]):在哪个 App、是不是密码框、
 * 框的提示字 / id / 描述([hints],判断是不是聊天输入框用),给卡片看的框名([label]),是不是数字键盘([keypad]),
 * 以及聊天类输入框时屏上能读到的收件人线索([recipient])。
 */
data class VaultFillTarget(
    val packageName: String,
    val password: Boolean,
    val hints: List<String> = emptyList(),
    val label: String? = null,
    val keypad: Boolean = false,
    val recipient: VaultRecipient? = null,
)

/**
 * 聊天输入框那一页上能读到的收件人线索,原样画在确认卡片上:[title] 顶栏的会话标题或昵称(备注名、群名),
 * [details] 顶栏其他可见字(副标题、群人数、「对方正在输入」)和头像旁的字,[recent] 最近几条消息的发送人或开头。
 */
data class VaultRecipient(val title: String?, val details: List<String> = emptyList(), val recent: List<String> = emptyList()) {
    val group: Boolean get() = title?.let { GROUP.containsMatchIn(it) } == true
    private companion object { val GROUP = Regex("[(（]\\d{1,4}[)）]\\s*$|群") }
}

/**
 * 文本条目能填进哪些框(0.6.19,见 docs/dev/vault.md、ADR 0047):
 * - 闲晃自己的框不填;数字密码([VaultKind.Digits])只填密码框和数字键盘。
 * - 密码框照常能填(微信、QQ 登录页的密码框也是)。
 * - 消息、聊天类 App 的普通输入框,和哪个 App 里看着像聊天输入框的控件(「发消息」「说点什么」、id 里有 chat/message/comment),
 *   是 [Verdict.Chat]:只有用户这次当面明确要求把这一类发给别人([askedToSend])才填,而且先出确认卡片核对收件人。
 */
object VaultFillTargets {
    /** 消息、聊天、社交私信类 App 的包名。 */
    val CHAT_APPS: Set<String> = setOf(
        "com.tencent.mm", "com.tencent.mobileqq", "com.tencent.tim", "com.tencent.qqlite", "com.tencent.mobileqqi", "com.tencent.wework",
        "com.alibaba.android.rimet", "com.ss.android.lark", "com.larksuite.suite", "com.ss.android.lark.kalite",
        "com.android.mms", "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.messaging",
        "com.huawei.message", "com.hihonor.mms", "com.oneplus.mms", "com.coloros.mms", "com.vivo.message",
        "org.telegram.messenger", "com.whatsapp", "jp.naver.line.android", "com.facebook.orca", "com.discord", "com.Slack",
        "com.kakao.talk", "com.viber.voip", "org.thoughtcrime.securesms", "com.skype.raider", "com.instagram.android",
        "com.sina.weibo", "com.ss.android.ugc.aweme", "com.xingin.xhs", "com.zhihu.android", "com.tencent.qqmail",
    )
    /** 闲晃自己(正式包名与旧包名)。 */
    private val SELF = setOf("xianhuang.mobile", "ai.xianhuang.agent")
    private val CHAT_HINT = Regex(
        "发消息|发送消息|说点什么|说两句|写评论|发评论|回复|聊天|留言|弹幕|(?<![A-Za-z])(?:message|chat|comment|reply|compose|msg)(?![a-z])",
        RegexOption.IGNORE_CASE,
    )

    sealed interface Verdict {
        data object Fill : Verdict
        /** 聊天输入框:要用户明确要求发送,并先核对收件人。 */
        data object Chat : Verdict
        data class Refuse(val code: String) : Verdict
    }

    fun check(kind: VaultKind, t: VaultFillTarget): Verdict {
        if (t.packageName in SELF) return Verdict.Refuse(SELF_FIELD)
        if (t.password || t.keypad) return Verdict.Fill
        if (!kind.plainField) return Verdict.Refuse(NOT_PASSWORD_FIELD)
        if (chatField(t)) return Verdict.Chat
        return Verdict.Fill
    }

    fun chatField(t: VaultFillTarget): Boolean =
        !t.password && (t.packageName in CHAT_APPS || t.hints.any { it.isNotBlank() && CHAT_HINT.containsMatchIn(it) })

    private val SEND = Regex("发给|发送给|发到|发过去|发一下|发我|转给|转发|告诉|给他|给她|给对方|(?<![A-Za-z])(?:send|share|tell|forward)(?![A-Za-z])", RegexOption.IGNORE_CASE)
    private val KIND_WORDS: Map<VaultKind, Regex> = mapOf(
        VaultKind.IdNumber to Regex("身份证|证件号|(?<![A-Za-z])ID(?![A-Za-z])", RegexOption.IGNORE_CASE),
        VaultKind.CardNumber to Regex("银行卡|卡号|信用卡|储蓄卡|card", RegexOption.IGNORE_CASE),
        VaultKind.Account to Regex("账号|帐号|用户名|account|username", RegexOption.IGNORE_CASE),
        VaultKind.Password to Regex("密码|口令|password", RegexOption.IGNORE_CASE),
        VaultKind.ApiKey to Regex("api ?key|token|密钥", RegexOption.IGNORE_CASE),
    )

    /**
     * 用户这次亲口说了要把这一类([kind])发给别人:同一句里既有「发给 / 告诉 / 转给」一类,又提到这一类(或条目名字 [entry])。
     * 只看用户自己打的字;模型的改写、屏上的字不算。数字密码(支付密码)不往聊天里发。
     */
    fun askedToSend(kind: VaultKind, entry: String, said: List<String>): Boolean {
        if (kind == VaultKind.Digits) return false
        val words = KIND_WORDS[kind] ?: return false
        return said.any { s -> SEND.containsMatchIn(s) && (words.containsMatchIn(s) || (entry.length >= 2 && s.contains(entry))) }
    }

    const val CHAT_FIELD = "vault_chat_field"
    const val SELF_FIELD = "vault_self_field"
    const val NOT_PASSWORD_FIELD = "vault_no_field"
}

/**
 * 密码箱只在用户当面、在对话里发起的任务里用:手机上发起([RunOrigin.Ui])、用户在场([Attendance.Present])、
 * 不是只读的检查、不是子任务。定时、条件触发、电脑交来的、子任务里一律没有这两个工具。
 */
object VaultAccess {
    fun allowed(spec: ai.xianhuang.agent.core.run.RunSpec?): Boolean {
        val s = spec ?: return false
        return s.provenance.origin == ai.xianhuang.agent.core.run.RunOrigin.Ui &&
            s.provenance.attendance == ai.xianhuang.agent.core.run.Attendance.Present &&
            !s.readOnly && s.parent == null
    }
}

/**
 * 在屏上认数字键盘(付款 App 自绘的安全键盘常把每个键报成一个写着数字的元素):0–9 每个数字都要有,且只取一个;
 * 都在屏幕下半部分;认不全为 null。返回数字 → 键的中心(像素)。
 */
object VaultKeypad {
    private val DIGIT = Regex("^[0-9]$")

    fun find(elements: List<ai.xianhuang.agent.core.uistate.UiElement>, screenHeight: Int): Map<Char, Pair<Int, Int>>? {
        val keys = elements.filter { DIGIT.matches(it.name.trim()) && !it.editable && it.centerY >= screenHeight * 0.4 }
        val byDigit = keys.groupBy { it.name.trim()[0] }
        if (byDigit.size != 10) return null
        // 同一个数字出现两次(上面还有一串数字)时取最下面的那个
        val picked = byDigit.mapValues { (_, v) -> v.maxBy { it.centerY } }
        // 键盘的键大小相近:最大的不超过最小的三倍,免得把列表里的一个数字认成键
        val widths = picked.values.map { (it.bounds[2] - it.bounds[0]).coerceAtLeast(1) }
        if (widths.max() > widths.min() * 3) return null
        return picked.mapValues { (_, e) -> e.centerX to e.centerY }
    }
}

/**
 * 存一项:把用户在卡片里输入的内容存成 [entry];已有同名的就替换(改密后重录)。[kind] 决定卡片怎么录入、怎么校验。
 * [prefill] 不为空时是「存进密码箱?」卡片(记忆遇到敏感信息转存,见 [VaultPort.save]):值由 App 从用户原话里截出,
 * 模型不经手;卡片如实写明这条内容已经发给过模型。拿到它的一方用完 [SecretText.wipe]。
 */
data class VaultSaveRequest(
    val entry: String,
    val purpose: String?,
    val kind: VaultKind = VaultKind.Digits,
    val prefill: SecretText? = null,
)

/** 用户为一次填入做的验证的结果。只有 [Granted] 带明文,拿到的一方用完必须 [SecretText.wipe]。 */
sealed interface VaultUnlock {
    class Granted(val secret: SecretText) : VaultUnlock
    /** 密码箱里没有这一项。 */
    data object Missing : VaultUnlock
    /** 用户点了不填、关掉了卡片或没在时限里验证。 */
    data object Declined : VaultUnlock
    /** 验证错得太多:[untilMs] 之前不能再试;为 null 时已锁定,要用户在设置里清空密码箱重录。 */
    data class Locked(val untilMs: Long?) : VaultUnlock
    /** 指纹变了(系统作废了绑定指纹的密钥)、读不出等:这一项用不了了,[reason] 是给模型看的英文错误码。 */
    data class Unavailable(val reason: String) : VaultUnlock
}

/** 存一项的结果:存好、用户取消、卡片等超时、锁定([Locked.untilMs] 为 null 时已锁死)、用不了。 */
sealed interface VaultSave {
    data class Saved(val replaced: Boolean) : VaultSave
    /** 用户点了取消或关掉了卡片。 */
    data object Declined : VaultSave
    /** 卡片在时限里没等到用户存好,自己收起了。 */
    data object TimedOut : VaultSave
    data class Locked(val untilMs: Long?) : VaultSave
    data class Unavailable(val reason: String) : VaultSave
}

/**
 * 密码箱的端口,由 App 实现:卡片、验证、加解密都在那边。只在用户在对话里当面发起的任务里给
 * (见 RunAssembler 对 [ai.xianhuang.agent.core.run.RunProvenance] 的过滤)。
 */
interface VaultPort {
    /** 已存的条目名字(只有名字)。 */
    suspend fun entries(): List<String>

    /** 已存条目的种类(名字 → 种类);0.6.19 以前存的都是 [VaultKind.Digits]。 */
    suspend fun kinds(): Map<String, VaultKind> = entries().associateWith { VaultKind.Digits }

    /**
     * 出卡片请用户录入(密码箱还没建时先设 6 位校验码,输两次一致);已建的要先输对 6 位校验码(或用户另开的指纹)。
     * [VaultSaveRequest.prefill] 不为空时是「存进密码箱?」卡片。返回时卡片已收起。
     */
    suspend fun save(request: VaultSaveRequest): VaultSave

    /** 出卡片请用户验证这一次填入(输对 6 位校验码,或用户另开的指纹);返回时卡片已收起。 */
    suspend fun unlock(request: VaultUseRequest): VaultUnlock

    /** 包名对应的 App 名字(卡片上写在哪个 App);认不出为 null。 */
    suspend fun appLabel(packageName: String): String? = null
}

/** 条目名字的规矩:去掉首尾空白、不超过 [MAX_LABEL] 个字;看着像密码本身(连着 4 位以上数字、空格以外的长串字母数字)的不收。 */
object VaultLabels {
    const val MAX_LABEL = 40
    private val LONG_DIGITS = Regex("\\d{4,}")
    /** App 名字里本来就有的号码(铁路 12306、交管 12123):名字里出现不算密码。0.6.16 小米 14:「12306登录密码」被当成密码不收。 */
    private val APP_NUMBERS = Regex("(?<!\\d)(?:12306|12123)(?!\\d)")
    private val TOKEN = Regex("^[A-Za-z0-9!@#$%^&*_\\-+=.]{8,}$")

    fun clean(raw: String): String? {
        val s = raw.trim().replace(Regex("\\s+"), " ")
        if (s.isEmpty() || s.length > MAX_LABEL) return null
        if (LONG_DIGITS.containsMatchIn(s.replace(APP_NUMBERS, "")) || TOKEN.matches(s)) return null
        return s
    }

    /** 按名字找已存的那一项:先一字不差,再忽略大小写和空白。 */
    fun match(wanted: String, entries: List<String>): String? {
        val w = wanted.trim()
        entries.firstOrNull { it == w }?.let { return it }
        fun squash(s: String) = s.filterNot(Char::isWhitespace).lowercase()
        return entries.firstOrNull { squash(it) == squash(w) }
    }
}

/**
 * 6 位数字验证的错误次数与冷却:前 [FREE_TRIES] 次错不等;之后每错一次要等的时间从 1 分钟起翻倍;
 * 连着错到 [MAX_FAILURES] 次就锁定,只能在设置里清空密码箱重录。验证通过清零。
 */
object VaultLockout {
    const val PIN_LENGTH = 6
    const val FREE_TRIES = 4
    const val MAX_FAILURES = 10
    private const val FIRST_COOLDOWN_MS = 60_000L

    /** 已经连着错了 [failures] 次之后,下一次要等多久。 */
    fun cooldownMs(failures: Int): Long =
        if (failures <= FREE_TRIES) 0 else FIRST_COOLDOWN_MS shl (failures - FREE_TRIES - 1).coerceIn(0, 8)

    fun locked(failures: Int): Boolean = failures >= MAX_FAILURES

    /** 此刻([now])能不能再试:能试为 null;要等时是能试的时刻;锁定时是 [Long.MAX_VALUE]。 */
    fun blockedUntil(failures: Int, lastFailureAt: Long, now: Long): Long? {
        if (locked(failures)) return Long.MAX_VALUE
        val until = lastFailureAt + cooldownMs(failures)
        return until.takeIf { failures > FREE_TRIES && now < it }
    }

    /** 还剩几次就锁定。 */
    fun remaining(failures: Int): Int = (MAX_FAILURES - failures).coerceAtLeast(0)

    fun validPin(pin: CharArray): Boolean = pin.size == PIN_LENGTH && pin.all { it in '0'..'9' }
}
