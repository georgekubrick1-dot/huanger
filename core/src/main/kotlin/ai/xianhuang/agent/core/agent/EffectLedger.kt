package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * F3/E 的五个开关键(施工图 2.5)。档位走主循环规则登记表(core/rules/LoopRuleRegistry,r-registry),
 * 服务端 `loopRules.rules` 可按键下发 on / shadow / off;登记表默认 shadow:只记录,不改变行为。
 */
object EffectSwitches {
    /** 结果里的 status/evidence/expect 给不给模型看(shadow/off:只进运行记录,模型看到的和以前一样)。 */
    const val STATUS_TEXT = "f3.status_text"
    /** 记账(off:不记;shadow 和 on 一样记,记账本身不改变行为)。 */
    const val LEDGER = "e.ledger"
    /** 交回答前对账:退回一次去读、读不到标「未确认」并附一句(shadow:只记 reconcile_shadow)。 */
    const val RECONCILE = "e.reconcile"
    /** 交还文案由账本生成(B0 只出文案并在 shadow 下记差异,各交还处由 B5 接上)。 */
    const val HANDBACK = "e.handback"
    /** 下线逐场景防误报规则(B5 接;B0 只登记)。 */
    const val RETIRE_SCENE_GUARDS = "e.retire_scene_guards"

    val ALL = listOf(STATUS_TEXT, LEDGER, RECONCILE, HANDBACK, RETIRE_SCENE_GUARDS)
}

/** 一笔写操作期望的效果(施工图 3.1),机器可读;核实是确定性的字符串比对,不调模型。 */
sealed interface EffectExpect {
    /**
     * 动作之后读到的东西里出现 [text](消息气泡、日程标题、订单状态词);[place] 不为空时只认这个 App / 站点里读到的。
     * [clock]:[text] 是一个 24 小时制的时刻(「03:42」),屏上按时刻比([ClockTime]:「凌晨3:42」「3:42 AM」也算出现),不逐字找。
     * 只由记下这笔期望的工具声明(现在只有 phone_set_alarm);不看文字长得像不像时刻——用户打的字、标签、标题正好是「15:30」时照旧逐字比。
     */
    data class Present(val text: String, val place: String? = null, val clock: Boolean = false) : EffectExpect
    /** 在 [place] 的列表页读到、且不含 [text](删掉的消息、闹钟、日程);[list] 不为空时那一屏还得含它,证明读的确实是那张列表。 */
    data class Absent(val text: String, val place: String? = null, val list: String? = null) : EffectExpect
    /** 某一行同时有 [key] 和 [value](设置、滚轮、开关读回)。 */
    data class Value(val key: String, val value: String) : EffectExpect
    /** 本地存储里条目 [id](记忆、日程、定时任务)。 */
    data class StoreId(val store: String, val id: String) : EffectExpect
    /** 读到的东西里出现 [texts] 中任一个(下单、提交、付款后的状态词,只用于核实,不拦截);[place] 同 [Present]。 */
    data class AnyOf(val texts: List<String>, val place: String? = null) : EffectExpect
    /**
     * 一个 [seconds] 秒的计时器在走(phone_set_timer):在 [place] 里读到的剩余时长([ClockTime.remainingSeconds])落在
     * [seconds − 动作之后过了几秒 − [TOLERANCE_S], seconds] 里才算。剩得比设的还多的(别人的 30 分钟计时)、少得不像刚设的
     * (上一题留下、已经走了一会儿的)都不算;动作之后第一次读到的计时剩得比 [seconds] 还多(别的计时在跑),之后读到的还是它也不算。
     * 0.7.3.7 R1 问题 3:荣耀计时页只显示剩余「00:09:58」,以前期望写的是标签,设好了也标「没能确认」。
     */
    data class Countdown(val seconds: Int, val place: String? = null) : EffectExpect {
        companion object {
            /** 读屏、认字比动作晚的那几秒。 */
            const val TOLERANCE_S = 5
        }
    }
    /** 表达不了期望:只能 unconfirmed(会被对账标出)。 */
    data object None : EffectExpect

    fun toJson(kind: EffectKind? = null): JsonObject = buildJsonObject {
        when (this@EffectExpect) {
            is Present -> { put("type", "present"); put("text", text); place?.let { put("place", it) }; if (clock) put("clock", true) }
            is Absent -> { put("type", "absent"); put("text", text); place?.let { put("place", it) }; list?.let { put("list", it) } }
            is Value -> { put("type", "value"); put("key", key); put("value", value) }
            is StoreId -> { put("type", "store_id"); put("store", store); put("id", id) }
            is AnyOf -> { put("type", "any_of"); put("texts", kotlinx.serialization.json.JsonArray(texts.map(::JsonPrimitive))); place?.let { put("place", it) } }
            is Countdown -> { put("type", "countdown"); put("seconds", seconds); place?.let { put("place", it) } }
            None -> put("type", "none")
        }
        kind?.let { put("kind", it.wire) }
    }

    /** 给人和模型看的期望。 */
    fun describe(): String = when (this) {
        is Present -> "出现「$text」"
        is Absent -> "「$text」消失"
        is Value -> "$key = $value"
        is StoreId -> "$store 里有 $id"
        is AnyOf -> "出现" + texts.take(3).joinToString("、") { "「$it」" } + (if (texts.size > 3) "等" else "") + "之一"
        is Countdown -> "计时器剩余不超过 ${span(seconds)}、在走"
        None -> "无法读回"
    }

    companion object {
        /** 工具结果里的 `expect`;没有、写错为 [None]。 */
        fun of(o: JsonObject?): EffectExpect {
            if (o == null) return None
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            return when (s("type")) {
                // clock 只认明写的 true;没有这个字段(以前的记录、别的工具)就是逐字比
                "present" -> s("text")?.let { Present(it, s("place"), o["clock"] == JsonPrimitive(true)) }
                "absent" -> s("text")?.let { Absent(it, s("place"), s("list")) }
                "value" -> s("key")?.let { k -> s("value")?.let { Value(k, it) } }
                "store_id" -> s("store")?.let { st -> s("id")?.let { StoreId(st, it) } }
                "any_of" -> (o["texts"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
                    ?.takeIf { it.isNotEmpty() }?.let { AnyOf(it, s("place")) }
                "countdown" -> s("seconds")?.toIntOrNull()?.takeIf { it > 0 }?.let { Countdown(it, s("place")) }
                else -> null
            } ?: None
        }

        fun kindOf(o: JsonObject?): EffectKind? = EffectKind.ofWire((o?.get("kind") as? JsonPrimitive)?.contentOrNull)

        /** 「10分钟」「1小时30分钟」「45秒」。 */
        fun span(seconds: Int): String = listOfNotNull(
            (seconds / 3600).takeIf { it > 0 }?.let { "${it}小时" },
            (seconds % 3600 / 60).takeIf { it > 0 }?.let { "${it}分钟" },
            (seconds % 60).takeIf { it > 0 }?.let { "${it}秒" },
        ).joinToString("").ifEmpty { "0秒" }

        /** 交给用户亲手做的标记(见 [Effect.byUser]);和 [TARGET]、[AMOUNT] 一样只给账本看,不是期望本身。 */
        const val BY_USER = "byUser"
        /** 工具给账本的对象名(没有 [ai.xianhuang.agent.core.tool.AgentTool.subject] 时用)。 */
        const val TARGET = "target"
        /** 这笔的金额(见 [Effect.amount])。 */
        const val AMOUNT = "amount"

        /** 交给用户亲手做的一笔(hand_to_user 付款):期望表达不了([None]),带上给人看的对象和金额。 */
        fun handed(kind: EffectKind, target: String?, amount: String?): JsonObject = buildJsonObject {
            put("type", "none"); put("kind", kind.wire); put(BY_USER, true)
            target?.takeIf(String::isNotBlank)?.let { put(TARGET, it) }
            amount?.takeIf(String::isNotBlank)?.let { put(AMOUNT, it) }
        }

        fun byUser(o: JsonObject?): Boolean = o?.get(BY_USER) == JsonPrimitive(true)
        fun targetOf(o: JsonObject?): String? = (o?.get(TARGET) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
        fun amountOf(o: JsonObject?): String? = (o?.get(AMOUNT) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    }
}

enum class EffectKind(val wire: String, val label: String) {
    Send("send", "发送"), Delete("delete", "删除"), Order("order", "下单"), Pay("pay", "付款"), Submit("submit", "提交"),
    Set("set", "设置"), Create("create", "新建"), Edit("edit", "修改"), Other("other", "操作"),
    /** 后端业务写操作(保存路线、报名……):对象本身就是动作的中文名(「保存路线「武汉一日」」),不再加动作词。 */
    Service("service", "");

    companion object { fun ofWire(s: String?) = entries.firstOrNull { it.wire == s } }
}

enum class EffectStatus(val wire: String) {
    Dispatched("dispatched"), DoneVerified("done_verified"), Partial("partial"), Failed("failed"),
    Unconfirmed("unconfirmed"), Superseded("superseded");
}

/**
 * 核实证据:[by] = readback | tool_check | store_id | provider | screen_after | later_order;
 * [obsId] 是证据账本里那条读取的编号(工具自核为 null)。
 */
data class EffectEvidence(val by: String, val text: String, val obsId: Int? = null, val atMs: Long = 0) {
    companion object {
        /** 本应用自己的存储按编号查到。 */
        const val STORE_ID = "store_id"
        /** 系统 Provider 直接查回(闹钟的「系统下一个闹钟」、日历提供方逐条返回编号):不经屏幕,交回答前不用再读一次。 */
        const val PROVIDER = "provider"
        /** 交回那一刻屏上按 PaymentResult 判到付款成功(成功那一行 + 金额对上 + 付款 App 或商家 App)。 */
        const val SCREEN_AFTER = "screen_after"
        /** 交给用户付款之后,同一笔订单后来被核实为已付款(订单结果卡核对通过,见 [Effect.provesPaid])。 */
        const val LATER_ORDER = "later_order"
        /**
         * 计时器(phone_set_timer)那一笔:看到别人的计时之后用户答过话(或在先问卡上不允许动它),之后没在那一页上点过,
         * 再读到的还是原来那个计时——用户留着原来的,这次的计时按用户的意思没设(0.7.3.8 回归 N3)。这一笔记 superseded。
         */
        const val USER_KEPT = "user_kept"
    }
}

/**
 * 账本里的一笔(施工图 3.1)。[mark] 是动作前证据账本的位置:只有编号比它大的读取才算动作之后的读回。
 * [finalObsId]:交回答前那一次读回(对账开始之后)命中的读取编号;为 null 表示还没在交回答前再读到过。
 * [byUser]:交给用户亲手做的(hand_to_user 付款):这一笔是用户做的,不是晃儿,给人看时写成「交给你的付款」。
 * [amount]:这笔的金额(交给用户付款时申报的、订单结果卡上的实付),只用来认是不是同一笔订单;没有为 null。
 * [provesPaid]:这一笔核实了就说明订单已经付过款(订单结果卡只在订单页确认已下单 / 已付款后才出,待付款、收银台、支付失败一律拒绝)。
 */
class Effect internal constructor(
    val id: Int, val step: Int, val callId: String, val tool: String, val kind: EffectKind, val target: String,
    val expect: EffectExpect, status: EffectStatus, evidence: EffectEvidence?, val mark: Int, val atMs: Long,
    val byUser: Boolean = false, val amount: String? = null, val provesPaid: Boolean = false,
) {
    @Volatile var status: EffectStatus = status; internal set
    @Volatile var evidence: EffectEvidence? = evidence; internal set
    @Volatile var finalObsId: Int? = null; internal set
    /** 倒计时([EffectExpect.Countdown]):动作之后第一次读到时就在跑、不可能是这次设的那几个计时,各自什么时候走完(毫秒)。 */
    internal var otherTimersEndAt: List<Long>? = null
    /** 倒计时:看到别的计时([otherTimersEndAt] 不空)之后,用户最近一次答话(或在先问卡上不允许)时证据账本的位置;没答过为 null。 */
    internal var answeredAt: Int? = null
    /** 倒计时:本任务在这个时钟 App 里、有别的计时在跑的那一页上点过(先问关卡放行的那一下)。点过就不能算留着原来的。 */
    internal var touched: Boolean = false

    /** 「第 7 步 设置 闹钟 07:30」。 */
    val label: String get() = "第${step}步 $what".trim()

    /**
     * 给人看的这一笔:动作词 + 对象(「设置 闹钟 07:30」「保存路线「武汉一日」」)。交给用户亲手做的写成「交给你的付款 ¥31.5」:
     * 不说成晃儿付的,也不把「请你处理」这种交接说明当对象(0.7.3.7 用户上报:「这一步没能确认:付款 请你处理」)。
     */
    val what: String get() =
        if (byUser) BY_USER + kind.label + target.takeIf(String::isNotBlank)?.let { " $it" }.orEmpty()
        else listOf(kind.label, target).filter(String::isNotBlank).distinct().joinToString(" ")

    fun record() = EffectRecord(id, step, tool, kind.wire, target.take(TARGET_MAX), expect.describe().take(TARGET_MAX), status.wire,
        evidence?.by, evidence?.text?.take(EVIDENCE_MAX), finalObsId != null, byUser)

    companion object {
        const val TARGET_MAX = 80
        const val EVIDENCE_MAX = 200
        /** 交给用户亲手做的那一笔前面的说法。 */
        const val BY_USER = "交给你的"
    }
}

/**
 * 运行记录里的一笔(见 [ai.xianhuang.agent.core.record.RunEvent.Effects]);续跑、判分、回看读它。
 * [byUser]:交给用户亲手做的(见 [Effect.byUser]);旧记录没有这个字段,为 false。
 */
@Serializable
data class EffectRecord(
    val id: Int, val step: Int, val tool: String, val kind: String, val target: String, val expect: String, val status: String,
    val by: String? = null, val evidence: String? = null, val finalRead: Boolean = false, val byUser: Boolean = false,
)

/**
 * 写操作账本(E,施工图第 3 节):每个任务一本,挂在工具上下文上。
 *
 * 核实规则:
 * 1. 只认动作之后的读回:证据账本里编号大于这笔的 [Effect.mark] 的读取(工具事实 [ObsKind.Fact] 不算,输入框回显已由证据账本去掉);
 *    读取离动作不到 [settleMs] 的不算(动作结果附带的那一屏常常还没到最终态,施工图 3.3 的保守参数)。
 * 2. 交回答前要再读一次([closeout] 之后的读取):写完那一刻读回对了也不算最终结论——base137 的「关自动旋转」写完当场读回是对的,
 *    约 14 秒后被系统改回。例外(不用再读):本应用自己的存储按存储编号核实过的([EffectExpect.StoreId] + by=store_id);
 *    工具自核为 done_verified、读回来自系统 Provider 的(by=provider:闹钟、日历这类,0732 E 开评测 alarm-set 每次被白退回一次)。
 *    屏幕点按保存、设置项(Value)等其他写操作照旧要再读。
 * 3. 比不上的不判失败,保持原状态;对账时标成未确认。
 * 4. 比对是确定性的文字比对,不调模型,默认逐字找。只有工具声明了按时刻比的「出现」([EffectExpect.Present.clock],
 *    现在只有 phone_set_alarm 记的「03:42」)才按时刻比([ClockTime]):屏上的「凌晨3:42」「3:42 AM」对得上,
 *    「下午3:42」「13:42」对不上,读不准的写法不算出现。不看期望的文字长得像不像时刻:用户打的字(发消息、短信、分享、网页输入)、
 *    计时器标签、日历标题正好是「15:30」时照旧逐字比,发送失败的检查照旧。
 *    「消失」([EffectExpect.Absent])在逐字找不到之外,期望整段是时刻时屏上还不能有可能是它的写法:只会更难确认,不会更容易。
 *    设置项(Value)、状态词(AnyOf)、存储编号(StoreId)照旧逐字比。
 */
class EffectLedger(private val clock: () -> Long = System::currentTimeMillis, val settleMs: Long = SETTLE_MIN_MS) {
    private val entries = mutableListOf<Effect>()
    private var seq = 0
    /** 对账开始时证据账本的位置;之后的读取才算「交回答前再读一次」。还没开始对账为 null。 */
    @Volatile var closeoutMark: Int? = null
        private set

    val all: List<Effect> get() = synchronized(this) { entries.toList() }
    val isEmpty: Boolean get() = synchronized(this) { entries.isEmpty() }

    /** 最近一次打进普通输入框(不是密码框)的字:之后点「发送」时期望它出现在会话里(B2,施工图 3.1)。 */
    @Volatile var lastTyped: String? = null
        private set

    @Synchronized fun clear() { entries.clear(); seq = 0; closeoutMark = null; lastTyped = null; paidProofsUsed.clear() }

    fun noteTyped(text: String) { text.trim().takeIf { it.isNotEmpty() }?.let { lastTyped = it } }

    /** 取走最近打的那段字(一次发送只对应一段,取走后下一次「发送」不再期望同一段)。 */
    @Synchronized fun takeTyped(): String? = lastTyped.also { lastTyped = null }

    /**
     * 记一笔;[evidence] 是工具自核给的证据(此时 [status] 为 done_verified / partial)。
     * [byUser]、[amount]、[provesPaid] 见 [Effect]。
     */
    @Synchronized fun record(
        step: Int, callId: String, tool: String, kind: EffectKind, target: String, expect: EffectExpect,
        status: EffectStatus, evidence: EffectEvidence?, mark: Int, atMs: Long = clock(),
        byUser: Boolean = false, amount: String? = null, provesPaid: Boolean = false,
    ): Effect = Effect(++seq, step, callId, tool, kind, target, expect, status, evidence, mark, atMs, byUser, amount, provesPaid).also { e ->
        if (settledAtRecord(e)) e.finalObsId = 0
        // 同一工具对同一条(同一存储编号)又做了一次同样的写、也按编号核实过(同一 routeId 又存了一次):只算一笔,后一次取代前一次。
        // 种类不同的(先新建、后删除同一条)各算各的
        if (e.expect is EffectExpect.StoreId && e.status == EffectStatus.DoneVerified) entries
            .filter { it.tool == e.tool && it.kind == e.kind && it.expect == e.expect && it.status == EffectStatus.DoneVerified }
            .forEach { it.status = EffectStatus.Superseded }
        // 同一工具把同一对象的同一项又设成别的值(先限制后台、确认了、再按用户说的改回来):前一笔当时已经读回对了,之后的样子由后一笔说。
        // 不取代的话,交回答前读到的是新值,前一笔就被写成「没能确认」(0.7.3.21 真机:cmd appops set ignore 再改回 allow)
        val value = e.expect as? EffectExpect.Value
        if (value != null && e.status != EffectStatus.Failed) entries
            .filter { it.tool == e.tool && it.kind == e.kind && it.target == e.target && it.status == EffectStatus.DoneVerified }
            .filter { old -> (old.expect as? EffectExpect.Value)?.let { it.key == value.key && it.value != value.value } == true }
            .forEach { it.status = EffectStatus.Superseded }
        entries += e
        settleHandedPays()
    }

    /**
     * 交给用户付款、交回时屏上按 PaymentResult 判到付款成功(成功那一行 + 金额和申报的对上 + 付款 App 或商家 App):
     * 这笔记成已确认([EffectEvidence.SCREEN_AFTER])。付款成功不会被系统改回,不用交回答前再读一次;
     * 订单状态照旧由之后的订单结果卡核对。只认还开着的那笔。
     */
    @Synchronized fun paidOnScreen(e: Effect, evidence: EffectEvidence) {
        if (!e.byUser || e.kind != EffectKind.Pay || !e.open) return
        e.status = EffectStatus.DoneVerified
        e.evidence = evidence
        e.finalObsId = evidence.obsId ?: 0
    }

    /** 付款接管没送到用户手里([callId] 是那次 hand_to_user):这笔付款没有人接手过,从账本里撤掉。返回撤没撤到。 */
    @Synchronized fun withdrawHandedPay(callId: String): Boolean =
        entries.removeAll { it.callId == callId && it.byUser && it.kind == EffectKind.Pay && it.status == EffectStatus.Dispatched }

    /**
     * 桌面上删掉的东西(见 [ai.xianhuang.agent.core.uistate.LauncherItem]):删除那一下之后读到同一页的正常桌面、原来的位置上已经没有它,
     * [callIds] 这几笔还开着的删除(长按菜单的「移除」和紧跟的确认框是同一件事的两笔)记成已确认([EffectEvidence.SCREEN_AFTER])。
     * 同一页上有同名的另一个时按文字读回核不了,所以按位置核;删掉的东西不会自己回来,不用交回答前再读一次。返回确认了几笔。
     */
    @Synchronized fun goneOnScreen(callIds: Collection<String>, evidence: EffectEvidence): Int {
        val hit = entries.filter { it.callId in callIds && it.kind == EffectKind.Delete && it.open && it.finalObsId == null }
        hit.forEach { e ->
            e.status = EffectStatus.DoneVerified
            e.evidence = evidence
            e.finalObsId = evidence.obsId ?: 0
        }
        return hit.size
    }

    /** 开始对账:记下此刻证据账本的位置(同一个任务只记第一次,退回后再交回答时沿用)。 */
    @Synchronized fun closeout(evidenceMark: Int) { if (closeoutMark == null) closeoutMark = evidenceMark }

    /** 证据账本里新记下的一条读取(已去掉输入框回显):核实还没核实的,交回答前再读到的记为最终读回。 */
    @Synchronized fun noteRead(o: Observation) {
        if (o.kind == ObsKind.Fact || o.kind == ObsKind.UserSaid) return
        for (e in entries) {
            if (e.status != EffectStatus.Dispatched && e.status != EffectStatus.Partial && e.status != EffectStatus.DoneVerified) continue
            if (o.id <= e.mark) continue
            (e.expect as? EffectExpect.Countdown)?.let { x -> if (e.otherTimersEndAt == null) e.otherTimersEndAt = otherTimers(x, o, o.atMs - e.atMs) }
            if (keptOld(e, o)) {
                e.status = EffectStatus.Superseded
                e.evidence = EffectEvidence(EffectEvidence.USER_KEPT, o.text.take(Effect.EVIDENCE_MAX), o.id, o.atMs)
                e.finalObsId = o.id
                continue
            }
            if (o.atMs - e.atMs < settleMs) continue
            if (!matches(e.expect, o, o.atMs - e.atMs, e.otherTimersEndAt.orEmpty())) continue
            if (e.status != EffectStatus.DoneVerified) {
                e.status = EffectStatus.DoneVerified
                e.evidence = EffectEvidence("readback", o.text.take(Effect.EVIDENCE_MAX), o.id, o.atMs)
            }
            val close = closeoutMark
            // 设置类(Value)读回要在交回答前再读一次(base137 自动旋转被系统改回);出现/消失类(消息气泡、删掉的闹钟)
            // 过了稳定期在动作之后读到就算最终读回(B5:「发消息读到气泡不退回」,8b93 第 12 轮没读到才退回)
            if (close != null && o.id > close || e.expect !is EffectExpect.Value) e.finalObsId = o.id
        }
        settleHandedPays()
    }

    /**
     * 用户留着原来的计时(见 [EffectEvidence.USER_KEPT]):这一笔是还没读到的倒计时,看到别的计时之后用户答过话、之后没在那一页上点过,
     * 这一屏在那个时钟 App 里、是答话之后读的,屏上有和当初看到的那个走完时刻对得上的计时([TIMER_SAME_MS] 内),没有像这次设的。
     * 不看用户答的是什么字:答的是「换掉」而模型没去换,判分看得到答话和屏(见 RunJudge.said),账本只说旧的还在、本任务没碰它。
     */
    private fun keptOld(e: Effect, o: Observation): Boolean {
        val x = e.expect as? EffectExpect.Countdown ?: return false
        if (e.status == EffectStatus.DoneVerified || e.touched || o.kind != ObsKind.Read) return false
        val answered = e.answeredAt ?: return false
        if (o.id <= answered || (x.place != null && o.where != x.place)) return false
        val others = e.otherTimersEndAt.orEmpty().takeIf { it.isNotEmpty() } ?: return false
        if (matches(x, o, o.atMs - e.atMs, others)) return false
        return ClockTime.remainingSeconds(o.text).any { r -> others.any { kotlin.math.abs(o.atMs + r * 1000L - it) <= TIMER_SAME_MS } }
    }

    /**
     * 用户答了话(ask_user;[obsId] 是那一刻证据账本的位置,用户说的不进账本),或在先问卡上不允许动 [place] 里在跑的计时:
     * 已经看到别的计时、还没读到这次计时的那几笔记下答话的位置(见 [keptOld])。[place] 为 null 时不分 App。
     */
    @Synchronized fun noteUserAnswer(obsId: Int, place: String? = null) {
        for (e in entries) {
            val x = e.expect as? EffectExpect.Countdown ?: continue
            if (place != null && x.place != place) continue
            if (e.otherTimersEndAt.isNullOrEmpty() || e.status == EffectStatus.DoneVerified) continue
            e.answeredAt = obsId
        }
    }

    /**
     * 先问关卡放行了在 [place] 里、有别的计时在跑的那一页上的一下点按:这几笔不再能算留着原来的;
     * 已经按留着记下的重新打开,按这次设的照常读回。
     */
    @Synchronized fun noteTimerTouched(place: String?) {
        for (e in entries) {
            val x = e.expect as? EffectExpect.Countdown ?: continue
            if (place != null && x.place != null && x.place != place) continue
            e.touched = true
            if (e.status == EffectStatus.Superseded && e.evidence?.by == EffectEvidence.USER_KEPT) {
                e.status = EffectStatus.Dispatched; e.evidence = null; e.finalObsId = null
            }
        }
    }

    /**
     * 先问关卡用(0.7.3.8 回归 N3):本任务用 phone_set_timer 交给 [place] 的计时之外,[text] 里有一个在跑的计时(剩余大于 0)时
     * 返回它的剩余秒数;没有、或本任务没往 [place] 交过计时为 null。像这次设的(剩余落在刚设的区间里,和当初看到的别的计时对不上)不算。
     */
    @Synchronized fun foreignTimer(place: String, text: String, atMs: Long = clock()): Int? {
        val mine = entries.filter { e -> (e.expect as? EffectExpect.Countdown)?.place == place && e.status != EffectStatus.Failed }
        if (mine.isEmpty()) return null
        return ClockTime.remainingSeconds(text).firstOrNull { r ->
            r > 0 && mine.none { e ->
                val x = e.expect as EffectExpect.Countdown
                val low = x.seconds - (atMs - e.atMs + 999) / 1000 - EffectExpect.Countdown.TOLERANCE_S
                r in low..x.seconds && e.otherTimersEndAt.orEmpty().none { kotlin.math.abs(atMs + r * 1000L - it) <= TIMER_SAME_MS }
            }
        }
    }

    /** 本任务交给 [place] 的计时里,有看到别的计时之后用户答过话的(见 [noteUserAnswer])。 */
    @Synchronized fun timerAnswered(place: String): Boolean =
        entries.any { e -> (e.expect as? EffectExpect.Countdown)?.place == place && e.answeredAt != null }

    /** 已经拿来确认过某笔交还付款的订单核实(一张卡只算一笔订单)。 */
    private val paidProofsUsed = mutableSetOf<Int>()

    /**
     * 交给用户付款的那几笔([Effect.byUser],期望表达不了):本任务后来有说明这笔订单已经付过款的核实——[Effect.provesPaid] 的那一笔
     * (订单结果卡)核实过、且交回答前读到过——就记成已确认,证据写那次核对([EffectEvidence.LATER_ORDER])。
     * 0.7.3.7 用户上报(小米饿了么):交给用户付款后,第 52 步订单结果卡读回「商家正在备餐」,判分、看屏都是办成,
     * 这笔交还付款却一直未确认,整个任务被降成 unverified。
     *
     * 同一笔订单怎么认(只用结构化的东西,不看词):那笔核实在这次交出之后;两边都有金额时金额相等的优先,
     * 金额对不上的不算这一笔;有一边没有金额时,只认这次交出之后、下一次交出付款之前的那笔。
     * 没有后续核实的照旧(对账时未确认);订单页显示待付款、支付失败时订单结果卡本身就不出,也就没有这笔核实。
     */
    private fun settleHandedPays() {
        val handed = entries.filter { it.byUser && it.kind == EffectKind.Pay && it.open && it.finalObsId == null }
        if (handed.isEmpty()) return
        val proofs = entries.filter { it.provesPaid && it.status == EffectStatus.DoneVerified && it.finalObsId != null && it.id !in paidProofsUsed }
        if (proofs.isEmpty()) return
        for (h in handed) {
            val next = entries.firstOrNull { it.id > h.id && it.byUser && it.kind == EffectKind.Pay }?.id ?: Int.MAX_VALUE
            val later = proofs.filter { it.id > h.id && it.id !in paidProofsUsed }
            val p = later.firstOrNull { sameAmount(h, it) == true } ?: later.firstOrNull { it.id < next && sameAmount(h, it) == null } ?: continue
            paidProofsUsed += p.id
            h.status = EffectStatus.DoneVerified
            h.evidence = EffectEvidence(EffectEvidence.LATER_ORDER, "${p.label}:${p.expect.describe()}".take(Effect.EVIDENCE_MAX),
                p.finalObsId?.takeIf { it > 0 }, p.evidence?.atMs ?: p.atMs)
            h.finalObsId = p.finalObsId
        }
    }

    /** 两笔的金额是不是同一个数:都写得出数时 true / false,有一边没有为 null。 */
    private fun sameAmount(a: Effect, b: Effect): Boolean? {
        val x = a.amount?.let(ai.xianhuang.agent.core.action.PaymentResult::amountOf) ?: return null
        val y = b.amount?.let(ai.xianhuang.agent.core.action.PaymentResult::amountOf) ?: return null
        return x.compareTo(y) == 0
    }

    /** 有没有这几类的写操作(下单、删除……)。 */
    fun has(vararg kinds: EffectKind): Boolean = all.any { it.kind in kinds }
    /** 这几个工具记下的写操作。 */
    fun byTool(vararg tools: String): List<Effect> = all.filter { it.tool in tools }
    /** 收尾时还没确认、没做成的有几笔(界面计数、子任务学路书用)。 */
    fun openCount(): Int = all.count { it.status != EffectStatus.Superseded && !(it.status == EffectStatus.DoneVerified && it.finalObsId != null) }

    /** 做了、期望能读回、却还没在交回答前读到的(对账要退回去读的)。 */
    fun unsettled(): List<Effect> = all.filter { it.expect != EffectExpect.None && it.open && it.finalObsId == null }
    /** 期望表达不了的:不退回,直接未确认。 */
    fun noExpect(): List<Effect> = all.filter { it.expect == EffectExpect.None && it.open && it.finalObsId == null }
    fun failed(): List<Effect> = all.filter { it.status == EffectStatus.Failed }
    fun confirmed(): List<Effect> = all.filter { it.status == EffectStatus.DoneVerified && it.finalObsId != null }

    @Synchronized fun markUnconfirmed(items: List<Effect>) { items.forEach { it.status = EffectStatus.Unconfirmed } }

    fun records(): List<EffectRecord> = all.map(Effect::record)

    /** 退回时给模型的事实提醒:只列对象和期望,不给措辞指令。 */
    fun reminder(items: List<Effect>): String =
        "These writes have not been read back since you started answering (a read right after the write is not the final state): " +
            items.joinToString("; ") { "${it.label} — expected ${it.expect.describe()}" } + ". Check the current state before answering."

    /** 对账后追加在回答末尾的一句(由账本生成,不改模型正文)。没有要说的为 null。 */
    fun appendix(unconfirmed: List<Effect>, failed: List<Effect>): String? {
        val parts = listOfNotNull(
            unconfirmed.takeIf { it.isNotEmpty() }?.let { l -> "这一步没能确认:" + listed(l) },
            failed.takeIf { it.isNotEmpty() }?.let { l -> "没做成:" + listed(l) },
        )
        return if (parts.isEmpty()) null else "(" + parts.joinToString(";") + "。)"
    }

    /** 交还文案(施工图 3.5,格式固定);[stoppedAt] 是停在哪(当前 App / 页面 / 第 N 步)。 */
    fun handback(stoppedAt: String): String {
        val l = all
        fun line(head: String, xs: List<Effect>) = "$head:" + listed(xs).ifEmpty { "无" }
        return listOf(
            line("已做成并确认", l.filter { it.status == EffectStatus.DoneVerified && it.finalObsId != null }),
            line("已经做了但没能确认", l.filter { it.open && it.finalObsId == null || it.status == EffectStatus.Unconfirmed }),
            line("没做成", l.filter { it.status == EffectStatus.Failed }),
            "停在:$stoppedAt",
        ).joinToString("\n")
    }

    private val Effect.open: Boolean
        get() = status == EffectStatus.Dispatched || status == EffectStatus.Partial || status == EffectStatus.DoneVerified

    /** 记账时就算最终读回的:自存储按编号核实过的,或系统 Provider 自核过的(都要求工具结果本身是 done_verified)。 */
    private fun settledAtRecord(e: Effect) = e.status == EffectStatus.DoneVerified && when (e.evidence?.by) {
        EffectEvidence.STORE_ID -> e.expect is EffectExpect.StoreId
        EffectEvidence.PROVIDER -> e.expect != EffectExpect.None
        else -> false
    }

    companion object {
        /** 列出的几笔最多写几处,多的合并成「等 N 处」(0732:同一次保存路线刷了几十次,结尾列了几十条)。 */
        const val MAX_LISTED = 3

        /** 同一动作同一对象(种类 + 对象)只算一处,留最后一次那一笔。 */
        fun distinct(items: List<Effect>): List<Effect> = items.groupBy { it.what }.values.map { it.last() }.sortedBy { it.id }

        /** 「设置 闹钟 07:30、保存路线「武汉一日」」;去重后超过 [MAX_LISTED] 处写「A、B、C 等 N 处」。 */
        fun listed(items: List<Effect>): String = capped(distinct(items).map { it.what }).joinToString("、")

        /**
         * 写成一句话时用:超过 [MAX_LISTED] 条只留前几条,最后一条后面接「等 N 处」(N 是总数)。
         * 只在拼句子的地方用一次;交给界面的清单([EffectGate.After.unconfirmed])不在这里合并,界面按自己的语言合并。
         */
        fun capped(names: List<String>): List<String> =
            if (names.size <= MAX_LISTED) names
            else names.take(MAX_LISTED).let { it.dropLast(1) + (it.last() + " 等 ${names.size} 处") }

        /** 动作结束后多久读到的才算读回(真机确认前的保守值,施工图 3.3)。 */
        const val SETTLE_MIN_MS = 2_500L
        /** 期望文字后面这么近出现这些字的不算出现(发送失败的气泡带红叹号、重发)。 */
        private const val FAIL_NEAR = 8
        private val SEND_FAILED = Regex("发送失败|重发|未发送|[!!]")
        private val WS = Regex("\\s+")
        private fun norm(s: String) = s.replace(WS, "")

        /**
         * 动作之后第一次在 [x] 的地方读到走着的计时(稳定期里的也算)时,不可能是这次设的那几个什么时候走完:剩得比设的还多的,
         * 和剩得比「设的 − 动作之后过了几秒 − [EffectExpect.Countdown.TOLERANCE_S]」还少的(别人设的、快走完的,0.7.3.8 回归 N3);
         * 剩 0 的不算在跑。没读到计时为 null(下次再看)。之后读到的剩余和它们走完的时刻对得上([TIMER_SAME_MS] 内)的,是同一个旧计时。
         */
        private fun otherTimers(x: EffectExpect.Countdown, o: Observation, elapsedMs: Long): List<Long>? {
            if (x.place != null && o.where != x.place) return null
            val left = ClockTime.remainingSeconds(o.text).takeIf { it.isNotEmpty() } ?: return null
            val low = x.seconds - (elapsedMs + 999) / 1000 - EffectExpect.Countdown.TOLERANCE_S
            return left.filter { it > x.seconds + EffectExpect.Countdown.TOLERANCE_S || it in 1 until low }.map { o.atMs + it * 1000L }
        }

        /** 两次读到的剩余换算成走完的时刻,差在这么多毫秒内算同一个计时。 */
        private const val TIMER_SAME_MS = 2_000L

        /** [elapsedMs]:读到这一屏时离动作过了多久(倒计时用);[otherTimersEndAt]:见 [otherTimers]。 */
        internal fun matches(x: EffectExpect, o: Observation, elapsedMs: Long = 0, otherTimersEndAt: List<Long> = emptyList()): Boolean {
            val where = o.where
            val text = norm(o.text)
            return when (x) {
                is EffectExpect.Countdown -> {
                    if (x.place != null && where != x.place) return false
                    val low = x.seconds - (elapsedMs + 999) / 1000 - EffectExpect.Countdown.TOLERANCE_S
                    ClockTime.remainingSeconds(o.text).any { r ->
                        r in low..x.seconds && otherTimersEndAt.none { kotlin.math.abs(o.atMs + r * 1000L - it) <= TIMER_SAME_MS }
                    }
                }
                is EffectExpect.Present -> {
                    if (x.place != null && where != x.place) return false
                    // 工具声明了这是一个时刻(phone_set_alarm 的「03:42」):屏上「凌晨3:42」「3:42 AM」这些写法按时刻比,读不准的不算。
                    // 没声明的一律走下面的逐字比(含发送失败检查),哪怕文字正好是「15:30」
                    if (x.clock) ClockTime.expected(x.text)?.let { return ClockTime.shows(o.text, it) }
                    val t = norm(x.text)
                    if (t.isEmpty()) return false
                    var i = text.indexOf(t)
                    while (i >= 0) {
                        val after = text.substring(i + t.length, minOf(text.length, i + t.length + FAIL_NEAR))
                        if (!SEND_FAILED.containsMatchIn(after)) return true
                        i = text.indexOf(t, i + 1)
                    }
                    false
                }
                // 期望整段是一个时刻时,逐字找不到之外,屏上还不能有可能是它的写法(「03:42」删了,屏上还有「凌晨3:42」就不算消失)
                is EffectExpect.Absent -> o.kind == ObsKind.Read && x.place != null && where == x.place &&
                    (x.list == null || norm(x.list) in text) && norm(x.text).let { it.isNotEmpty() && it !in text } &&
                    ClockTime.expected(x.text).let { it == null || !ClockTime.mayShow(o.text, it) }
                is EffectExpect.Value -> o.text.lines().any { l -> norm(l).let { norm(x.key) in it && norm(x.value) in it } }
                is EffectExpect.StoreId -> norm(x.id).let { it.isNotEmpty() && it in text }
                is EffectExpect.AnyOf -> (x.place == null || where == x.place) && x.texts.any { t -> norm(t).let { it.isNotEmpty() && it in text } }
                EffectExpect.None -> false
            }
        }
    }
}
