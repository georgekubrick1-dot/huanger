package ai.xianhuang.agent.core.cap.phone

/**
 * 系统命令在做专门工具做的事(点、滑、按键、打开 App、分享文字)时不执行,只回一句该用哪个工具([refuses]):
 * shell 发的输入不经过 phone_tap 那一套检查(永不点名单、页面规则、下单和付款确认关卡、落点核对),落在哪也不核实。
 * 0.7.2.2 之前是「第一次只提醒、照样执行」:13R 上有一次放行下单的题里 `input -d 543 tap 318 502` 就这样执行了,
 * 那一下如果落在「提交订单」上没有任何关卡,所以改成从第一次起就不执行。查状态、读设置一类的命令不受影响。
 *
 * 打字([Purpose.Type])例外:Flutter/WebView 等自绘界面的隐藏输入框,无障碍节点动作写不进去,只有 shell `input text`
 * 能写;打字本身可回读核对,所以照样执行、每次带一句提醒。手机号来源校验(PhoneSystemCommand 里的 phone_not_from_user)照旧;
 * 命令里带分享文字时按 [Purpose.Share] 算,不执行。
 *
 * 屏号([wrongDisplay]):`input` 不写 `-d` 落在主屏(用户正在用的那块屏;13R 上 `input tap 296 240` 就这样落到了主屏),
 * 所以每一段 `input` 都要写明本任务的副屏(`-d "$HUANGER_DISPLAY_ID"` 或那个屏号),否则整条不执行,打字也一样。
 */
internal object CommandSteer {
    enum class Purpose(val feedbackKey: String) {
        Gesture("system_command.use_tap"), Type("system_command.use_type"), Key("system_command.use_key"), Launch("system_command.use_launch"),
        Share("system_command.use_share"),
    }

    /** [purpose] 的命令不执行:点、滑、按键、启动、分享一律不执行(从第一次起);只有打字([Purpose.Type])照样执行。 */
    fun refuses(purpose: Purpose?): Boolean = purpose != null && purpose != Purpose.Type

    /** 一段 `input` 的开头:直接写、带路径(/system/bin/input)、或经 `cmd input`。 */
    private const val INPUT_HEAD = """(?:^|[;&|(\s'"`])(?:cmd\s+)?(?:\S*/)?input\s+"""
    private const val INPUT_SOURCE = """(?:(?:touchscreen|touchpad|keyboard|mouse|stylus|trackball|dpad|gamepad|joystick|rotaryencoder|touchnavigation)\s+)?"""
    /** 命令里每一段 `input …`:第 1 组是 -d 后面的屏(没写为空),第 2 组是子命令。 */
    private val INPUT = Regex("""$INPUT_HEAD$INPUT_SOURCE(?:-d\s+(\S+)\s+)?([a-z]+)""")
    /** 认得的 input 子命令(别的词,比如 `grep input file`,不算在发输入)。 */
    private val INPUT_SUBS = setOf("tap", "swipe", "draganddrop", "motionevent", "press", "roll", "text", "keyevent", "keycombination", "scroll")
    /** 启动页面、或直接注入原始输入事件(sendevent)、或跑自动化(monkey 不带 -p 是随机点)。 */
    private val LAUNCH = Regex("""(?:^|[;&|(\s'"`])(?:\S*/)?(?:am\s+(?:start|start-activity)\b|cmd\s+activity\s+start(?:-activity)?\b|monkey\b)""")
    private val RAW_EVENTS = Regex("""(?:^|[;&|(\s'"`])(?:\S*/)?sendevent\b""")
    private val GESTURES = setOf("tap", "swipe", "draganddrop", "motionevent", "press", "roll", "scroll")
    /** `-d` 后面写的是本任务副屏的环境变量(带不带引号、花括号都认)。 */
    private val DISPLAY_VAR = Regex("""^["']?\$\{?HUANGER_DISPLAY_ID\}?["']?$""")

    private fun inputs(command: String): List<MatchResult> = INPUT.findAll(command).filter { it.groupValues[2] in INPUT_SUBS }.toList()

    /**
     * 命令里有哪一段 `input` 没落在本任务的副屏上:没写 `-d`、或 `-d` 后面既不是 HUANGER_DISPLAY_ID 也不是 [taskDisplay] 这个屏号。
     * 有就返回 true(整条不执行)。[taskDisplay] 为 null(端口说不出屏号)时只认环境变量的写法。
     */
    fun wrongDisplay(command: String, taskDisplay: Int?): Boolean = inputs(command).any { m ->
        val d = m.groupValues[1]
        d.isEmpty() || !(DISPLAY_VAR.matches(d) || (taskDisplay != null && d.trim('"', '\'').toIntOrNull() == taskDisplay))
    }
    /** 启动的是分享:动作写全(android.intent.action.SEND)或只写 -a SEND。 */
    private val SHARE = Regex("""(?:android\.intent\.action\.SEND|-a\s+["']?SEND)(?![A-Za-z_])""")
    /** 分享的是文件(带 STREAM):分享文字的工具做不了,按一般的启动算。 */
    private const val STREAM = "android.intent.extra.STREAM"

    /**
     * 命令在模仿哪一类专门工具;都不是为 null。分享文字排在最前;打字排在最后:同一条里还带着点、按键或启动的不算打字。
     */
    fun purpose(command: String): Purpose? {
        val subs = inputs(command).map { it.groupValues[2] }.toSet()
        val launches = LAUNCH.containsMatchIn(command)
        return when {
            launches && SHARE.containsMatchIn(command) && STREAM !in command -> Purpose.Share
            // 打字和点、按键、启动写在同一条里:只有整条都是打字才按打字放行,不然打字就成了夹带别的动作的幌子
            subs.any { it in GESTURES } || RAW_EVENTS.containsMatchIn(command) -> Purpose.Gesture
            subs.any { it == "keyevent" || it == "keycombination" } -> Purpose.Key
            launches -> Purpose.Launch
            "text" in subs -> Purpose.Type
            else -> null
        }
    }
}
