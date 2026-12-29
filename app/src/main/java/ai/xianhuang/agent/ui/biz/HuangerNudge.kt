package ai.xianhuang.agent.ui.biz

/**
 * 业务页底栏晃儿头顶的情境气泡「要{xxx}，按住直接说」(见 docs/dev/hold-to-talk.md)。
 * 这里是纯逻辑:按页面和页面上的内容选 {xxx}([HuangerNudgeRules]),按停留、触摸、冷却定什么时候冒([HuangerNudgeTiming])。
 * 只用端上已有的数据和规则,不调模型。
 */

/** 有底栏的四个业务页。 */
enum class NudgePage { Discover, Plan, Friends, Me }

/** 选文案用到的上下文:页面、此刻的时间,和页面上看得到的内容。没取到的按默认值(空)算。 */
data class NudgeContext(
    val page: NudgePage,
    /** 本地时间的小时 0..23。 */
    val hour: Int,
    /** 周五 17 点以后、周六、周日。 */
    val weekend: Boolean = false,
    /** 发现页当前页签;RN 发现页报不上来时为 null。 */
    val discoverTab: DiscoverTab? = null,
    /** 日程页:今天还没完成的日程条数。 */
    val agendaToday: Int = 0,
    /** 日程页:待确认的候选(通知里提炼的)条数。 */
    val pendingProposals: Int = 0,
    /** 日程页:记着经期、开着且没隐藏。 */
    val cycleTracked: Boolean = false,
    /** 日程页:经期隐私是「低调」(不在气泡里写「经期」两个字)。 */
    val cycleDiscreet: Boolean = false,
    /** 日程页:今天在经期、预测经期或经前关怀期里。 */
    val cycleSensitiveToday: Boolean = false,
    /** 晃友页:未读条数。 */
    val friendsUnread: Int = 0,
)

object HuangerNudgeRules {
    /** {xxx} 的长度(按字符数,含顿号)。 */
    const val MIN_CHARS = 2
    const val MAX_CHARS = 8

    fun text(phrase: String): String = "要$phrase，按住直接说"

    /** 每个页面全部候选,按优先级从高到低;文档和测试用,选择规则见 [phrase]。 */
    fun candidates(page: NudgePage): List<String> = when (page) {
        NudgePage.Plan -> listOf(PLAN_PROPOSALS, PLAN_CYCLE, PLAN_TODAY, PLAN_DEFAULT)
        NudgePage.Discover -> listOf(DISCOVER_MEAL, DISCOVER_SHOPS, DISCOVER_WEEKEND, DISCOVER_ROUTE, DISCOVER_PEOPLE)
        NudgePage.Friends -> listOf(FRIENDS_UNREAD, FRIENDS_DEFAULT)
        NudgePage.Me -> listOf(ME_DEFAULT)
    }

    /** 按上下文选一条候选;规则从上往下,先命中的用。 */
    fun phrase(c: NudgeContext): String = when (c.page) {
        NudgePage.Plan -> when {
            c.pendingProposals > 0 -> PLAN_PROPOSALS
            c.cycleTracked && !c.cycleDiscreet && c.cycleSensitiveToday -> PLAN_CYCLE
            c.agendaToday > 0 -> PLAN_TODAY
            else -> PLAN_DEFAULT
        }
        NudgePage.Discover -> when (c.discoverTab) {
            DiscoverTab.People -> DISCOVER_PEOPLE
            DiscoverTab.Routes -> if (c.weekend) DISCOVER_WEEKEND else DISCOVER_ROUTE
            DiscoverTab.Shops -> if (mealTime(c.hour)) DISCOVER_MEAL else DISCOVER_SHOPS
            null -> when {
                mealTime(c.hour) -> DISCOVER_MEAL
                c.weekend -> DISCOVER_WEEKEND
                else -> DISCOVER_SHOPS
            }
        }
        NudgePage.Friends -> if (c.friendsUnread > 0) FRIENDS_UNREAD else FRIENDS_DEFAULT
        NudgePage.Me -> ME_DEFAULT
    }

    /** 饭点:10:30 前后到 13 点、17 点到 20 点(按小时算 10..12、17..19)。 */
    fun mealTime(hour: Int): Boolean = hour in 10..12 || hour in 17..19

    const val PLAN_PROPOSALS = "把通知记进日程"
    const val PLAN_CYCLE = "管经期"
    const val PLAN_TODAY = "改日程、加提醒"
    const val PLAN_DEFAULT = "记日程、设提醒"
    const val DISCOVER_MEAL = "找家店吃饭"
    const val DISCOVER_SHOPS = "找附近好店"
    const val DISCOVER_WEEKEND = "排个周末路线"
    const val DISCOVER_ROUTE = "排一条路线"
    const val DISCOVER_PEOPLE = "找个搭子"
    const val FRIENDS_UNREAD = "看看谁找我"
    const val FRIENDS_DEFAULT = "约晃友出去玩"
    const val ME_DEFAULT = "查剩余点数"
}

/**
 * 什么时候冒、冒多久。时间都用同一个单调时钟(毫秒)。
 * 进入一个页面([enteredAt])后,停留满 [DWELL_MS]、离最后一次碰屏幕也满 [DWELL_MS]、手指没按着、没被挡住
 * (弹窗、输入法、窗口没焦点),这次进入还没冒过,离上次在任何页面冒过满 [COOLDOWN_MS] 才冒;冒出 [VISIBLE_MS] 后收起。
 */
object HuangerNudgeTiming {
    const val DWELL_MS = 2_000L
    const val VISIBLE_MS = 5_000L
    const val COOLDOWN_MS = 10 * 60_000L
    /** 界面上隔多久看一次条件满没满足。 */
    const val POLL_MS = 250L

    fun ready(
        now: Long,
        enteredAt: Long,
        lastTouchMs: Long,
        pressing: Boolean,
        blocked: Boolean,
        shownThisVisit: Boolean,
        lastShownAt: Long?,
    ): Boolean = !blocked && !shownThisVisit && !pressing &&
        now - enteredAt >= DWELL_MS &&
        now - lastTouchMs >= DWELL_MS &&
        (lastShownAt == null || now - lastShownAt >= COOLDOWN_MS)

    fun expired(shownAt: Long, now: Long): Boolean = now - shownAt >= VISIBLE_MS
}

/** 全局冷却:上次在任何业务页冒气泡的时刻(进程内有效,重开 App 从头算)。 */
object HuangerNudgeClock {
    @Volatile var lastShownAt: Long? = null
}

/** 从 App 里现有的数据拼出 [NudgeContext](只读本机数据,不联网、不调模型)。 */
object NudgeContexts {
    fun of(
        page: NudgePage,
        now: java.time.ZonedDateTime,
        discoverTab: DiscoverTab? = null,
        agenda: List<ai.xianhuang.agent.core.agenda.AgendaItem> = emptyList(),
        superAgenda: ai.xianhuang.agent.task.SuperAgendaStore.Snapshot? = null,
        friendsUnread: Int = 0,
    ): NudgeContext {
        val zone = now.zone
        val today = now.toLocalDate()
        val agendaToday = agenda.count { item ->
            !item.deleted && !item.status.terminal &&
                item.atMs?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today } == true
        }
        val cycle = superAgenda?.cycle
        val tracked = cycle != null && cycle.enabled && cycle.privacy != ai.xianhuang.agent.core.agenda.CyclePrivacyMode.Hidden &&
            (cycle.records.isNotEmpty() || cycle.externalWindows.isNotEmpty())
        val phase = if (tracked) ai.xianhuang.agent.core.agenda.CycleCalculator.evaluate(cycle!!, today)?.kind else null
        val sensitive = phase == ai.xianhuang.agent.core.agenda.CyclePhaseKind.RecordedPeriod ||
            phase == ai.xianhuang.agent.core.agenda.CyclePhaseKind.PredictedPeriod ||
            phase == ai.xianhuang.agent.core.agenda.CyclePhaseKind.PmsCare
        val dow = now.dayOfWeek
        val weekend = dow == java.time.DayOfWeek.SATURDAY || dow == java.time.DayOfWeek.SUNDAY ||
            (dow == java.time.DayOfWeek.FRIDAY && now.hour >= 17)
        return NudgeContext(
            page = page,
            hour = now.hour,
            weekend = weekend,
            discoverTab = discoverTab,
            agendaToday = agendaToday,
            pendingProposals = superAgenda?.proposals?.count { it.state == ai.xianhuang.agent.core.agenda.ProposalState.Pending } ?: 0,
            cycleTracked = tracked,
            cycleDiscreet = cycle?.privacy == ai.xianhuang.agent.core.agenda.CyclePrivacyMode.Discreet,
            cycleSensitiveToday = sensitive,
            friendsUnread = friendsUnread,
        )
    }
}
