package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.AgendaItem
import ai.xianhuang.agent.core.agenda.AgendaKind
import ai.xianhuang.agent.core.agenda.AgendaStatus
import ai.xianhuang.agent.core.prompt.Feedback
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 先看上下文再办(0.6.18.1,产品原则):接到要地址或城市的任务时,先读 App 里已有的——
 * 手机定位(已有权限时)、安排里的车票酒店行程、记忆里的常住地——推断用户「此刻」和「这件事办的时候」各在哪个城市。
 *
 * 现场:用户说「去上海出差」,安排里有一张杭州→上海的车票,用户此刻不在武汉,晃儿却要把外卖送到记忆里的武汉。
 *
 * 只做纯推断,不弹授权框、不读屏;取数据在 [ai.xianhuang.agent.core.agent.AgentLoop] 开局一次。
 * - 定位(此刻的证据)> 安排里正在住的酒店、已出发的行程 > 记忆里的常住地(只是常住,不代表此刻)。
 * - 定位和安排对不上、或正在路上(出发了还没到),判为拿不准 [Inference.uncertain],由循环先问用户。
 * - 定位、安排都读不到时返回 null:保持原样,不新增权限申请,也不注入任何东西。
 */
object Whereabouts {
    /** 一段行程:从哪到哪、几点出发、几点到(不知道为 null)。 */
    data class Trip(val from: String?, val to: String, val atMs: Long, val endMs: Long?, val title: String)

    /** 一次住宿:在哪个城市、入住到退房。 */
    data class Stay(val city: String, val atMs: Long, val endMs: Long?, val title: String)

    enum class NowSource(val wire: String) { Location("location"), Stay("agenda_stay"), TripArrived("agenda_trip_arrived"), TripUpcoming("agenda_trip_upcoming"), Answer("user_answer") }

    data class Inference(
        /** 推断出的此刻所在城市;拿不准时为 null。 */
        val nowCity: String?,
        val nowSource: NowSource?,
        /** 手机定位解析出的城市(有权限、定位到、解析得出时)。 */
        val locationCity: String?,
        /** 按安排推断的此刻城市(和定位分开记,用来判冲突)。 */
        val agendaCity: String?,
        /** 记忆里的常住地;只作参考,不代表此刻。 */
        val homeCity: String?,
        /** 用户这句话里点名的城市(「去上海出差」「上海天气」)。 */
        val namedCities: List<String>,
        /** 接下来的行程(最近的在前,至多 3 段)。 */
        val upcoming: List<Trip>,
        /** 拿不准此刻在哪:定位和安排对不上,或正在路上。 */
        val uncertain: Boolean,
        /** 拿不准时问用户的候选城市(先定位、后安排)。 */
        val candidates: List<String>,
        /** 这件事要地址或城市(外卖、打车、酒店、天气……)。 */
        val needsPlace: Boolean,
        /** 这件事办的时候用户在哪个城市;拿不准为 null。 */
        val taskCity: String? = null,
        val taskSource: TaskSource? = null,
    )

    /** 这件事要不要地址或城市;不要的不读定位,免得开局多等。 */
    fun needsPlace(words: String): Boolean = PLACE_TASK.containsMatchIn(words)

    /** 用户这句话提到出行(出差、旅行、去某城市)或点名了城市:即便不要地址,也给行程推断。 */
    fun mentionsTravel(words: String): Boolean = TRAVEL.containsMatchIn(words) || cities(words).isNotEmpty()

    /**
     * 推断。[locationAddress] 是定位解析出的地址(没有权限、没定到、解析不出为 null);
     * [agenda] 是安排里所有没删的条目(各对话的都算,车票往往记在别的对话里);[memory] 是记忆条目的正文。
     * 定位、安排里都没有可用的城市时返回 null(保持原样)。
     */
    fun infer(words: String, locationAddress: String?, agenda: List<AgendaItem>, memory: List<String>, nowMs: Long): Inference? {
        val locationCity = locationAddress?.let(::cityOf)
        val live = agenda.filter { !it.deleted && it.status != AgendaStatus.CANCELLED }
        val trips = live.mapNotNull(::trip).filter { nowMs - it.atMs <= WINDOW_PAST_MS && it.atMs - nowMs <= WINDOW_AHEAD_MS }.sortedBy { it.atMs }
        val stays = live.mapNotNull(::stay).filter { it.atMs <= nowMs && (it.endMs ?: (it.atMs + DAY_MS)) > nowMs }
        if (locationCity == null && trips.isEmpty() && stays.isEmpty()) return null

        val departed = trips.filter { it.atMs <= nowMs }
        val ahead = trips.filter { it.atMs > nowMs }
        val last = departed.lastOrNull()
        // 正在路上:出发了还没到(不知道几点到的按出发后 [TRANSIT_MS] 算)
        val inTransit = last != null && nowMs < (last.endMs ?: (last.atMs + TRANSIT_MS))
        val (agendaCity, agendaSource) = when {
            stays.isNotEmpty() -> stays.maxBy { it.atMs }.city to NowSource.Stay
            inTransit -> null to null
            last != null -> last.to to NowSource.TripArrived
            ahead.firstOrNull()?.from != null -> ahead.first().from to NowSource.TripUpcoming
            else -> null to null
        }
        // 定位和安排对不上(定位杭州、按安排该在上海),或正在路上又没有定位:拿不准
        val conflict = locationCity != null && agendaCity != null && !same(locationCity, agendaCity)
        val transitUnknown = inTransit && locationCity == null
        val uncertain = conflict || transitUnknown
        val candidates = if (!uncertain) emptyList() else
            listOfNotNull(locationCity, agendaCity, last?.from.takeIf { inTransit }, last?.to.takeIf { inTransit }).distinct().take(3)
        val nowCity = if (uncertain) null else locationCity ?: agendaCity
        val nowSource = if (uncertain) null else if (locationCity != null) NowSource.Location else agendaSource
        // 这件事办的时候在哪:订酒店、或说了「到了以后」「出差期间」的,按接下来那段行程的目的地;否则就是此刻
        val next = ahead.firstOrNull()
        val (taskCity, taskSource) = when {
            next != null && (LODGING.containsMatchIn(words) || AFTER_ARRIVAL.containsMatchIn(words)) -> next.to to TaskSource.TripDestination
            nowCity != null -> nowCity to TaskSource.Now
            else -> null to null
        }
        return Inference(
            nowCity = nowCity, nowSource = nowSource, locationCity = locationCity, agendaCity = agendaCity,
            homeCity = memory.firstNotNullOfOrNull(::homeCity),
            namedCities = cities(words), upcoming = ahead.take(3), uncertain = uncertain,
            candidates = candidates, needsPlace = needsPlace(words),
            taskCity = taskCity, taskSource = taskSource,
        )
    }

    /** 「这件事办的时候在哪」从哪来。 */
    enum class TaskSource(val wire: String) { Now("now"), TripDestination("trip_destination") }

    /** 开局给模型的那一段;[zone] 写时间用。 */
    fun render(inf: Inference, zone: ZoneId): String {
        val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(zone)
        val lines = mutableListOf<String>()
        inf.locationCity?.let { lines += Feedback.format("whereabouts.location", "city" to it) }
            ?: lines.add(Feedback["whereabouts.location_unknown"])
        inf.agendaCity?.let { lines += Feedback.format("whereabouts.agenda", "city" to it) }
        inf.upcoming.forEach { t ->
            lines += Feedback.format("whereabouts.trip", "title" to t.title, "at" to fmt.format(Instant.ofEpochMilli(t.atMs)),
                "from" to (t.from ?: "?"), "to" to t.to)
        }
        inf.homeCity?.let { lines += Feedback.format("whereabouts.home", "city" to it) }
        if (inf.namedCities.isNotEmpty()) lines += Feedback.format("whereabouts.named", "cities" to inf.namedCities.joinToString("、"))
        lines += when {
            inf.uncertain -> Feedback.format("whereabouts.uncertain", "cities" to inf.candidates.joinToString("、"))
            inf.nowCity != null -> Feedback.format("whereabouts.now", "city" to inf.nowCity, "source" to sourceText(inf.nowSource!!))
            else -> Feedback["whereabouts.now_unknown"]
        }
        if (inf.taskSource == TaskSource.TripDestination && inf.taskCity != null) lines += Feedback.format("whereabouts.task_city", "city" to inf.taskCity)
        lines += Feedback["whereabouts.rule"]
        return lines.joinToString("\n")
    }

    private fun sourceText(s: NowSource): String = when (s) {
        NowSource.Location -> Feedback["whereabouts.source.location"]
        NowSource.Stay -> Feedback["whereabouts.source.agenda_stay"]
        NowSource.TripArrived -> Feedback["whereabouts.source.agenda_trip_arrived"]
        NowSource.TripUpcoming -> Feedback["whereabouts.source.agenda_trip_upcoming"]
        NowSource.Answer -> Feedback["whereabouts.source.user_answer"]
    }

    /** 拿不准时问用户的那一句与选项。 */
    fun question(inf: Inference): Pair<String, List<String>> =
        ai.xianhuang.agent.core.prompt.Prompts.read("body/whereabouts_question.md") to inf.candidates.map { c ->
            when {
                c == inf.locationCity -> Feedback.format("whereabouts.option.location", "city" to c)
                inf.upcoming.any { it.to == c } || c == inf.agendaCity -> Feedback.format("whereabouts.option.agenda", "city" to c)
                else -> c
            }
        }

    /** 用户的回答里认出的城市;认不出为 null(交给模型理解)。 */
    fun answeredCity(answer: String, inf: Inference): String? = inf.candidates.firstOrNull { it in answer } ?: cities(answer).firstOrNull()

    // ---- 解析 ----

    /** 一条安排是不是一段行程:车票、用车,或标题、地点里写着「甲→乙」。 */
    internal fun trip(item: AgendaItem): Trip? {
        val at = item.atMs ?: return null
        val text = listOfNotNull(item.title, item.place, item.note).joinToString(" ")
        ROUTE.find(text)?.let { m ->
            val from = cityOf(m.groupValues[1])
            val to = cityOf(m.groupValues[2]) ?: return@let
            if (from != null && same(from, to)) return@let
            return Trip(from, to, at, item.endMs, item.title)
        }
        // 只写了目的地的车票、机票(「去上海的高铁」)
        if (item.kind == AgendaKind.Ticket || item.kind == AgendaKind.Ride) {
            TO_ONLY.find(text)?.let { m -> cityOf(m.groupValues[1])?.let { return Trip(null, it, at, item.endMs, item.title) } }
        }
        return null
    }

    /** 一条安排是不是住宿:订的酒店、民宿,有城市。 */
    internal fun stay(item: AgendaItem): Stay? {
        val at = item.atMs ?: return null
        val text = listOfNotNull(item.title, item.place, item.merchant).joinToString(" ")
        if (!LODGING.containsMatchIn(text)) return null
        val city = cityOf(item.place.orEmpty()) ?: cityOf(item.title) ?: return null
        return Stay(city, at, item.endMs, item.title)
    }

    /** 记忆里的常住地(「住在武汉」「家在武汉」「常住武汉」「base 武汉」)。 */
    internal fun homeCity(text: String): String? = HOME.find(text)?.let { cityOf(it.groupValues[1]) }

    /** 一段文字里第一个认得出的城市:先按常见城市名(地址里最靠前的那个),再按「××市」。 */
    fun cityOf(text: String): String? {
        val known = CITIES.mapNotNull { c -> text.indexOf(c).takeIf { it >= 0 }?.let { it to c } }
            .sortedWith(compareBy<Pair<Int, String>> { it.first }.thenByDescending { it.second.length }).firstOrNull()?.second
        if (known != null) return known
        return CITY_SUFFIX.find(text)?.groupValues?.get(1)?.takeIf { c -> NOT_CITY.none { c.endsWith(it) } }
    }

    /** 一段文字里点名的城市(按出现先后,不重复)。 */
    fun cities(text: String): List<String> =
        CITIES.mapNotNull { c -> text.indexOf(c).takeIf { it >= 0 }?.let { it to c } }.sortedBy { it.first }.map { it.second }.distinct()

    private fun same(a: String, b: String) = a == b || a.startsWith(b) || b.startsWith(a)

    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 24 * HOUR_MS
    /** 只看前后几天的行程:更早的到达地、更远的出发地都说明不了此刻。 */
    private const val WINDOW_PAST_MS = 7 * DAY_MS
    private const val WINDOW_AHEAD_MS = 7 * DAY_MS
    /** 不知道几点到时,出发后多久算还在路上。 */
    private const val TRANSIT_MS = 3 * HOUR_MS

    /** 常见城市(直辖市、省会、计划单列市和常去的地级市);地址里先认这些。 */
    internal val CITIES = listOf(
        "北京", "上海", "天津", "重庆", "香港", "澳门", "台北",
        "石家庄", "太原", "呼和浩特", "沈阳", "长春", "哈尔滨", "南京", "杭州", "合肥", "福州", "南昌", "济南", "郑州",
        "武汉", "长沙", "广州", "南宁", "海口", "成都", "贵阳", "昆明", "拉萨", "西安", "兰州", "西宁", "银川", "乌鲁木齐",
        "大连", "青岛", "宁波", "厦门", "深圳",
        "苏州", "无锡", "常州", "南通", "扬州", "镇江", "徐州", "温州", "绍兴", "嘉兴", "湖州", "金华", "台州", "义乌",
        "佛山", "东莞", "珠海", "中山", "惠州", "汕头", "三亚", "桂林", "丽江", "大理", "洛阳", "开封", "宜昌", "襄阳",
        "岳阳", "株洲", "湘潭", "张家界", "九江", "景德镇", "赣州", "芜湖", "黄山", "泉州", "漳州", "烟台", "威海", "潍坊",
        "临沂", "淄博", "保定", "唐山", "秦皇岛", "邯郸", "大同", "包头", "鞍山", "吉林", "绵阳", "乐山", "宜宾", "遵义",
        "柳州", "北海", "西双版纳", "咸阳", "宝鸡", "延安", "敦煌", "嘉峪关",
    ).sortedByDescending { it.length }

    private const val CITY_RE = "(?:" + "[\\u4e00-\\u9fa5]{2,8}" + ")"
    // 「杭州→上海」「杭州东-上海虹桥」「杭州 至 上海」「杭州到上海」
    private val ROUTE = Regex("($CITY_RE)\\s*(?:→|->|—>|➔|⇒|－|-|—|至|到)\\s*($CITY_RE)")
    private val TO_ONLY = Regex("(?:去|往|到|飞|赴)($CITY_RE)")
    private val LODGING = Regex("酒店|宾馆|民宿|客栈|旅馆|公寓|入住|(?i)\\bhotel\\b")
    private val CITY_SUFFIX = Regex("([\\u4e00-\\u9fa5]{2,4}?)市")
    private val NOT_CITY = setOf("超", "城", "门", "夜", "菜", "集", "早", "上", "股", "开")
    private val HOME = Regex("(?:住在|家在|常住|定居|居住在|住|base\\s*在?|老家在?|人在)\\s*($CITY_RE)", RegexOption.IGNORE_CASE)

    // 要地址或城市的事
    private val PLACE_TASK = Regex(
        "外卖|点餐|点(?:个|份|杯|一份|一杯)|叫(?:个|辆)?车|打车|网约车|滴滴|快车|专车|代驾|酒店|住宿|民宿|宾馆|天气|下雨|气温|附近|周边|周围|导航|" +
            "快递|寄件|寄个|取件|买菜|超市|跑腿|闪送|送到|送餐|餐厅|饭店|吃什么|吃饭|奶茶|咖啡|电影|演出|景点|门票|地铁|公交|加油站|充电桩|药店|买药|" +
            "(?i)\\b(?:delivery|takeout|taxi|ride|hotel|weather|nearby|restaurant)\\b",
    )
    private val AFTER_ARRIVAL = Regex("到了(?:以后|之后)?|到达(?:后|以后|之后)|落地(?:后|以后)?|下车(?:后|以后)|出差期间|在那边|到那边|到那儿|过去(?:以后|之后)")
    private val TRAVEL = Regex("出差|旅行|旅游|出发|回家|返程|行程|高铁|火车|动车|航班|机票|车票|(?i)\\b(?:trip|travel)\\b")
}
