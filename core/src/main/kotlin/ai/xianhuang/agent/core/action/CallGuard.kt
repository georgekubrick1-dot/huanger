package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.uistate.ActionTarget
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 电话守卫(0.7.3.5 F-07,荣耀 RKY-AN10 安卓 12 无卡机):一句「给 10086 打个电话」留下 7 次呼出——
 * 拨号盘上按坐标点错键,号码框是 0099、*00599 就点了拨出;通话界面开在用户主屏,晃儿的屏上没变化,
 * 结果里写「多半没点上」,模型就换着法子(拨出键、黄页行、通话记录行)又拨了 5 次 10086;结尾只说「没能打成」。
 *
 * 执行入口([ActionExecutor])按这里的判定做四件事:
 * 1. 号码对不上不拨:用户原话里说了号码,拨出键按下前号码框(读不到号码框时屏上的字)必须就是那个号码;
 * 2. 同一任务同一号码只自动拨一次:拨出键派发过就算拨出过(不看晃儿的屏变没变),再拨先问用户;
 * 3. 拨不出去不拨、不重试:没插卡、飞行模式、无服务按系统读到的状态拦下并说原因;
 * 4. 拨过什么、几次如实记:账本([CallLedger])给模型的结果和给用户的结尾各用一份。
 * 有没有拨出按系统的通话状态、通话记录认([CallProbe]),读不到时按「派发过拨出键」算拨出过。
 * 「拨出键」也包括点一下就拨的那一行(搜索联想、通话记录、联系人详情的号码行,见 [DialRow]),号码按那一行的字比(N-1)。
 */

/** 号码的认法:从用户原话、号码框、屏上的字里取号码并比较。纯函数。 */
object CallNumbers {
    /** 号码里算数的字符;空格、横线、括号、方向标记(通话记录里的 U+202A/U+202C)都不算。 */
    fun normalize(text: String?): String = text.orEmpty().map { if (it == '＋') '+' else it }.filter { it.isDigit() || it == '*' || it == '#' || it == '+' }
        .joinToString("").let { n -> COUNTRY.replace(n, "") }

    private val COUNTRY = Regex("^(?:\\+86|0086)(?=\\d{5,})")
    /** 一段字里像号码的几段(连着的数字,中间可夹空格、横线):至少 [MIN_DIGITS] 位。 */
    private val RUN = Regex("[+＋*#]?\\d(?:[\\d*#]|[ \\-\\u00A0\\u202A-\\u202E\\u2066-\\u2069](?=[\\d*#]))*")
    /** 后面跟着这些字的数字是日期、时刻、金额、件数,不是号码(「12 月 10 号」「9 点」「100 元」)。 */
    private val NOT_NUMBER_AFTER = Regex("^\\s*(?:年|月|日|号(?!码)|点|时|分|秒|元|块|毛|个|次|位|岁|天|周|小时|分钟|楼|层|%|％)")
    const val MIN_DIGITS = 3

    fun same(a: String?, b: String?): Boolean = a != null && b != null && normalize(a).let { it.isNotEmpty() && it == normalize(b) }

    /** 一段字里的号码(归一后)。 */
    fun inText(text: String?): List<String> = RUN.findAll(text.orEmpty()).map { normalize(it.value) }
        .filter { n -> n.count(Char::isDigit) >= MIN_DIGITS }.toList()

    /** 用户原话里说到的号码;没说号码(「给妈妈打个电话」)或不收集原话时为空,这时不比号码。 */
    fun asked(said: List<String>?): Set<String> = said.orEmpty().flatMap { s ->
        RUN.findAll(s).filter { m -> !NOT_NUMBER_AFTER.containsMatchIn(s.substring(m.range.last + 1)) }.map { normalize(it.value) }
    }.filter { n -> n.count(Char::isDigit) >= MIN_DIGITS }.toSet()

    /**
     * 拨号盘的号码框里此刻的号码:resource-id 叫 digits 的输入框(AOSP、荣耀、魅族的拨号盘都是它),
     * 没有时取只装着号码字符的输入框。空着为 "";这一屏没有号码框为 null。
     */
    fun field(screen: ScreenSnapshot?): String? {
        val inputs = screen?.elements?.filter { it.editable && !it.secret } ?: return null
        val box = inputs.firstOrNull { it.resourceId?.substringAfterLast('/')?.substringAfterLast(':') == "digits" }
            ?: inputs.firstOrNull { !it.hint && it.name.isNotBlank() && FIELD_ONLY.matches(it.name) } ?: return null
        return if (box.hint) "" else normalize(box.name)
    }

    private val FIELD_ONLY = Regex("^[\\d\\s*#+＋\\-()\\u202A-\\u202E\\u2066-\\u2069]+$")

    /** 这一屏的字里出现过的号码(元素名、只读文字、[extra] 是读屏认出的字)。 */
    fun onScreen(screen: ScreenSnapshot?, extra: List<String> = emptyList()): Set<String> =
        (screen?.elements.orEmpty().map { it.name } + screen?.readOnlyTexts.orEmpty() + extra).flatMap(::inText).toSet()

    /**
     * 点的那个元素和它同一行(上下各 [ROW_BAND] 屏高之内)的字里的号码:通话记录、黄页结果的一行点了就拨。
     * 行的范围和元素中心都按千分位算(bounds 是千分位,centerY 是像素,0.7.3.7 G7)。
     */
    fun around(screen: ScreenSnapshot?, target: UiElement?): Set<String> {
        if (screen == null || target == null) return emptySet()
        val own = inText(target.name)
        val (top, bottom) = target.bounds.takeIf { it.size == 4 }?.let { it[1] to it[3] } ?: return own.toSet()
        val band = (999 * ROW_BAND).toInt()
        val row = screen.elements.filter { e -> e.midY?.let { it in (top - band)..(bottom + band) } == true }.flatMap { inText(it.name) }
        return (own + row).toSet()
    }

    private const val ROW_BAND = 0.03

    /**
     * 一行字里的号码(通话记录、搜索联想、联系人详情的一行):先去掉日期、时刻(「2025/12/09」「07:48」),
     * 不到 5 位、后面跟着年月日、元、位、次一类的也不算(「356 位联系人」)。
     */
    fun inRow(text: String?): List<String> {
        val t = DATE_TIME.replace(text.orEmpty(), " ")
        return RUN.findAll(t).filter { m -> m.value.count(Char::isDigit) >= 5 || !NOT_NUMBER_AFTER.containsMatchIn(t.substring(m.range.last + 1)) }
            .map { normalize(it.value) }.filter { n -> n.count(Char::isDigit) >= MIN_DIGITS }.toList()
    }

    private val DATE_TIME = Regex("(?<!\\d)(?:(?:19|20)\\d{2}[/.\\-年]\\d{1,2}(?:[/.\\-月]\\d{1,2}日?)?|\\d{1,2}[:：]\\d{2}(?:[:：]\\d{2})?|\\d{1,2}/\\d{1,2})(?!\\d)")

    /** 这一屏像是拨号、通话记录的页面:有拨出键,或包名是电话、联系人、通话界面一类。这类页面上的点按做完后看一眼系统有没有多出呼出。 */
    fun dialerLike(screen: ScreenSnapshot?): Boolean {
        val s = screen ?: return false
        if (dialerPackage(s.packageName)) return true
        return s.elements.any { !it.editable && IrreversibleDetector.isCall(it.name, it.resourceId) }
    }

    /**
     * 按键会拨号(0.7.3.5 补验 r4hn N-5):荣耀拨号盘上按回车就是拨出;通话键、方向键确认(焦点在拨出键上)同理。
     * [key] 是 phone_press_key 的 key(KEYCODE_ENTER、ENTER、66 一类)。只在拨号一类页面上才算([dialerLike] 由调用方看)。
     */
    fun dialKey(key: String?): Boolean = key != null && DIAL_KEY.matches(key.trim())

    /** 系统命令直接拨号:tel: 链接、CALL 意图、注入通话键。不看页面,一律按拨号处理。 */
    fun dialCommand(command: String): Boolean = DIAL_COMMAND.containsMatchIn(command)

    /** [dialCommand] 里 tel: 后面的号码;没有为 null。 */
    fun commandNumber(command: String): String? = TEL_NUMBER.find(command)?.groupValues?.get(1)?.let(::normalize)?.takeIf { it.isNotEmpty() }

    private val DIAL_KEY = Regex("(?i)(?:KEYCODE_)?(?:ENTER|NUMPAD_ENTER|CALL|DPAD_CENTER)|66|160|5|23")
    private val DIAL_COMMAND = Regex("""(?i)\btel:|wtai://wp/mc;|android\.intent\.action\.CALL(?:_PRIVILEGED|_EMERGENCY)?\b|\binput\s+(?:\S+\s+)*?keyevent\s+(?:--\S+\s+)*(?:KEYCODE_CALL|5)\b""")
    private val TEL_NUMBER = Regex("""(?i)tel:(?:%2B|\+)?([0-9][0-9 \-%()]*[0-9])""")

    /** 电话、联系人、通话记录、黄页一类的 App(各厂商拨号盘、联系人、通话界面,MIUI 黄页 com.miui.yellowpage)。 */
    fun dialerPackage(pkg: String?): Boolean = pkg != null && DIALER_PACKAGE.containsMatchIn(pkg)

    /**
     * com.android.dialer、com.google.android.dialer、com.samsung.android.dialer、com.android.contacts(含 MIUI、ColorOS)、
     * com.hihonor.contacts、com.huawei.contacts、com.android.incallui、com.android.server.telecom、com.android.phone、com.miui.yellowpage。
     * 不按 com.miui.* 整个前缀认:那样便签、计算器里带数字的一行也会被当成拨号。
     */
    private val DIALER_PACKAGE = Regex("(?i)dialer|contacts|incallui|telecom|\\.phone$|yellowpage")
    /** 不用卡也能拨的紧急号码:拨不出去的预判不拦它们。 */
    val EMERGENCY = setOf("110", "112", "119", "120", "122", "911")
}

/**
 * 点一下就拨出去的一行(0.7.3.5 N-1,荣耀 RKY-AN10 第二轮 F-07 运行 20261210-074610-quz9x2 第 19 步):拨号盘搜索联想里
 * 「中国移动通信 10086」那一行(com.hihonor.contacts 的 primary_action_view,名字是子节点拼起来的字、不带 resource-id)
 * 点下去系统就拨了;拨出键的认法([IrreversibleDetector.isCall])只认「拨打」一类整词,认不出它,拨号前的检查一样没走。
 * 只在电话 / 联系人 / 黄页一类 App([CallNumbers.dialerPackage])里认,认出的点按按这一行的号码走拨出键同一套检查。算拨号的:
 * - 这一行的字里有号码(3 位以上数字,日期、时刻、人数不算):搜索联想、通话记录、联系人详情的号码行;
 * - 这一行里有拨出图标(拨打 / 呼叫 / Call 开头的描述,call、dial、phone 的 resource-id);
 * - 通话记录的一行:有「已拨电话、未接来电、来电」一类的类型字,另外还有字(只写名字、不写号码的那种)。
 * 拿不准时按拨号算;输入框(号码框、搜索框)、包着输入框的那一块、拨号盘数字键、新建联系人 / 发信息 / 详情 / 搜索一类开头的不算。
 * 点的是一行里的字(不可点)时按落点所在、最小的那块可点的算,点在别处的小按钮(「详情」)只看它自己。
 */
object DialRow {
    /** [numbers] 这一行的号码(归一后;只写名字的通话记录行为空),[label] 这一行的字。 */
    data class Hit(val screen: ScreenSnapshot?, val numbers: List<String>, val label: String) {
        /** 要拨的号码:用户说的号码在这一行里就是它,不然取最长的那个;没有号码为 null。 */
        fun number(wanted: Set<String>): String? =
            numbers.firstOrNull { n -> wanted.any { CallNumbers.same(it, n) } } ?: numbers.maxByOrNull { it.length }

        /** 卡上写的:拨打哪个号码(没号码时写这一行的字)。 */
        val subject: String get() = "拨打 " + (numbers.maxByOrNull { it.length } ?: label.take(SUBJECT_MAX))
    }

    /** 落点有元素时看元素;按坐标点、树里找不到元素时看落点处的 OCR 那一行(只认带号码的)。 */
    fun pressed(
        aim: ActionTarget, aimed: ScreenSnapshot?, fresh: ScreenSnapshot?, targets: List<Pair<ScreenSnapshot, UiElement>>,
    ): Hit? {
        fun num(k: String) = (aim.args[k] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()
        // 落点在数字键上:键盘盖在黄页 / 联想列表上面,读屏树里键盘底下那几行还在,这一下却只会按到键(0.7.3.5 补验,荣耀)
        // 模型瞄的就是数字键(按 ref 点):旧屏上的键挪到新屏上找「落点最小的可点块」会落到键盘底下那一行(键不可点、整块键盘可点),不按那一行认
        if (targets.firstOrNull()?.let { (s, e) -> inDialer(s) && keyOf(s, e) } == true) return null
        // 落点按元素外框的中点算(和 bounds 同一套坐标;centerX / centerY 可能是另一套)
        val point = num("x")?.let { x -> num("y")?.let { y -> x to y } }
            ?: targets.firstOrNull()?.second?.bounds?.takeIf { it.size == 4 }?.let { b -> (b[0] + b[2]) / 2 to (b[1] + b[3]) / 2 }
        if (point != null && listOfNotNull(fresh, aimed).any { s -> inDialer(s) && onKey(s, point.first, point.second) }) return null
        if (targets.isNotEmpty()) return targets.firstNotNullOfOrNull { (s, e) -> of(s, e) }
        val screen = fresh ?: aimed ?: return null
        if (!inDialer(screen)) return null
        val x = num("x") ?: return null
        val y = num("y") ?: return null
        val under = AskFirst.ocrAt(aim.visibleText, x, y)?.text?.trim() ?: return null
        if (NOT_DIAL.containsMatchIn(under)) return null
        val numbers = CallNumbers.inRow(under).ifEmpty { return null }
        return Hit(screen, numbers, under)
    }

    fun of(screen: ScreenSnapshot, target: UiElement): Hit? {
        if (!inDialer(screen) || target.editable) return null
        // 点的就是数字键(或键里的字):键盘盖在黄页上面,不按底下那一行认(和 [onKey] 一样,只是不用落点坐标,按 ref 点的也管)
        if (keyOf(screen, target)) return null
        val row = receiver(screen, target)
        // 拨出键本身由 CallAsk.pressed 认,走号码框那一套
        if (row.editable || row.secret || row.searchField || IrreversibleDetector.isCall(row.name, row.resourceId)) return null
        val inside = screen.elements.filter { it !== row && within(it, row) }
        if (inside.any { it.editable }) return null
        val nested = inside.filter { it.clickable }
        val own = inside.filter { e -> !e.clickable && nested.none { within(e, it) } }.map { it.name.trim() }.filter { it.isNotEmpty() }
        val label = row.name.trim().ifEmpty { own.joinToString(" ") }
        if (NOT_DIAL.containsMatchIn(label) || own.firstOrNull()?.let { NOT_DIAL.containsMatchIn(it) } == true) return null
        val icon = (listOf(row) + nested).any(::callIcon)
        val tokens = (own + label).flatMap { it.split(SEPARATORS) }.filter { it.isNotBlank() }
        val logged = tokens.any { CALL_TYPE.matches(it) } &&
            tokens.any { t -> !CALL_TYPE.matches(t) && !CALL_NOUN.matches(t) && t.any(Char::isLetter) }
        // 号码一个元素一个元素地取(拼起来的名字里「1 2 3」这种数字键会连成一串);这一块里没有别的元素时才看它自己的名字
        val numbers = own.flatMap(CallNumbers::inRow).ifEmpty { inside.filter { !it.editable }.flatMap { CallNumbers.inRow(it.name) } }
            .ifEmpty { if (inside.isEmpty()) CallNumbers.inRow(row.name) else emptyList() }
            .ifEmpty { if (icon || logged) sameLine(screen, row) else emptyList() }.distinct()
        if (numbers.isEmpty() && !icon && !logged) return null
        return Hit(screen, numbers, label)
    }

    /**
     * ([x], [y]) 落在拨号盘的一个数字键上:键是窄的一块(不到屏宽一半),名字是「0, +」「5, JKL」「1」「*」这样以单个键字开头,
     * 或资源 id 是 dialpad 的键(contacts_dialpad_zero_layout、dialpad_key_5 一类;「收起拨号盘 拨打 退格」那一条不算)。
     */
    internal fun onKey(screen: ScreenSnapshot, x: Int, y: Int): Boolean = screen.elements.any { e ->
        val b = e.bounds
        b.size == 4 && x in b[0]..b[2] && y in b[1]..b[3] && isKey(screen, e)
    }

    /** [target] 是数字键,或在一个数字键里(键上的「6」「MNO」这些字)。 */
    internal fun keyOf(screen: ScreenSnapshot, target: UiElement): Boolean =
        isKey(screen, target) || screen.elements.any { k -> k !== target && within(target, k) && isKey(screen, k) }

    private fun isKey(screen: ScreenSnapshot, e: UiElement): Boolean {
        val b = e.bounds
        val wide = screen.elements.maxOfOrNull { it.bounds.getOrNull(2) ?: 0 }?.coerceAtLeast(screen.width) ?: screen.width
        return b.size == 4 && (b[2] - b[0]) * 2 < wide &&
            (KEY_NAME.containsMatchIn(e.name.trim()) || e.resourceId?.let(KEY_ID::containsMatchIn) == true)
    }

    private val KEY_NAME = Regex("""^[0-9*#](?:[,，\s]|$)""")
    private val KEY_ID = Regex("""(?i)dialpad_(?:zero|one|two|three|four|five|six|seven|eight|nine|star|pound|key)|dialpad_key|digit_key""")

    /** 这一屏是手机上电话 / 联系人一类 App 的(网页的「包名」是网址的域名,contacts.google.com 不算)。 */
    internal fun inDialer(screen: ScreenSnapshot): Boolean = screen.web == null && CallNumbers.dialerPackage(screen.packageName)

    /** 点 [target] 时真正接住这一下的:落点(它的中心)所在、最小的那块可点的;没有时是它自己。 */
    internal fun receiver(screen: ScreenSnapshot, target: UiElement): UiElement {
        val b = target.bounds.takeIf { it.size == 4 } ?: return target
        val x = (b[0] + b[2]) / 2
        val y = (b[1] + b[3]) / 2
        return screen.elements.filter { it.clickable && it.bounds.size == 4 && x in it.bounds[0]..it.bounds[2] && y in it.bounds[1]..it.bounds[3] }
            .minByOrNull { area(it) } ?: target
    }

    private fun area(e: UiElement): Long = (e.bounds[2] - e.bounds[0]).toLong() * (e.bounds[3] - e.bounds[1])

    private fun within(e: UiElement, outer: UiElement): Boolean {
        val a = e.bounds
        val o = outer.bounds
        return a.size == 4 && o.size == 4 && a[0] >= o[0] && a[1] >= o[1] && a[2] <= o[2] && a[3] <= o[3]
    }

    /** 和 [row] 在同一行(竖直中心落在它上下之间、高不过它三倍)的字里的号码:只有图标、名字的那一行号码在旁边。 */
    private fun sameLine(screen: ScreenSnapshot, row: UiElement): List<String> {
        val b = row.bounds.takeIf { it.size == 4 } ?: return emptyList()
        val h = b[3] - b[1]
        return screen.elements.filter { e ->
            e !== row && !e.editable && e.bounds.size == 4 && (e.bounds[1] + e.bounds[3]) / 2 in b[1]..b[3] && e.bounds[3] - e.bounds[1] <= h * 3
        }.flatMap { CallNumbers.inRow(it.name) }
    }

    private fun callIcon(e: UiElement): Boolean {
        val n = e.name.trim()
        if (IrreversibleDetector.isCall(n, e.resourceId) || CALL_NAMED.containsMatchIn(n)) return true
        if (n.isNotEmpty()) return false
        val words = e.resourceId?.substringAfterLast('/')?.replace(CAMEL, "$1_$2")?.lowercase()?.split('_', '-', '.') ?: return false
        return words.any { it in CALL_WORDS } && words.none { it in NOT_CALL_WORDS }
    }

    /** 开头是这些的不拨号:新建 / 存联系人、发信息、详情、编辑、搜索、拨号盘收起展开、退格、更多、自己的名片。 */
    private val NOT_DIAL = Regex(
        "^(?:新建|新增|添加|保存|存为|存入|加入|加到|发送|发短信|发信息|短信|信息|消息|编辑|修改|删除|清空|清除|复制|分享|详情|查看|屏蔽|拉黑|" +
            "黑名单|标记|设置|搜索|收起|展开|显示拨号|隐藏拨号|退格|更多|筛选|返回|取消|我的名片|二维码)" +
            "|(?i)^(?:create|new contact|add|save|send|sms|text|message|edit|delete|clear|copy|share|details?|block|settings?|search|more|back|cancel)\\b",
    )
    private val CALL_NAMED = Regex(
        "^(?:拨打|呼叫)(?!转移|等待|限制|设置|记录|保持|中|音|方式)\\S" +
            "|(?i)^(?:call|dial)\\s+(?!(?:forwarding|waiting|barring|settings?|logs?|history|details?|blocking)\\b)\\S",
    )
    private val CAMEL = Regex("([a-z0-9])([A-Z])")
    private val CALL_WORDS = setOf("call", "dial", "phone")
    private val NOT_CALL_WORDS = setOf("log", "logs", "history", "record", "records", "detail", "details", "setting", "settings", "forward",
        "type", "date", "time", "duration", "location", "account", "header", "title", "count", "label", "name", "number", "tab", "filter", "list", "info")
    private val SEPARATORS = Regex("[\\s,，、|·:：()（）\\[\\]]+")
    private val CALL_TYPE = Regex(
        "(?i)已拨电话|已接电话|未接电话|未接来电|已接来电|拒接来电|呼出电话|呼入电话|已拨|已接|未接|已拒接|拒接|来电|去电|呼出|呼入|拨出|" +
            "outgoing|incoming|missed|rejected|declined",
    )
    private val CALL_NOUN = Regex("(?i)电话|通话|calls?|次")
    private const val SUBJECT_MAX = 40
}

/** 系统那边读到的电话状态(内置助手的只读命令,见 [CallProbe.command]);哪一项读不到哪一项为 null。 */
data class CallProbe(
    /** 通话状态:0 空闲,1 响铃,2 通话中 / 正在呼出。 */
    val callState: Int? = null,
    val inService: Boolean? = null,
    val simPresent: Boolean? = null,
    val airplane: Boolean? = null,
    /** 通话记录里 since 之后的呼出;读不到通话记录为 null。 */
    val outgoing: List<Logged>? = null,
) {
    data class Logged(val number: String, val dateMs: Long, val durationSec: Int)

    /** 此刻拨不出去的原因([NO_SIM]、[AIRPLANE]、[NO_SERVICE]);拨得出去或判不出为 null。两项对得上才下结论,宁可放过。 */
    val unavailable: String? get() = when {
        airplane == true && inService != true -> AIRPLANE
        simPresent == false && inService != true -> NO_SIM
        inService == false && simPresent != null -> NO_SERVICE
        else -> null
    }

    companion object {
        const val NO_SIM = "no_sim"
        const val AIRPLANE = "airplane_mode"
        const val NO_SERVICE = "no_service"
        private const val OUTGOING_TYPE = 2

        /** 一条只读命令读齐四样:飞行模式、SIM 卡、通话 / 服务状态、[sinceMs] 之后的通话记录。不启动页面、不改任何东西。 */
        fun command(sinceMs: Long): String =
            "echo '#air'; settings get global airplane_mode_on; echo '#sim'; getprop gsm.sim.state; " +
                "echo '#reg'; dumpsys telephony.registry | grep -E 'mCallState=|mServiceState=' | head -12; " +
                "echo '#log'; content query --uri content://call_log/calls --projection number:type:date:duration --where \"date>=$sinceMs\""

        private val ROW = Regex("number=([^,]*), type=(\\d+), date=(\\d+), duration=(\\d+)")
        private val CALL_STATE = Regex("mCallState=(\\d)")
        private val ABSENT = setOf("ABSENT", "NOT_READY", "UNKNOWN", "")

        fun parse(output: String): CallProbe {
            val parts = HashMap<String, MutableList<String>>()
            var at: String? = null
            for (line in output.lines().map(String::trim)) {
                if (line.startsWith("#")) { at = line; parts.getOrPut(line) { mutableListOf() } } else if (at != null && line.isNotEmpty()) parts.getValue(at) += line
            }
            val air = parts["#air"]?.firstOrNull()?.let { when (it) { "1" -> true; "0" -> false; else -> null } }
            val sim = parts["#sim"]?.firstOrNull()?.split(',')?.map { it.trim().uppercase() }
                ?.let { tokens -> if (tokens.all { it in ABSENT }) (if (tokens.any { it == "ABSENT" }) false else null) else true }
            val reg = parts["#reg"].orEmpty()
            val state = reg.flatMap { l -> CALL_STATE.findAll(l).map { it.groupValues[1].toInt() } }.maxOrNull()
            val service = reg.filter { "mServiceState=" in it }.takeIf { it.isNotEmpty() }?.any { "IN_SERVICE" in it }
            val log = parts["#log"]?.let { lines ->
                val rows = lines.mapNotNull { ROW.find(it) }
                when {
                    rows.isNotEmpty() -> rows.filter { it.groupValues[2].toInt() == OUTGOING_TYPE }
                        .map { Logged(CallNumbers.normalize(it.groupValues[1]), it.groupValues[3].toLong(), it.groupValues[4].toInt()) }
                    lines.any { "No result found" in it } -> emptyList()
                    else -> null
                }
            }
            return CallProbe(state, service, sim, air, log)
        }
    }
}

/**
 * 本任务的电话账本:拨出过哪些号码、各几次、是不是用户要的号码、系统那边的依据。执行入口记,给模型的结果和给用户的结尾读。
 * 主任务和它的工具共用一份([ai.xianhuang.agent.core.tool.ToolContext.calls])。
 */
class CallLedger {
    /**
     * [number] 拨出的号码(读不到为 null);[wrong] 不是用户说的号码;[evidence] 凭什么算拨出过:
     * [KEY] 拨出键派发了、[STATE] 系统通话状态变成通话中、[LOG] 系统通话记录里有这一条;[durationSec] 通话记录里的时长。
     */
    data class Call(val number: String?, val atMs: Long, val wrong: Boolean, val evidence: String, val durationSec: Int? = null)

    private val calls = mutableListOf<Call>()
    private val logged = HashSet<Pair<String, Long>>()
    /** 最近一次因为拨不出去被拦下的原因([CallProbe.NO_SIM] 等);没有为 null。 */
    @Volatile var unavailable: String? = null
    /** 因为号码对不上被拦下的那些号码框内容(没拨出去)。 */
    private val mismatched = LinkedHashSet<String>()
    /** 因为号码对不上没点的那些行([DialRow])里的号码。 */
    private val mismatchedRows = LinkedHashSet<String>()

    val all: List<Call> @Synchronized get() = calls.toList()
    val isEmpty: Boolean @Synchronized get() = calls.isEmpty()

    @Synchronized fun note(call: Call) { calls += call }
    /** 新一轮运行开始:上一轮的不带过来(用户新说的话就是新的要求)。 */
    @Synchronized fun clear() { calls.clear(); logged.clear(); mismatched.clear(); mismatchedRows.clear(); unavailable = null }
    /** [row]:对不上的是点的那一行里的号码,不是号码框。 */
    @Synchronized fun noteMismatch(shown: String, row: Boolean = false) { if (shown.isNotEmpty()) (if (row) mismatchedRows else mismatched) += shown }

    /** 拨出键派发时记的那一笔,事后用系统读到的依据补上(号码、时长)。 */
    @Synchronized fun confirm(atMs: Long, evidence: String, number: String?, durationSec: Int?, wrong: Boolean) {
        val i = calls.indexOfLast { it.atMs == atMs }
        if (i >= 0) calls[i] = calls[i].copy(number = number ?: calls[i].number, evidence = evidence, durationSec = durationSec, wrong = wrong || calls[i].wrong)
    }

    /** 通话记录里的这一条是不是头一回见(同一条不记两次)。 */
    @Synchronized fun firstSeen(l: CallProbe.Logged): Boolean = logged.add(l.number to l.dateMs)

    /** [number] 在本任务里拨出过几次;号码读不到(null)时按拨出过的总数算。 */
    @Synchronized fun times(number: String?): Int =
        if (number == null) calls.size else calls.count { it.number == null || CallNumbers.same(it.number, number) }

    /** 给模型的结果里列的:号码 ×次数。 */
    @Synchronized fun counts(): String = grouped().joinToString(", ") { (n, c, wrong) -> "${n ?: "?"} x$c" + if (wrong) " (not the number asked for)" else "" }

    private fun grouped(): List<Triple<String?, Int, Boolean>> =
        calls.groupBy { it.number }.map { (n, l) -> Triple(n, l.size, l.any { it.wrong }) }

    fun toJson(): JsonArray = JsonArray(all.map { c ->
        buildJsonObject {
            put("number", c.number?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
            put("evidence", c.evidence)
            if (c.wrong) put("notAsked", true)
            c.durationSec?.let { put("durationSec", it) }
        }
    })

    /**
     * 交回答时追加在末尾的一句(给用户看,由账本生成,不改模型正文):拨出过哪些号码、各几次、哪些不是你要的号码、
     * 系统通话记录里没接通的、拨不出去的原因。没拨过也没被拦过、或只照用户说的号码拨了一次为 null。
     */
    @Synchronized fun summary(): String? {
        val parts = mutableListOf<String>()
        val unanswered = calls.isNotEmpty() && calls.all { it.evidence == LOG && it.durationSec == 0 }
        // 只拨了一次、号码对、也没读到没接通:模型的回答已经够了,不重复
        val plain = calls.size == 1 && !calls[0].wrong && !unanswered
        if (calls.isNotEmpty() && !(plain && unavailable == null)) {
            val list = grouped().joinToString("、") { (n, c, wrong) -> "${n ?: "号码没读到"} $c 次" + if (wrong) "(不是你要的号码)" else "" }
            parts += "本次任务一共拨出 ${calls.size} 次电话:$list" + if (unanswered) ";系统通话记录里时长都是 0 秒,没有接通" else ""
        }
        unavailable?.let { parts += "这台手机现在拨不出电话(${reasonText(it)}),${if (calls.isEmpty()) "没有拨" else "之后没有再拨"}" }
        if (calls.isEmpty() && unavailable == null && mismatched.isNotEmpty())
            parts += "号码框里是 ${mismatched.joinToString("、")},和你说的号码对不上,没有拨出"
        if (calls.isEmpty() && unavailable == null && mismatchedRows.isNotEmpty())
            parts += "要点的那一行号码是 ${mismatchedRows.joinToString("、")},和你说的号码对不上,没有点"
        return if (parts.isEmpty()) null else "(电话:" + parts.joinToString(";") + "。)"
    }

    companion object {
        const val KEY = "call_key_dispatched"
        const val STATE = "call_state"
        const val LOG = "call_log"

        fun reasonText(code: String): String = when (code) {
            CallProbe.NO_SIM -> "没有插 SIM 卡"
            CallProbe.AIRPLANE -> "开着飞行模式"
            CallProbe.NO_SERVICE -> "没有信号"
            else -> code
        }
    }
}

/** 电话守卫拦下时交给模型的说明。 */
internal object CallRefusals {
    /** 号码框(或屏上)的号码和用户说的对不上:没拨。 */
    const val NUMBER_MISMATCH = "call_number_mismatch"
    /** 没插卡、飞行模式、无服务:没拨,再拨也一样。 */
    const val UNAVAILABLE = "call_unavailable"
    val CODES = setOf(NUMBER_MISMATCH, UNAVAILABLE)

    fun mismatch(shown: String?, asked: Set<String>): JsonObject = buildJsonObject {
        put("ok", false); put("error", NUMBER_MISMATCH); put("executed", false)
        put("shown", shown ?: "?"); put("asked", JsonArray(asked.map(::JsonPrimitive)))
        put("message", ai.xianhuang.agent.core.prompt.Feedback.format(NUMBER_MISMATCH, "shown" to (shown?.ifEmpty { "(empty)" } ?: "(not readable)"),
            "asked" to asked.joinToString(", ")))
        put("recoverable", true); put("counts_as_failure", false)
    }

    fun unavailable(reason: String, calls: CallLedger): JsonObject = buildJsonObject {
        put("ok", false); put("error", UNAVAILABLE); put("executed", false); put("reason", reason)
        if (!calls.isEmpty) put("callsPlaced", calls.toJson())
        put("message", ai.xianhuang.agent.core.prompt.Feedback.format(UNAVAILABLE, "reason" to reason))
        put("recoverable", false); put("counts_as_failure", false)
    }
}
