package ai.xianhuang.agent.core.followup

import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 外卖、点餐、团购这类生活交付的主动跟进(0.6.11):下单后拿到预计送达时间(ETA),在「安排」里建一组两条定时任务,
 * 组名 `delivery:<orderRef>`(见 [TriggerDefinition.group]):
 * - `<group>#check`:ETA 前 [CHECK_BEFORE_MS],先只看不办地查订单(条件检查),已送达、骑手到附近或订单取消了才执行提醒;
 * - `<group>#feedback`:ETA 后 [FEEDBACK_AFTER_MS],核对订单后问这家好不好吃。
 * 两条到点各起一次普通任务(只看不办,见 RunSpec.lookOnly),按实际模型调用扣点。纯函数,宿主负责存和撤。
 */
object DeliveryFollowup {
    const val GROUP_PREFIX = "delivery:"
    const val CHECK = "check"
    const val FEEDBACK = "feedback"
    /** 设置项的键(settings_set、FeatureFlags 共用),布尔,默认开。 */
    const val SETTING_KEY = "delivery_followup"
    const val CHECK_BEFORE_MS = 5 * 60_000L
    const val FEEDBACK_AFTER_MS = 30 * 60_000L
    /** 查单离现在不到这么久就不建(来不及查,到点前用户自己也看得到)。 */
    const val CHECK_MIN_LEAD_MS = 60_000L
    /** ETA 最远认到多久以后(预约单可以是明天);再远多半是读错了。 */
    const val MAX_AHEAD_MS = 3 * 24 * 3_600_000L

    /** 订单的引用:包名加订单号;读不到订单号用包名加 ETA 的分钟数(epoch 分钟)。 */
    fun orderRef(pkg: String, orderId: String?, etaMs: Long): String {
        val p = pkg.trim().filter { it.isLetterOrDigit() || it == '.' || it == '_' }.take(80).ifEmpty { "app" }
        val id = orderId?.filter { it.isLetterOrDigit() || it == '-' || it == '_' }?.take(40)?.takeIf { it.isNotEmpty() }
        return "$p:" + (id ?: "eta${etaMs / 60_000L}")
    }

    fun group(orderRef: String) = GROUP_PREFIX + orderRef
    fun checkId(group: String) = "$group#$CHECK"
    fun feedbackId(group: String) = "$group#$FEEDBACK"

    /** 这条计划(或它的时段账本键 `<id>:<时间>`)是外卖跟进的:到点的运行只看不办。 */
    fun isFollowup(triggerIdOrWindowKey: String?): Boolean = triggerIdOrWindowKey?.startsWith(GROUP_PREFIX) == true

    /** 一单要建的内容。[shop] 店名,[app] 给人看的 App 名(美团、饿了么),[items] 点了什么(可空)。 */
    data class Order(val pkg: String, val app: String, val shop: String, val etaMs: Long, val orderId: String? = null, val items: String? = null)

    /**
     * 两条里实际要建的(查单离现在太近就只建问反馈);ETA 已过太久或太远时为空。
     * [originRun] 是下单那一轮的运行编号(见 [TriggerDefinition.originRun]):到点的查单、问反馈并进那一轮的「运行过程」。
     */
    fun plan(threadId: String, o: Order, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), originRun: String? = null): List<TriggerDefinition> {
        val feedbackAt = o.etaMs + FEEDBACK_AFTER_MS
        if (feedbackAt <= nowMs || o.etaMs - nowMs > MAX_AHEAD_MS) return emptyList()
        val g = group(orderRef(o.pkg, o.orderId, o.etaMs))
        val eta = clock(o.etaMs, zone)
        val vars = arrayOf("app" to o.app, "pkg" to o.pkg, "shop" to o.shop, "eta" to eta,
            "order" to (o.orderId ?: "-"), "items" to (o.items ?: "-"), "group" to g)
        val out = mutableListOf<TriggerDefinition>()
        val checkAt = o.etaMs - CHECK_BEFORE_MS
        if (checkAt - nowMs >= CHECK_MIN_LEAD_MS) out += TriggerDefinition(checkId(g), threadId,
            Prompts.fill(Prompts.read("followup/delivery_check_action.md"), vars.toMap()), checkAt,
            conditionGoal = Prompts.fill(Prompts.read("followup/delivery_check_condition.md"), vars.toMap()), group = g, originRun = originRun)
        out += TriggerDefinition(feedbackId(g), threadId,
            Prompts.fill(Prompts.read("followup/delivery_feedback.md"), vars.toMap()), feedbackAt, group = g, originRun = originRun)
        return out
    }

    private fun clock(ms: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(ms).atZone(zone).let { "%02d:%02d".format(it.hour, it.minute) }

    // ---------- 从页面上的字读 ETA ----------

    private val CLOCK = Regex("(今天|明天|今日|明日)?\\s*(\\d{1,2})[:：](\\d{2})")
    private val RANGE_CLOCK = Regex("(\\d{1,2})[:：](\\d{2})\\s*[-~～至到]\\s*(\\d{1,2})[:：](\\d{2})")
    private val MINUTES = Regex("(\\d{1,3})\\s*(?:分钟|min|mins|分)")
    private val HINT = Regex("预计|送达|到达|配送|分钟内|约")

    /**
     * 页面上的预计送达说法 → 时刻(毫秒)。认:ISO 8601 带时区;「预计 12:35 送达」「明天 11:30」(时刻已过当天就算明天);
     * 「11:30-11:50」取后一个;「约 30 分钟送达」「预计30分钟」按 [nowMs] 加。认不出为 null。
     */
    fun parseEta(text: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val s = text.trim()
        if (s.isEmpty()) return null
        iso(s)?.let { return it }
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        RANGE_CLOCK.find(s)?.let { m ->
            return at(now, null, m.groupValues[3].toInt(), m.groupValues[4].toInt())
        }
        CLOCK.find(s)?.let { m ->
            return at(now, m.groupValues[1].ifEmpty { null }, m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        if (HINT.containsMatchIn(s) || s.all { it.isDigit() || it.isWhitespace() || it in "分钟min" }) MINUTES.find(s)?.let { m ->
            val min = m.groupValues[1].toLong()
            if (min in 1..600) return nowMs + min * 60_000L
        }
        return null
    }

    private fun iso(s: String): Long? = runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { ZonedDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()

    private fun at(now: ZonedDateTime, day: String?, h: Int, m: Int): Long? {
        if (h !in 0..23 || m !in 0..59) return null
        val time = LocalTime.of(h, m)
        var date: LocalDate = now.toLocalDate()
        if (day == "明天" || day == "明日") date = date.plusDays(1)
        var t = date.atTime(time).atZone(now.zone)
        // 没说哪天、时刻已过去一个多小时:是明天的(凌晨点夜宵、预约次日)
        if (day == null && t.isBefore(now.minusHours(1))) t = t.plusDays(1)
        return t.toInstant().toEpochMilli()
    }

    // ---------- 宿主层兜底:下了外卖单却没建跟进,收下回答前提醒一次 ----------

    /** 外卖、点餐类 App(包名)。团购券一般没有送达时间,不在这里;团购有 ETA 时模型照样可以建。 */
    val DELIVERY_APPS = setOf("com.sankuai.meituan", "com.sankuai.meituan.takeoutnew", "me.ele", "com.dianping.v1",
        "com.taobao.taobao", "com.jingdong.app.mall", "com.mcdonalds.gma.cn", "com.yek.android.kfc.activitys", "com.starbucks.cn",
        "com.lucky.luckyclient", "com.sankuai.meituan.dispatch.homebrew")

    private val DELIVERY_TASK = Regex("外卖|点餐|点个|点份|点杯|叫个饭|饿了|奶茶|咖啡|夜宵|宵夜|早餐|午饭|晚饭|下午茶|美团|饿了么|闪购|跑腿|送到|送过来|配送")
    // 「预计送达」后面要真有时刻或分钟数:只说「价格和预计送达时间都先算给你看」(还没下单)不算(0727 gap7 13r-mt-1 r40a2 误触发,回答被冲掉)
    private val ETA_SAID = Regex("预计.{0,6}(\\d{1,2}[:：]\\d{2}|\\d{1,3}\\s*分钟).{0,6}(送达|到达|送到)|预计(送达|到达|送到).{0,4}(\\d{1,2}[:：]\\d{2}|\\d{1,3}\\s*分钟)|" +
        "(\\d{1,3})\\s*分钟.{0,4}(送达|送到|到)|[0-9]{1,2}[:：][0-9]{2}.{0,4}(送达|送到|到达)")

    /**
     * 这次任务像是下了外卖单(说的是点外卖类的事,而且交给用户付过款、或回答里说了预计送达),却没调过跟进工具:
     * 收下回答前提醒一次去建。开关关着、工具不在、已经提醒过时不提醒(调用方判)。
     */
    fun shouldNudge(task: String, answer: String, paymentHandedOver: Boolean, followupCalled: Boolean): Boolean =
        !followupCalled && DELIVERY_TASK.containsMatchIn(task) && (paymentHandedOver || ETA_SAID.containsMatchIn(answer))
}

/**
 * 宿主给的外卖跟进端口(App 里是 TriggerRuntime + 设置项 [DeliveryFollowup.SETTING_KEY]):开关、建、列、撤。
 * 用户在对话里发起的任务和外卖跟进自己到点的任务里给;子任务、条件检查里不给。
 */
interface DeliveryFollowupPort {
    /** 开关现在开着没有(默认开)。 */
    fun enabled(): Boolean
    /** 改开关并持久化;关掉时一并撤掉所有 `delivery:` 组的计划(removeGroupPrefix),返回撤掉了几条,开时为 0。 */
    fun setEnabled(on: Boolean): Int
    /** 存下一条计划并布置闹钟;同 id 的覆盖(同一单再建一次不会多出来)。 */
    fun schedule(trigger: TriggerDefinition): ai.xianhuang.agent.core.trigger.Scheduled
    /** 本机所有对话里的外卖跟进计划(组名以 `delivery:` 开头)。 */
    fun all(): List<TriggerDefinition>
    /** 撤一条;没有为 false。 */
    fun remove(id: String): Boolean
    /** 撤一组,返回几条。 */
    fun removeGroup(group: String): Int
    /** 本机开着的定时任务一共几个(算限额);数不了为 null。 */
    fun enabledCount(): Int? = null
}
