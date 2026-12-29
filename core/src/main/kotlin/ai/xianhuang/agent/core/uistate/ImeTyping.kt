package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.prompt.Feedback

/**
 * 输入法通道(N12,0.7.3.9):无障碍直接写、剪贴板粘贴、按键都没把字打进去(读回比对不一致)时,
 * 经输入法的输入连接把字交给编辑器(commitText),再从同一个连接读回核对。
 *
 * 两条路(见 docs/decisions/0067-打不进的输入框走输入法通道.md):
 * - [Route.A11Y]:安卓 13 起无障碍服务自己就有输入法能力(无障碍配置里的 flagInputMethodEditor),不换输入法、不要用户另外授权;
 * - [Route.SWITCH]:安卓 11、12 用 App 自带的「晃儿代打」输入法:先记下用户原来的输入法、切过去打字、打完切回,
 *   要用户先在系统设置里启用它;没启用就如实说([Route.NOT_ENABLED]),不卡住、不强制。
 *
 * 只在晃儿代打的这一下工作:不读、不记用户自己打的字;读回只读这次要写的那个框。
 * 这里是纯判断和写入步骤,安卓那边只提供 [EditorLink]。
 */
object ImeTyping {

    /** 原来的打字结果之后要不要、怎样用输入法通道。 */
    enum class Need {
        /** 不用:已经打进去、或不能再写一次(可能已经写进去、是密码框、被拦下)。 */
        NONE,
        /** 确实没打进去:经输入法写。 */
        TYPE,
        /** 发出去了但核实不了:先经输入法读回;已经是要的字就算一致,不是才写(只在替换时)。 */
        CHECK,
    }

    /**
     * 「确实没打进去」的失败原因:前后读回或屏上的字核对过没变,或输入在发出之前就没发出去。
     * 停止类(dispatch_*)、看不见的编辑框(editor_not_visible)、按键可能已到(key_input_unconfirmed)不在里面。
     */
    private val NOT_TYPED = setOf("no_focus", "not_editable", "point_not_typed", "input_not_sent", "paste_unavailable")

    /** 追加输入时只认「什么都没发出去」的:发出去过的追加再写一次可能重复。 */
    private val NOTHING_SENT = setOf("input_not_sent", "paste_unavailable")

    fun need(result: ActionResult, replace: Boolean): Need = when (result) {
        is ActionResult.Failed -> when {
            result.reason !in NOT_TYPED -> Need.NONE
            replace || result.reason in NOTHING_SENT -> Need.TYPE
            else -> Need.NONE
        }
        is ActionResult.Ok -> when {
            result.secret || !replace -> Need.NONE
            // 点开了别的 App、切走了:不在这里写
            result.appSwitched != null || result.opened != null -> Need.NONE
            result.verification == Verification.MISMATCH -> Need.TYPE
            result.verification == Verification.UNKNOWN -> Need.CHECK
            else -> Need.NONE
        }
    }

    /** 走哪条输入法路。 */
    enum class Route {
        /** 无障碍自带的输入法能力(安卓 13 起)。 */
        A11Y,
        /** 切到「晃儿代打」输入法(安卓 11 起,用户已启用)。 */
        SWITCH,
        /** 要用「晃儿代打」,但用户还没在系统设置里启用。 */
        NOT_ENABLED,
        /** 用不了输入法通道:输入法没在服务晃儿正操作的那块屏(晃儿平时的屏不抢主屏焦点,输入法连不上它),或安卓 10、包里没带。 */
        UNAVAILABLE,
    }

    /**
     * [sdk] 安卓版本;[a11yIme] 无障碍的输入法能力在(系统认了配置里的标志);
     * [ownImeDeclared] 包里带着「晃儿代打」(商店包不带);[ownImeEnabled] 用户已在系统设置里启用它;
     * [servesTarget] 系统输入法此刻服务的正是晃儿正操作的那块屏(它是最上层焦点屏,如前台模式的主屏)。
     * 不是时一律 UNAVAILABLE:不给模型加话、不引导用户启用「晃儿代打」,安卓 11/12 也不切输入法。
     */
    fun route(sdk: Int, a11yIme: Boolean, ownImeDeclared: Boolean, ownImeEnabled: Boolean, servesTarget: Boolean): Route = when {
        !servesTarget -> Route.UNAVAILABLE
        sdk >= A11Y_IME_SDK && a11yIme -> Route.A11Y
        sdk < SWITCH_SDK || !ownImeDeclared -> Route.UNAVAILABLE
        ownImeEnabled -> Route.SWITCH
        else -> Route.NOT_ENABLED
    }

    /** 编辑器给出的一段字:[offset] 是 [text] 第一个字在框里的位置,选区是框里的绝对位置。 */
    data class Surrounding(val text: String, val selStart: Int, val selEnd: Int, val offset: Int = 0)

    /** 安卓那边的输入连接:无障碍输入法的连接或「晃儿代打」的连接。 */
    interface EditorLink {
        /** 当前编辑器所属的包;没有编辑器为 null。 */
        val packageName: String?
        /** 当前编辑器是密码类输入框。 */
        val password: Boolean
        /** 编辑器在晃儿正操作的那块屏、目标窗口上(不是用户主屏上同一个 App 的框);读、写之前都核对。 */
        fun onTarget(): Boolean
        /** 读框里的字(只在代打的这一下、只读这个框);读不到为 null。 */
        fun read(): Surrounding?
        fun select(start: Int, end: Int): Boolean
        fun selectAll(): Boolean
        fun commit(text: String): Boolean
        /** 交出之后等编辑器处理完(输入连接是异步的)。 */
        fun settle() {}
    }

    /** 经输入法写的结果。 */
    sealed interface Outcome {
        /** 写了;[verification] 是从输入连接读回的核对(读不到为 UNKNOWN),[readback] 是不一致时读到的字。 */
        data class Typed(val verification: Verification, val readback: String? = null) : Outcome
        /** 框里本来就是要的字(上一种方式其实打进去了),没再写。 */
        data object AlreadyThere : Outcome
        /** 输入法连着的不是目标 App 的框(多半是用户自己在用的 App),没写。 */
        data class WrongEditor(val packageName: String?) : Outcome
        /** 当前框是密码框,这条路不写。 */
        data object Password : Outcome
        /** 没有编辑器连着输入法(框没拿到焦点)。 */
        data object NoEditor : Outcome
        /** 只核对、读不回:照原样交出,不再写。 */
        data object Unread : Outcome
    }

    /**
     * 在 [link] 上写 [text]:先核对编辑器是目标 App([expectedPackage])的、不是密码框;
     * 替换时读得到框里的字就选中全部再交出,读不到用「全选」再交出;追加时在光标处交出。
     * [check] 为 true(原来的结果核实不了)时读得到且已是要的字就不写,读不到就不写。
     */
    fun write(link: EditorLink, expectedPackage: String?, text: String, replace: Boolean, check: Boolean = false): Outcome {
        val pkg = link.packageName ?: return Outcome.NoEditor
        if (expectedPackage == null || pkg != expectedPackage || !link.onTarget()) return Outcome.WrongEditor(pkg)
        if (link.password) return Outcome.Password
        val before = link.read()
        if (check) {
            if (before == null) return Outcome.Unread
            if (same(before.text, text)) return Outcome.AlreadyThere
        } else if (replace && before != null && same(before.text, text)) {
            return Outcome.AlreadyThere
        }
        if (replace) {
            val selected = if (before != null) {
                if (before.text.isEmpty()) true else link.select(before.offset, before.offset + before.text.length)
            } else link.selectAll()
            if (!selected) link.selectAll()
        }
        if (link.packageName != pkg || !link.onTarget()) return Outcome.WrongEditor(link.packageName)
        if (!link.commit(text)) return Outcome.Typed(Verification.UNKNOWN)
        link.settle()
        val after = link.read() ?: return Outcome.Typed(Verification.UNKNOWN)
        val typed = when {
            replace -> same(after.text, text)
            // 追加:光标不一定在末尾,认「多出来的正好是这段字、而且字在里面」
            else -> key(after.text).contains(key(text)) &&
                key(after.text).length == key(before?.text.orEmpty()).length + key(text).length
        }
        return if (typed) {
            Outcome.Typed(Verification.MATCH)
        } else {
            Outcome.Typed(Verification.MISMATCH, after.text)
        }
    }

    /** 不计空白比对(编辑器可能自己加空格、换行)。 */
    internal fun same(a: String, b: String): Boolean = key(a) == key(b)

    private fun key(s: String): String = normText(s)

    /**
     * 合成交给模型的结果:写成了换成写成的结果;没写成照原样交出原来的结果,只在提示后面补一句为什么输入法通道也没写。
     * [guideFirst]:第一次遇到「晃儿代打」没启用(要告诉用户怎么启用);之后只简短说没启用。
     */
    fun merge(original: ActionResult, route: Route, outcome: Outcome?, guideFirst: Boolean = false): ActionResult {
        val note: String? = when (route) {
            Route.NOT_ENABLED -> Feedback[if (guideFirst) "type.ime_off_guide" else "type.ime_off"]
            Route.UNAVAILABLE -> null
            else -> when (outcome) {
                is Outcome.Typed -> return ActionResult.Ok(
                    changed = true,
                    verification = outcome.verification,
                    readback = outcome.readback,
                    hint = Feedback["type.ime_typed"],
                )
                Outcome.AlreadyThere -> return when (original) {
                    is ActionResult.Ok -> original.copy(verification = Verification.MATCH, readback = null, hint = Feedback["type.ime_typed"])
                    is ActionResult.Failed -> ActionResult.Ok(changed = true, verification = Verification.MATCH, hint = Feedback["type.ime_typed"])
                }
                is Outcome.WrongEditor, Outcome.NoEditor -> Feedback["type.ime_no_editor"]
                Outcome.Password, Outcome.Unread, null -> null
            }
        }
        if (note == null) return original
        return when (original) {
            is ActionResult.Failed -> original.copy(hint = listOfNotNull(original.hint, note).joinToString(" "))
            is ActionResult.Ok -> original.copy(hint = listOfNotNull(original.hint, note).joinToString(" "))
        }
    }

    /** 一次输入法通道的尝试:走的路、写的结果([route] 不是能写的路时为 null)、是不是第一次要引导用户启用。 */
    data class Attempt(val route: Route, val outcome: Outcome?, val guideFirst: Boolean = false)

    /**
     * 回退顺序:先走原来的打字([typed]:无障碍直接写 → 粘贴 → 按键),
     * 只有原来的结果确实没打进去([need] 不是 NONE)才走输入法通道([viaIme]),最后合成交给模型的结果。
     * [viaIme] 返回 null(屏不在、页面不许、没有目标 App)时照原样交出原来的结果。
     */
    suspend fun withFallback(
        replace: Boolean,
        typed: suspend () -> ActionResult,
        viaIme: suspend (Need) -> Attempt?,
    ): ActionResult {
        val first = typed()
        val need = need(first, replace)
        if (need == Need.NONE) return first
        val attempt = viaIme(need) ?: return first
        return merge(first, attempt.route, attempt.outcome, attempt.guideFirst)
    }

    /** 无障碍服务自带输入法能力的最低安卓版本(API 33,安卓 13)。 */
    const val A11Y_IME_SDK = 33
    /** 无障碍服务能切换输入法的最低安卓版本(API 30,安卓 11)。 */
    const val SWITCH_SDK = 30
}

/**
 * 切到「晃儿代打」之前记下的用户原来的输入法;打完切回、确认切回后清掉。
 * 进程被杀、任务中断没切回时,下次启动(无障碍连上)或「晃儿代打」自己被叫起来时据此切回。
 */
object ImeRestore {
    sealed interface Decision {
        /** 不用动:没有记录,或用户已经自己换成了别的输入法;清掉记录。 */
        data object Clear : Decision
        /** 切回 [imeId]。 */
        data class SwitchTo(val imeId: String) : Decision
    }

    /**
     * [saved] 记下的原输入法,[current] 系统当前的默认输入法,[ours] 晃儿代打的 id,[enabled] 已启用的输入法。
     * 当前不是晃儿代打:用户或系统已经换走了,不再动。原输入法已被停用(卸了、关了)时换成第一个启用着的别的输入法。
     */
    fun decide(saved: String?, current: String?, ours: String, enabled: List<String>): Decision {
        if (saved == null || current != ours) return Decision.Clear
        if (saved != ours && saved in enabled) return Decision.SwitchTo(saved)
        val other = enabled.firstOrNull { it != ours } ?: return Decision.Clear
        return Decision.SwitchTo(other)
    }
}

/**
 * 切到「晃儿代打」打字、打完切回的步骤([ImeTyping.Route.SWITCH])。先落盘记下原输入法再切;
 * 不论打字成没成、有没有抛异常(任务被停),都切回原输入法,确认切回了才清掉记录,没确认留给 [recover]。
 */
object ImeSwitch {
    /** 安卓那边的输入法开关和记录。 */
    interface Port {
        /** 系统当前的默认输入法 id。 */
        fun current(): String?
        /** 已启用的输入法 id。 */
        fun enabled(): List<String>
        fun switchTo(id: String): Boolean
        /** 等系统当前输入法变成 [id];到时限还不是为 false。 */
        fun awaitCurrent(id: String): Boolean
        /** 等「晃儿代打」连上编辑器;连不上为 null。 */
        fun awaitLink(): ImeTyping.EditorLink?
        fun saved(): String?
        fun save(id: String)
        fun clear()
        /** 代打会话开着(「晃儿代打」据此知道这次是晃儿在打,不是用户选的)。 */
        fun session(on: Boolean) {}
    }

    /** 这一次切过去前应记下的原输入法:当前就是晃儿代打(上次没切回)时用记录里的,没有就用第一个启用着的别的输入法。 */
    fun originalOf(current: String?, saved: String?, ours: String, enabled: List<String>): String? = when {
        current != null && current != ours -> current
        saved != null && saved != ours -> saved
        else -> enabled.firstOrNull { it != ours }
    }

    fun <T> run(port: Port, ours: String, noLink: T, block: (ImeTyping.EditorLink) -> T): T {
        val original = originalOf(port.current(), port.saved(), ours, port.enabled()) ?: return noLink
        port.save(original)
        port.session(true)
        try {
            if (!port.switchTo(ours) || !port.awaitCurrent(ours)) return noLink
            val link = port.awaitLink() ?: return noLink
            return block(link)
        } finally {
            port.session(false)
            restore(port, ours, original)
        }
    }

    private fun restore(port: Port, ours: String, original: String) {
        if (port.current() != ours) { port.clear(); return }
        if (port.switchTo(original) && port.awaitCurrent(original)) port.clear()
    }

    /** 启动时、无障碍连上时:上次切过去没切回的,按 [ImeRestore.decide] 切回;确认切回才清记录。 */
    fun recover(port: Port, ours: String) {
        when (val d = ImeRestore.decide(port.saved(), port.current(), ours, port.enabled())) {
            ImeRestore.Decision.Clear -> if (port.saved() != null) port.clear()
            is ImeRestore.Decision.SwitchTo -> if (port.switchTo(d.imeId) && port.awaitCurrent(d.imeId)) port.clear()
        }
    }
}
