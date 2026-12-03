package ai.xianhuang.agent.core.action

/**
 * 验证卡(0.7.1.2):安全中心开着「允许晃儿发送验证码」([SafetyUnlocks.secrets])时,晃儿点了「获取 / 发送验证码」之后,
 * 在对话里弹一张验证卡,让用户选验证码从哪来:
 * - [CodeAnswer.Typed]:用户自己填(卡上点「填写验证码」或直接在输入框里打);
 * - [CodeAnswer.ReadOnce]:本次允许晃儿读短信(要 READ_SMS 时当场向用户申请);
 * - [CodeAnswer.ReadAlways]:以后都允许读短信,记成先问类别 [SMS_READ](安全中心 › 应用权限里可撤销)。
 *
 * 没有用户这一次的选择(或以后都允许的记录)绝不读短信;只读发码之后收到的那几条,只取验证码,不把短信原文交给模型。
 * 付款密码、指纹、人脸不在此列,永远交用户本人。
 */
object VerifyCode {
    /** 「以后都允许读短信」的先问类别。 */
    const val SMS_READ = "sms_read"
    /** 应用权限页上的应用名与权限种类(系统授权记录)。 */
    const val SMS_APP = "短信"
    const val SMS_PERMISSION = "sms_read"
    /** 读短信时把发码前这么久收到的也算上(手机时钟和短信时间戳有误差)。 */
    const val SKEW_MS = 5_000L

    private val CUE = Regex("验证码|校验码|动态码|动态密码|驗證碼|校驗碼|code|otp|verification", RegexOption.IGNORE_CASE)
    private val DIGITS = Regex("(?<![0-9A-Za-z])(\\d{4,8})(?![0-9A-Za-z])")

    /** 用户打的一句话是不是一个验证码(4–8 位数字,可带空格);是就返回去掉空白后的码。 */
    fun typed(answer: String?): String? {
        val t = answer?.filterNot(Char::isWhitespace).orEmpty()
        return t.takeIf { it.length in 4..8 && it.all(Char::isDigit) }
    }

    /**
     * 从一条短信里取验证码:短信里要有「验证码 / code」一类的字,取离它最近的一串 4–8 位数字(跳过像年份、金额、手机号的);
     * 认不出为 null。
     */
    fun extract(body: String): String? {
        val cues = CUE.findAll(body).map { it.range.first }.toList()
        if (cues.isEmpty()) return null
        val nums = DIGITS.findAll(body).filter { m ->
            val before = body.getOrNull(m.range.first - 1)
            val after = body.getOrNull(m.range.last + 1)
            // 金额(¥12.50、12.50 元)、小数不算
            before != '.' && after != '.' && before != '¥' && before != '$' && after != '元'
        }.toList()
        return nums.minByOrNull { m -> cues.minOf { c -> kotlin.math.abs(c - m.range.first) } }?.groupValues?.get(1)
    }

    /** 一批短信(新的在前)里最新一条带验证码的;只看 [sinceMs] 减 [SKEW_MS] 之后收到的。 */
    fun newest(messages: List<Sms>, sinceMs: Long): String? =
        messages.filter { it.at >= sinceMs - SKEW_MS }.sortedByDescending { it.at }.firstNotNullOfOrNull { extract(it.body) }

    data class Sms(val body: String, val at: Long)
}

/** 用户在验证卡上的选择。 */
sealed interface CodeAnswer {
    data class Typed(val code: String) : CodeAnswer
    data object ReadOnce : CodeAnswer
    data object ReadAlways : CodeAnswer
}

/** 弹验证卡(对话里的决策卡);[readOffered] 为 false 时只让用户填。没人回答为 null。 */
fun interface CodeCard {
    suspend fun ask(hit: AskFirst.Hit, readOffered: Boolean): CodeAnswer?
}

/** 读短信(App 一侧实现,单测换成假的)。 */
interface SmsReader {
    /** 此刻有没有读短信的系统权限。 */
    fun granted(): Boolean
    /** 弹系统授权框要读短信权限;用户给了为 true。只在用户在卡上选了读短信之后调用。 */
    suspend fun request(): Boolean
    /** [sinceMs] 之后收件箱里的短信(新的在前,最多几十条),等到 [waitMs] 内出现带验证码的那条为止;读不到为空。 */
    suspend fun since(sinceMs: Long, waitMs: Long): List<VerifyCode.Sms>
}

/** 验证卡上的字(界面语言,由 App 给)。 */
interface CodePrompt {
    fun title(hit: AskFirst.Hit): String
    fun detail(hit: AskFirst.Hit): String
    /** 「填写验证码」。 */
    val fill: String
    /** 「本次允许读短信」。 */
    val readOnce: String
    /** 「以后都允许读短信」。 */
    val readAlways: String
    /** 选了填写之后的追问:「请输入收到的验证码」。 */
    val typeHint: String
}

/** 卡上的回答 → 选择:点了读短信的两项,或直接打了一个验证码;点「填写」为 [CodeAnswer] 之外的 null(由调用方接着追问)。 */
fun CodePrompt.answerOf(answer: String?, readOffered: Boolean): CodeAnswer? {
    val a = answer?.trim().orEmpty()
    return when {
        a.isEmpty() -> null
        readOffered && a == readOnce -> CodeAnswer.ReadOnce
        readOffered && a == readAlways -> CodeAnswer.ReadAlways
        else -> VerifyCode.typed(a)?.let { CodeAnswer.Typed(it) }
    }
}
