package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.account.HuangerAccount
import ai.xianhuang.agent.core.model.ModelSession
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.settings.ModelReadiness
import ai.xianhuang.agent.settings.ProviderStore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * 用闲晃官方模型时,用量一律按点数显示(不写 Token):每天 1000 点,每一轮、每个对话花了多少点。
 * 点数由网关按每次调模型的真实成本算好(按对话会话号记),App 只取回来按每一轮的起止时间分。
 */
object PointsCopy {
    /**
     * 「12 点」「0.4 点」「1,234 点」:不足 10 点留一位小数,多了取整。单位跟界面语言走(英文「12 pts」):
     * 吊顶「消耗 N 点」、运行过程页的小结、顶栏「本对话共 N 点」都用它,原来写死「点」,英文界面成了「Used 4.1 点」(0.7.3.4 小米回归)。
     */
    fun amount(p: Double): String = tr(R.string.points_amount, number(p))

    /** 运行过程页:点数还没从网关取到时的占位(官方模型下不写 Token)。 */
    fun pending(): String = tr(R.string.points_pending)

    fun number(p: Double): String = when {
        p <= 0.0 -> "0"
        p < 10 -> String.format(Locale.ROOT, "%.1f", p).removeSuffix(".0")
        else -> String.format(Locale.ROOT, "%,d", Math.round(p))
    }

    /** 顶栏副标题:「本对话共 36 点」(和按 Token 显示时同一句,只是量换成点数)。 */
    fun conversation(p: Double): String = tr(R.string.chat_conversation_tokens, amount(p))

    /**
     * 侧栏下面那行:新网关给了分桶时写「今天送的剩 300 · 开户送的剩 4,900(12月7日到期)」,会员写「会员到 12月7日 · 本月剩 18,000」;
     * 老网关没有分桶时照旧「今天已用 … · 每天 0 点恢复」。
     */
    fun breakdown(p: ai.xianhuang.agent.account.HuangerPoints, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).let { "${it.monthValue}月${it.dayOfMonth}日" }
        if (p.today == null) return "今天已用 ${number(p.usedToday)} 点 · 每天 0 点恢复"
        val parts = mutableListOf<String>()
        if (p.isMember) parts += "会员到 ${day(p.memberUntil!!)} · 本月剩 ${number(p.member ?: 0.0)}"
        // 后端开了每周点数(ADR 0037):写本周的;每日点数还开着(不是 0)才写今天的
        if (p.weeklyMode) parts += "本周送的剩 ${number(p.weeklyRemaining ?: 0.0)}"
        if (!p.weeklyMode || p.daily > 0 || p.today > 0) parts += "今天送的剩 ${number(p.today)}"
        if ((p.signup ?: 0.0) > 0) parts += "开户送的剩 ${number(p.signup!!)}" + (p.signupExpiresAt?.let { "(${day(it)}到期)" } ?: "")
        return parts.joinToString(" · ")
    }

    /** 侧栏:「今日点数 · 剩 856 / 1000」。 */
    fun remaining(remaining: Double, daily: Double): String = "剩 ${number(remaining)} / ${number(daily)}"

    /**
     * 每一轮花了多少点:把这个对话每次调用(时刻, 点数)按各轮的开始时刻分段,
     * 落在 [第 i 轮开始, 第 i+1 轮开始) 里的算第 i 轮。不知道开始时刻(0)的轮不分。
     */
    fun perTurn(starts: List<Long>, calls: List<Pair<Long, Double>>): List<Double?> {
        val sorted = starts.withIndex().filter { it.value > 0 }.sortedBy { it.value }
        val out = MutableList<Double?>(starts.size) { null }
        for ((k, s) in sorted.withIndex()) {
            val end = sorted.getOrNull(k + 1)?.value ?: Long.MAX_VALUE
            val sum = calls.filter { it.first >= s.value - SKEW_MS && it.first < end - SKEW_MS }.sumOf { it.second }
            if (sum > 0) out[s.index] = sum
        }
        return out
    }

    /**
     * 「运行过程」页上这一次运行花的点数:和对话页每一轮那一行同一个分法([perTurn]),这样两处的数相等,
     * 各轮加起来也就是「本对话共 N 点」。[starts] 是这个对话各轮的开始时刻(`Turn.at`),[turnStart] 是这次运行那一轮的;
     * 那一轮不知道开始时刻(旧记录)时为 null,调用方再按运行的起止时间算。
     */
    fun forTurn(starts: List<Long>, turnStart: Long, calls: List<Pair<Long, Double>>): Double? {
        if (turnStart <= 0) return null
        val all = if (turnStart in starts) starts else starts + turnStart
        return perTurn(all, calls)[all.indexOf(turnStart)] ?: 0.0
    }

    /** 手机和服务器的钟可能差一点:每一轮往前放宽这么多。 */
    private const val SKEW_MS = 2_000L
}

/**
 * 此刻用量按什么单位显示([ModelReadiness.usageUnit]):登录态、模型来源开关、主模型和服务商都是可观察的,
 * 任何一样变了(登录刚恢复、切换模型来源、主模型刚接上)都跟着重算,不只在第一次组合时读一次。
 */
@Composable
fun rememberUsageUnit(): ModelReadiness.UsageUnit {
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    val store = remember { (context.applicationContext as ProviderStore.Owner).providers }
    val user by account.user.collectAsState()
    val own by account.ownModels.collectAsState()
    val roles by store.roles.collectAsState()
    val configs by store.configs.collectAsState()
    val providers by store.providers.collectAsState()
    return remember(user, own, roles, configs, providers) {
        ModelReadiness.usageUnit(user != null, own, HuangerAccountGate.mainIsOfficial(store))
    }
}

/**
 * 这个对话每次调模型花的点数(用量按点数显示时,[unit] 为 [ModelReadiness.UsageUnit.Points]);
 * 不按点数、取不到时为 null。[key] 变了(有一轮结束了)就重取;刚结束的一轮网关可能晚一点才记上,隔一会儿再取一次。
 */
@Composable
fun rememberConversationPoints(conversationId: String?, key: Any?, unit: ModelReadiness.UsageUnit): List<Pair<Long, Double>>? {
    val context = LocalContext.current
    val account = remember { HuangerAccount.get(context) }
    var found by remember(conversationId) { mutableStateOf<List<Pair<Long, Double>>?>(null) }
    LaunchedEffect(conversationId, key, unit) {
        if (conversationId == null || unit != ModelReadiness.UsageUnit.Points) { found = null; return@LaunchedEffect }
        val session = ModelSession.of(conversationId).id
        for (wait in listOf(0L, 1_500L, 4_000L)) {
            delay(wait)
            account.conversationPoints(session)?.let { found = it }
        }
    }
    return found
}

/**
 * 吊顶、顶栏副标题的用量那一段:按点数时只写点数(还没取到写 null,不退回 Token);
 * 只有确实用自己的模型时才写 Token。[points] / [tokens] 用到时才算。
 */
object UsageLabel {
    fun of(unit: ModelReadiness.UsageUnit, points: () -> String?, tokens: () -> String?): String? = when (unit) {
        ModelReadiness.UsageUnit.Points -> points()
        ModelReadiness.UsageUnit.Tokens -> tokens()
        ModelReadiness.UsageUnit.Hidden -> null
    }
}
