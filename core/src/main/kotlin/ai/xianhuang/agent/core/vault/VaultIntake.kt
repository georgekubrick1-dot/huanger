package ai.xianhuang.agent.core.vault

import ai.xianhuang.agent.core.memory.SensitiveFilter
import ai.xianhuang.agent.core.uistate.UiElement
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 密码、证件号、银行卡号、API Key 怎么进密码箱(0.6.19,ADR 0047、docs/dev/vault.md「录入的两个入口」):
 *
 * - **事前拦截**:晃儿要向用户要这类信息时(ask_user 的问题里提到,或屏上正等着填的框是密码框、证件号框、卡号框),
 *   不在对话里问,直接出密码箱录入卡片;用户在卡片上输,值不经对话、不交给模型,存好后晃儿用 phone_vault_fill 取用。
 * - **事后兜底**:用户还是在对话里自己打出来了,出「存进密码箱?」卡片(值从用户原话里截出预填),卡片如实写明这条已经发给过模型;
 *   存好后记忆里只留引用(「身份证号:见密码箱『身份证』」)。验证码、CVV 直接丢弃,不出卡片。
 *
 * 纯逻辑,判断和起名都在这里;出卡片走 [VaultPort.save]。
 */
object VaultIntake {
    // 问句里在要这类值:说到号码 / 密码本身。「哪张银行卡」「密码箱」不算
    private val ASK_ID = Regex("身份证号|身份证号码|证件号|证件号码|(?<![A-Za-z])ID (?:number|card number)", RegexOption.IGNORE_CASE)
    private val ASK_CARD = Regex("银行卡号|卡号|信用卡号|储蓄卡号|card number", RegexOption.IGNORE_CASE)
    private val ASK_KEY = Regex("api ?key|access ?token|(?<![A-Za-z])token(?![A-Za-z])|密钥|secret key", RegexOption.IGNORE_CASE)
    private val ASK_PASSWORD = Regex("密码(?!箱)|口令|(?<![A-Za-z])(?:password|passcode)(?![A-Za-z])", RegexOption.IGNORE_CASE)
    // 一次性验证码、卡背安全码:不进密码箱,也不拦(交给原来的问法或交接)
    private val ASK_OTP = Regex("验证码|校验码|动态码|动态密码|短信码|安全码|cvv|cvc|verification code|one-time", RegexOption.IGNORE_CASE)

    private val CLAUSE = Regex("[，,。；;！!？?（）()\\n]|\\.(?=\\s|$)")
    /** 这一小句说的是不用给(「不用发卡号」「密码不用告诉我」「请勿把卡信息发到聊天里」),不是在要。 */
    private val NOT_ASKED = Regex("(?:不用|不必|无需|不需要|不需|不要|别|勿)(?:再|在(?:这里|聊天里|对话里))?(?:把[^，,]{1,12})?(?:发|提供|告诉|说|输入|填|给|写)" +
        "|(?:no need to|don't|do not|never|without)\\s+(?:send|share|type|enter|provide|tell|give|sending|sharing)", RegexOption.IGNORE_CASE)

    /** ask_user 的问题在向用户要哪一类值;不是在要(或是在要验证码、CVV)为 null。 */
    fun asksFor(text: String): VaultKind? {
        if (ASK_OTP.containsMatchIn(text)) return null
        // 0.7.3.20 真机:问账单地址时补了一句「不用发卡号」,被当成要卡号,弹出密码箱卡白等了 5 分钟
        val question = text.split(CLAUSE).filterNot(NOT_ASKED::containsMatchIn).joinToString("\n")
        return when {
            ASK_ID.containsMatchIn(question) -> VaultKind.IdNumber
            ASK_CARD.containsMatchIn(question) -> VaultKind.CardNumber
            ASK_KEY.containsMatchIn(question) -> VaultKind.ApiKey
            ASK_PASSWORD.containsMatchIn(question) -> VaultKind.Password
            else -> null
        }
    }

    private val FIELD_ID = Regex("身份证|证件号|证件号码|id ?(?:card|number|no)", RegexOption.IGNORE_CASE)
    private val FIELD_CARD = Regex("银行卡|卡号|card ?(?:number|no)", RegexOption.IGNORE_CASE)
    private val FIELD_KEY = Regex("api ?key|token|密钥", RegexOption.IGNORE_CASE)
    private val FIELD_OTP = Regex("验证码|校验码|动态码|短信|安全码|cvv|cvc|code", RegexOption.IGNORE_CASE)

    /** 屏上这个输入框要的是哪一类(密码框、提示字或名字说是证件号 / 卡号 / Key);认不出、或是验证码框为 null。 */
    fun fieldKind(e: UiElement): VaultKind? {
        if (!e.editable) return null
        val words = listOfNotNull(e.placeholder, e.name, e.resourceId).joinToString(" ")
        if (FIELD_OTP.containsMatchIn(words)) return null
        return when {
            FIELD_ID.containsMatchIn(words) -> VaultKind.IdNumber
            FIELD_CARD.containsMatchIn(words) -> VaultKind.CardNumber
            FIELD_KEY.containsMatchIn(words) -> VaultKind.ApiKey
            e.secret -> VaultKind.Password
            else -> null
        }
    }

    /** 屏上拿着焦点的输入框(没有焦点时是屏上唯一的那个)要的类别。 */
    fun focusedFieldKind(elements: List<UiElement>): VaultKind? {
        val editable = elements.filter { it.editable }
        val f = editable.firstOrNull { it.focused } ?: editable.singleOrNull() ?: return null
        return fieldKind(f)
    }

    /** 这一类默认起的条目名字;密码按 App 起(「12306登录密码」),认不出 App 时就叫「登录密码」。 */
    fun defaultName(kind: VaultKind, app: String?): String {
        val n = when (kind) {
            VaultKind.IdNumber -> "身份证"
            VaultKind.CardNumber -> "银行卡"
            VaultKind.ApiKey -> app?.let { "$it API Key" } ?: "API Key"
            VaultKind.Account -> app?.let { "${it}账号" } ?: "账号"
            VaultKind.Password -> app?.let { "${it}登录密码" } ?: "登录密码"
            VaultKind.Digits -> app?.let { "${it}支付密码" } ?: "支付密码"
        }
        return VaultLabels.clean(n) ?: VaultLabels.clean(n.filterNot(Char::isDigit)) ?: kind.wire
    }

    /** 已存的同类条目:证件号、卡号按种类找;密码、Key 按名字找(不同 App 的不是同一个)。没有为 null。 */
    fun existing(kind: VaultKind, name: String, kinds: Map<String, VaultKind>): String? = when (kind) {
        VaultKind.IdNumber, VaultKind.CardNumber -> kinds.entries.firstOrNull { it.value == kind }?.key
        else -> VaultLabels.match(name, kinds.filterValues { it == kind || (kind == VaultKind.Password && it == VaultKind.Digits) }.keys.toList())
    }

    // ---------- 事后兜底 ----------

    /** 用户自己打出来的一处可存的值:[kind]、默认名字 [name]、[value](只交给卡片预填,用完清零)。 */
    class Offer(val kind: VaultKind, val name: String, val value: CharArray, val fingerprint: String) {
        override fun toString() = "Offer(${kind.wire}, $name)"
    }

    /** 每个进程一份随机盐:指纹只用来认出同一个值「这个对话里点过不存」,不落盘。 */
    private val salt = ByteArray(16).also(SecureRandom()::nextBytes)
    private val declined = HashSet<String>()

    private fun fingerprint(conversation: String?, category: String, value: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt); md.update((conversation.orEmpty() + "\u0000" + category + "\u0000" + value).toByteArray(Charsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 用户这句话里能转存密码箱的值(最多 [MAX_OFFERS] 处);验证码、CVV 不在里面。这个对话里点过「不存」的同一个值不再列。
     * 没有时为空。
     */
    fun offers(text: String, conversation: String?, app: String? = null): List<Offer> =
        SensitiveFilter.find(text).asSequence()
            .filter { it.category in SensitiveFilter.VAULTABLE }
            .mapNotNull { h ->
                val kind = VaultKind.ofSensitive(h.category) ?: return@mapNotNull null
                val chars = h.value.toCharArray()
                if (!kind.valid(chars)) { chars.fill('\u0000'); return@mapNotNull null }
                val fp = fingerprint(conversation, h.category, h.value)
                if (synchronized(declined) { fp in declined }) { chars.fill('\u0000'); return@mapNotNull null }
                Offer(kind, defaultName(kind, app), chars, fp)
            }.take(MAX_OFFERS).toList()

    /** 「存进密码箱?」卡片问过了(存了或点了不存):这个对话里不再问同一个值。 */
    fun handled(offer: Offer) { synchronized(declined) { declined += offer.fingerprint } }

    /** 记忆里留的引用(不含值、尾号、位数):「身份证号:见密码箱『身份证』」。 */
    fun memoryReference(kind: VaultKind, entry: String): String = when (kind) {
        VaultKind.IdNumber -> "用户的身份证号:见密码箱『$entry』"
        VaultKind.CardNumber -> "用户的银行卡号:见密码箱『$entry』"
        VaultKind.ApiKey -> "用户的 API Key:见密码箱『$entry』"
        VaultKind.Account -> "用户的账号:见密码箱『$entry』"
        VaultKind.Password, VaultKind.Digits -> "用户的这个密码:见密码箱『$entry』"
    }

    const val MAX_OFFERS = 3
}

/**
 * 聊天页上能读到的收件人线索(给发送确认卡片核对用,纯逻辑):顶栏(屏幕最上 [TOP] 以内、不可编辑、有字的)第一个当标题,
 * 其余顶栏字当补充;输入框上方、屏幕中部的最近几条有字的元素当最近消息(最多 [RECENT] 条,每条截短)。读不到为空。
 */
object VaultChatRecipient {
    private const val TOP = 0.14
    private const val RECENT = 4
    private val CHROME = Regex("^(返回|更多|搜索|语音|表情|发送|更多功能|聊天信息|back|more|search|send)$", RegexOption.IGNORE_CASE)

    fun read(elements: List<UiElement>, screenHeight: Int): VaultRecipient {
        val named = elements.filter { it.name.isNotBlank() && !it.editable && !CHROME.matches(it.name.trim()) }
        val top = named.filter { it.centerY <= screenHeight * TOP }.sortedWith(compareBy({ it.centerY }, { it.centerX }))
        val input = elements.filter { it.editable }.minOfOrNull { it.centerY } ?: screenHeight
        val recent = named.filter { it.centerY > screenHeight * TOP && it.centerY < input }
            .sortedBy { it.centerY }.takeLast(RECENT).map { it.name.trim().replace(Regex("\\s+"), " ").take(40) }
        val title = top.firstOrNull()?.name?.trim()?.take(40)
        return VaultRecipient(title, top.drop(1).map { it.name.trim().take(40) }.distinct().take(3), recent)
    }
}
