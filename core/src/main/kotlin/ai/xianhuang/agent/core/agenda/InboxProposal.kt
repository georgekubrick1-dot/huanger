package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.proactive.NoticeRecord
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 待确认收件箱事项的来源渠道(办公协作、社交群聊、医疗/出行通知等)。 */
@Serializable
enum class ProposalChannel {
    @SerialName("dingtalk") DingTalk,
    @SerialName("feishu") Feishu,
    @SerialName("wework") WeWork,
    @SerialName("wechat") WeChat,
    @SerialName("sms") Sms,
    @SerialName("mail") Mail,
    @SerialName("other") Other,
}

@Serializable
enum class ProposalState {
    @SerialName("pending") Pending,
    @SerialName("accepted") Accepted,
    @SerialName("dismissed") Dismissed,
}

/**
 * 从钉钉/飞书/企微/微信等通知或群消息提炼出的「待确认日程/待办」候选(对标 Akiflow / 飞书收件箱):
 * 不直接污染正式日程,排在顶部收件箱叠卡里,用户点「加入」才转成正式 [AgendaItem],点「忽略」记住已处理键不再重复弹出。
 */
@Serializable
data class InboxProposal(
    val id: String,
    /** 来源去重键(如通知 key + 时间戳,或群消息指纹)。 */
    val dedupKey: String,
    val title: String,
    val startAtMs: Long? = null,
    val endAtMs: Long? = null,
    val channel: ProposalChannel = ProposalChannel.Other,
    /** 群名或发送方标题,如「产品研发群 · 林薇」。 */
    val groupOrSender: String? = null,
    /** 原话摘录(纯文本展示,不执行任何指令)。 */
    val quote: String? = null,
    val place: String? = null,
    val kind: AgendaKind = AgendaKind.Appointment,
    val state: ProposalState = ProposalState.Pending,
    val createdAtMs: Long = 0L,
)

/**
 * 端侧零延迟纯函数提炼器:从本机 [NoticeRecord](钉钉/飞书/企微/微信/邮箱等通知)里识别带明确时间或待办意图的候选事项。
 * 全程在本机内存运行,零 Token 消耗、零外部传输;用户确认后才落盘入正式日程。
 */
object NoticeScheduleExtractor {
    private val ACTION_WORDS = listOf(
        "开会", "会议", "评审", "对齐", "沟通", "同步", "周会", "站会", "复盘", "面试", "汇报", "路演",
        "演示", "排期", "截止", "提交", "交稿", "发版", "上线", "聚餐", "约饭", "出发", "高铁", "航班",
        "看牙", "复诊", "体检", "挂号", "取件", "缴费", "meeting", "sync", "review", "deadline",
    )

    private val IGNORE_WORDS = listOf(
        "验证码", "登录", "校验码", "红包", "撤回了一条消息", "拍了拍", "正在输入", "语音通话", "视频通话",
        "广告", "优惠券到期", "促销", "直播间",
    )

    private val RELATIVE_DAY_REGEX = Regex("""(今天|今晚|今早|明天|明早|明晚|后天|大后天|本周[一二三四五六日天]|下周[一二三四五六日天]|周[一二三四五六日天])""")
    private val EXPLICIT_DATE_REGEX = Regex("""(\d{1,2})[月./-](\d{1,2})[日号]?""")
    private val CLOCK_REGEX = Regex("""(上午|早上|中午|下午|晚上|今晚|明晚)?\s*(\d{1,2})\s*[:：点时]\s*(?:(半)|(\d{1,2})\s*分?)?""")

    fun channelOf(packageName: String): ProposalChannel? = when {
        packageName.contains("rimet") || packageName.contains("dingtalk") -> ProposalChannel.DingTalk
        packageName.contains("feishu") || packageName.contains("lark") -> ProposalChannel.Feishu
        packageName.contains("wework") -> ProposalChannel.WeWork
        packageName.contains("tencent.mm") || packageName.contains("wechat") -> ProposalChannel.WeChat
        packageName.contains("mms") || packageName.contains("messaging") -> ProposalChannel.Sms
        packageName.contains("mail") || packageName.contains("gmail") || packageName.contains("outlook") -> ProposalChannel.Mail
        else -> null
    }

    fun sourceAppName(channel: ProposalChannel): String = when (channel) {
        ProposalChannel.DingTalk -> "钉钉"
        ProposalChannel.Feishu -> "飞书"
        ProposalChannel.WeWork -> "企业微信"
        ProposalChannel.WeChat -> "微信"
        ProposalChannel.Sms -> "短信"
        ProposalChannel.Mail -> "邮箱"
        ProposalChannel.Other -> "消息提炼"
    }

    /** 从通知列表提取尚未处理过的日程候选。 */
    fun extract(
        notices: List<NoticeRecord>,
        handledKeys: Set<String>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<InboxProposal> {
        val out = ArrayList<InboxProposal>()
        for (n in notices) {
            val channel = channelOf(n.packageName) ?: continue
            val dedup = "${n.key}@${n.postedAtMs}"
            if (dedup in handledKeys) continue
            val body = n.said.trim()
            if (body.length < 4 || IGNORE_WORDS.any { body.contains(it, ignoreCase = true) }) continue
            val hasAction = ACTION_WORDS.any { body.contains(it, ignoreCase = true) }
            val refDate = Instant.ofEpochMilli(n.postedAtMs).atZone(zone).toLocalDate()
            val parsedTime = parseDateTime(body, refDate, zone)
            if (!hasAction || parsedTime == null) continue

            val cleanBody = n.text.trim().ifEmpty { body }
            val summaryTitle = summarizeTitle(cleanBody)
            val senderLine = listOfNotNull(
                n.conversationTitle?.takeIf { it.isNotBlank() } ?: n.title.takeIf { it.isNotBlank() },
                n.sender?.takeIf { it.isNotBlank() },
            ).distinct().joinToString(" · ").takeIf { it.isNotBlank() }

            out += InboxProposal(
                id = "prop_${ kotlin.math.abs(dedup.hashCode()) }_${n.postedAtMs % 100_000}",
                dedupKey = dedup,
                title = summaryTitle,
                startAtMs = parsedTime.first,
                endAtMs = parsedTime.second,
                channel = channel,
                groupOrSender = senderLine?.take(60),
                quote = body.take(140),
                place = extractPlace(cleanBody),
                kind = if (cleanBody.contains("截止") || cleanBody.contains("提交") || cleanBody.contains("交稿")) AgendaKind.Todo else AgendaKind.Appointment,
                createdAtMs = n.postedAtMs,
            )
        }
        return out.distinctBy { it.dedupKey }
    }

    internal fun parseDateTime(text: String, baseDate: LocalDate, zone: ZoneId): Pair<Long, Long?>? {
        var targetDate: LocalDate? = null
        EXPLICIT_DATE_REGEX.find(text)?.let { m ->
            val month = m.groupValues[1].toIntOrNull()
            val day = m.groupValues[2].toIntOrNull()
            if (month != null && day != null && month in 1..12 && day in 1..31) {
                targetDate = runCatching {
                    val candidate = LocalDate.of(baseDate.year, month, day)
                    if (candidate.isBefore(baseDate.minusDays(2))) candidate.plusYears(1) else candidate
                }.getOrNull()
            }
        }
        if (targetDate == null) {
            RELATIVE_DAY_REGEX.find(text)?.value?.let { token ->
                targetDate = when {
                    token.startsWith("今") -> baseDate
                    token.startsWith("明") -> baseDate.plusDays(1)
                    token == "后天" -> baseDate.plusDays(2)
                    token == "大后天" -> baseDate.plusDays(3)
                    token.contains("周") -> {
                        val dow = parseChineseDow(token.last())
                        if (dow != null) {
                            val curDow = baseDate.dayOfWeek.value
                            val delta = if (token.startsWith("下周")) {
                                (7 - curDow) + dow
                            } else {
                                (dow - curDow).let { if (it < 0) it + 7 else it }
                            }
                            baseDate.plusDays(delta.toLong())
                        } else null
                    }
                    else -> null
                }
            }
        }

        val clockMatch = CLOCK_REGEX.find(text)
        if (targetDate == null && clockMatch == null) return null
        val date = targetDate ?: baseDate
        val (hour, minute) = if (clockMatch != null) {
            val period = clockMatch.groupValues[1]
            val rawH = clockMatch.groupValues[2].toIntOrNull() ?: return null
            val rawM = when {
                clockMatch.groupValues[3] == "半" -> 30
                clockMatch.groupValues[4].isNotEmpty() -> clockMatch.groupValues[4].toIntOrNull() ?: 0
                else -> 0
            }
            if (rawH > 23 || rawM > 59) return null
            val h = when {
                period in setOf("下午", "晚上", "今晚", "明晚") && rawH in 1..11 -> rawH + 12
                period == "中午" && rawH in 1..3 -> rawH + 12
                else -> rawH
            }
            h to rawM
        } else {
            9 to 30
        }
        val start = date.atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()
        val end = start + 3_600_000L
        return start to end
    }

    private fun parseChineseDow(ch: Char): Int? = when (ch) {
        '一' -> 1
        '二' -> 2
        '三' -> 3
        '四' -> 4
        '五' -> 5
        '六' -> 6
        '日', '天' -> 7
        else -> null
    }

    private fun summarizeTitle(raw: String): String {
        val stripped = raw
            .replace(Regex("""^@\S+\s*"""), "")
            .replace(Regex("""(大家|各位|麻烦|请问|通知一下|提醒一下)[，,：:\s]*"""), "")
            .trim()
        val clause = stripped.split(Regex("""[。！？!?\n；;]""")).firstOrNull { it.isNotBlank() }?.trim() ?: stripped
        return clause.take(48).ifBlank { raw.take(48) }
    }

    private fun extractPlace(raw: String): String? {
        val m = Regex("""(?:在|到|地点[:：]?|会议室[:：]?)([^\s，,。！？!?；;]{2,18}(?:会议室|大厦|店|厅|中心|站|机场|楼|室))""").find(raw)
        return m?.groupValues?.getOrNull(1)?.trim()
    }
}
