package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.action.PhoneFillGuard
import ai.xianhuang.agent.core.tool.Entry
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.EvidenceLog
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.argStr
import ai.xianhuang.agent.core.tool.bool
import ai.xianhuang.agent.core.tool.int
import ai.xianhuang.agent.core.tool.failCode
import ai.xianhuang.agent.core.tool.ok
import ai.xianhuang.agent.core.tool.okObj
import ai.xianhuang.agent.core.tool.str
import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markNotOk
import ai.xianhuang.agent.core.tool.markVerified
import ai.xianhuang.agent.core.tool.errorCode
import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import ai.xianhuang.agent.core.tool.LinkPolicy
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.sessions
import ai.xianhuang.agent.core.uistate.APP_IN_USE_BY_OTHER_TASK
import ai.xianhuang.agent.core.uistate.AppWait
import ai.xianhuang.agent.core.uistate.action
import ai.xianhuang.agent.core.uistate.session

/** 列出、打开手机上的 App:永远作用于手机。 */
internal object ListApps : PhoneTool {
    override val verb = Verb.ListApps
    override val label = "查看已装的 App"
    override val risk = Risk.Read
    override val entry = Entry.Alone
    override val def = ToolDef("phone_list_apps", Prompts.tool("phone_list_apps"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val apps = ctx.phone.screen.listApps()
        if (apps.isEmpty()) return failCode("app_list_unavailable")
        // 也装在分身、工作资料一类的另一份用户里的:每一份单列一项,带上打开它要用的 user
        val copies = ctx.phone.screen.appCopies().groupBy { it.packageName }
        val access = ctx.phone.screen.appAccess.current()
        return ok {
            put("packages", JsonArray(apps.map { JsonPrimitive(it.first) }))
            put("apps", JsonArray(apps.flatMap { (p, l) ->
                listOf(buildJsonObject { put("package", p); put("label", PhoneFillGuard.maskLabel(l)); put("blocked", p in access.blocked); put("screenShareAllowed", p in access.shareAllowed) }) +
                    copies[p].orEmpty().map { c -> buildJsonObject { put("package", p); put("label", PhoneFillGuard.maskLabel(c.label(l))); put("user", c.userId) } }
            }))
        }
    }

    /** 列出的 App 名字不单独作证据,记下来给之后打开 App 的事实用(另一份的名字不记,免得盖掉本来那份的)。 */
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        (r.content["apps"] as? JsonArray)?.forEach { a ->
            val o2 = a as? JsonObject ?: return@forEach
            if ("user" in o2) return@forEach
            val p = (o2["package"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
            (o2["label"] as? JsonPrimitive)?.contentOrNull?.let { log.appLabels[p] = it }
        }
        return emptyList()
    }
}

internal object LaunchApp : PhoneTool {
    override val verb = Verb.LaunchApp
    override val batchable = true
    override val routable = true
    override val label = "打开 App"
    override val risk = Risk.Write
    override val entry = Entry.Opens
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_launch_app", Prompts.tool("phone_launch_app"),
        mapOf(
            "package" to str("Exact package name, e.g. com.example.app."),
            "cold" to bool("Restart the app first (default false)."),
            "user" to int("Only to open another copy of the app (a clone or work-profile copy): the user value of that copy's phone_list_apps entry. Leave out for the main app.", min = 0, max = MAX_USER),
            "wait" to int("Only when another task is using this app: seconds to wait for it to be free, then open it (at most $MAX_WAIT_S). Leave out to get the in-use result at once.", min = 1, max = MAX_WAIT_S),
        ),
        listOf("package"))

    /**
     * F3/E B1:打开到了前台(端口核对过前台包名和分身)为 done_verified;导航不进写操作账本([ledgerFree])。
     * 先拦一次改用比价、没有这一份、等不到的是拒绝(refused);开出来的不是要的那一份是 failed 且已执行。
     */
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val r = launch(a, ctx)
        if (r.content["ok"] != JsonPrimitive(true)) return r.markNotOk(REFUSED, executed = r.errorCode == "copy_not_opened")
        return r.markVerified("screen_after", "前台 " + a.str("package")!!)
    }

    override val ledgerFree = true

    /** 没打开就拦下的(没有执行)。 */
    private val REFUSED = setOf(USE_PARALLEL_COMPARE, USE_PARALLEL_RUN, COPY_NOT_FOUND, WAIT_WOULD_DEADLOCK, WAIT_TIMED_OUT, "invalid_arguments")

    private suspend fun launch(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        val user = a.int("user", 0, MAX_USER)
        val cold = a.bool("cold", false)
        val wait = a.int("wait", 1, MAX_WAIT_S)
        // 用户要在几个 App 之间比价、开局给了多副屏比价:第一次直接开 App 先拦一下,改用 phone_parallel_compare(只拦一次)
        if (ctx.parallelComparePending) {
            ctx.parallelComparePending = false
            return failCode(if (ctx.parallelPendingTool == "phone_parallel_run") USE_PARALLEL_RUN else USE_PARALLEL_COMPARE)
        }
        // 只打开列出过的那几份:不在可用的另一份用户里(私密空间、别人的用户、没装)的一律不碰
        if (user != null && ctx.phone.screen.appCopies().none { it.packageName == p && it.userId == user }) {
            return ctx.action(ActionResult.Failed(COPY_NOT_FOUND))
        }
        // 用户点名要分身、「第二个 X」,却没指定 user 去开主应用:这台手机没有这个 App 的分身时先拦一次,
        // 让模型如实告诉用户、问要不要改用主应用,不静默顶替(0.6.14 K12s S13b:「再用第二个B站」直接开了主 B 站)
        // 0.7.2.12 c-money(M1-20,修法 A):判定只是提示,不再拦。照常打开主应用,结果里附一条「客户端判断,可能有误」的提示,
        // 由模型决定要不要告诉用户、改开分身
        val copyHint = if (user == null && p !in ctx.copyChecked && AppCopyRequest.asked(ctx.config.utterances?.all.orEmpty())) {
            ctx.copyChecked += p
            val copies = ctx.phone.screen.appCopies().filter { it.packageName == p }
            if (copies.isEmpty()) NO_COPY_ON_PHONE else COPY_USER_MISSING
        } else null
        // 换了 App,之前被拒的付款申报就不是这次的了
        ctx.refusedPay = null
        suspend fun open() = if (user != null) ctx.phone.screen.openAppCopy(p, user, cold) else ctx.phone.screen.openApp(p, cold)
        val openStarted = System.nanoTime()
        var opened = open()
        val openMs = (System.nanoTime() - openStarted) / 1_000_000
        // 别的任务正用着、模型要了等:等它放开再开一次;互相等(谁也等不到)、等到时限仍被占着,照实说
        if (wait != null && opened is ActionResult.Failed && opened.reason == APP_IN_USE_BY_OTHER_TASK) {
            when (ctx.phone.screen.awaitAppFree(p, user, wait * 1_000L)) {
                AppWait.Free -> opened = open()
                AppWait.WouldDeadlock -> return failCode(WAIT_WOULD_DEADLOCK)
                AppWait.TimedOut -> return failCode(WAIT_TIMED_OUT)
                AppWait.Unsupported -> Unit
            }
        }
        // 动作确已发生：先保留真实切屏/选择器/主屏记录，再将实例核验失败叠加到结果上。
        val r = ctx.action(opened)
        if (user != null && opened is ActionResult.Ok && opened.profileUser != user) {
            val shown = opened.profileUser?.let { "user $it opened" } ?: "the opened user could not be verified"
            val failure = ctx.action(ActionResult.Failed("copy_not_opened", "Requested user $user, but $shown. Do not continue in an unverified copy."))
            return r.with(content = JsonObject(r.content + failure.content))
        }
        if (r.content["ok"] != JsonPrimitive(true)) return r
        ctx.appOpened = true
        ctx.session.justLaunched()
        val location = if (p == "com.sankuai.meituan" && opened is ActionResult.Ok && opened.chooser == null)
            ai.xianhuang.agent.core.uistate.ThirdPartyLocation.observe(ctx.phone.screen, p, user) else null
        val diagnosed = if (location == null) r else r.with(content = JsonObject(r.content + ("locationDiagnostics" to buildJsonObject {
            put("package", location.packageName); put("user", location.userId)
            put("installed", location.installed.name.lowercase())
            put("fine", location.fine.name.lowercase()); put("coarse", location.coarse.name.lowercase())
            put("systemEnabled", location.systemEnabled.name.lowercase()); put("precision", location.precision)
            put("locationFixVerified", false)
        })))
        val splashStarted = System.nanoTime()
        val skipped = skipSplashAd(ctx, p, opened, diagnosed)
        // 打开一次时间花在哪(只进运行记录):端口打开到前台、等开屏广告;之后附读屏的那部分在 timing 里(0.7.3.8 β P2)
        val phases = buildJsonObject { put("openMs", openMs); put("splashMs", (System.nanoTime() - splashStarted) / 1_000_000) }
        val shown = unreadable(ctx, p, skipped.with(record = JsonObject(skipped.record + (LAUNCH_PHASES to phases))), showsScreenAfter)
        return if (copyHint == null) shown
        else withHint(ToolExecution(JsonObject(shown.content + ("copyHint" to JsonPrimitive(copyHint))), changed = shown.changed, record = shown.record),
            Feedback[if (copyHint == LaunchApp.NO_COPY_ON_PHONE) "copy_hint.no_copy_on_phone" else "copy_hint.copy_user_missing"])
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) =
        o.argStr("package")?.let { p -> (o["user"] as? JsonPrimitive)?.contentOrNull?.let { "$p (user $it)" } ?: p }

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        return listOfNotNull(o.argStr("package")?.let { p ->
            val copy = (o["user"] as? JsonPrimitive)?.contentOrNull?.let { "(另一份,用户 $it)" }.orEmpty()
            Observation(ObsKind.Fact, "$name 打开了 $p$copy" + (log.appLabels[p]?.let { "(App 名字「$it」)" } ?: ""), source = PHONE)
        })
    }

    /** 安卓的用户编号上限(UserHandle.PER_USER_RANGE 以内)。 */
    private const val MAX_USER = 99_999
    /** 等别的任务放开 App 最多等几秒:再长不如先做别的,或告诉用户。 */
    const val MAX_WAIT_S = 180
    const val COPY_NOT_FOUND = "copy_not_found"
    /** 用户要分身,这台手机上这个 App 没有分身:先告诉用户、问要不要用主应用。 */
    const val NO_COPY_ON_PHONE = "no_copy_on_phone"
    /** 用户要分身,这个 App 有分身,打开时却没给 user。 */
    const val COPY_USER_MISSING = "copy_user_missing"
    const val WAIT_WOULD_DEADLOCK = "app_wait_would_deadlock"
    const val WAIT_TIMED_OUT = "app_wait_timed_out"
    const val USE_PARALLEL_COMPARE = "use_parallel_compare"
    const val USE_PARALLEL_RUN = "use_parallel_run"
    /** 运行记录里工具结果上记打开耗时分段的字段名。 */
    const val LAUNCH_PHASES = "launchPhases"
}

/**
 * 任务结束时这个 App 留着还是关掉。默认留着(放回后台,停在做完的那一页,下次接着用),结束时正在出声的关掉;
 * 用户说了要它接着放、或做完就关(临时登录一类)时用它标出来。只记下,此刻什么也不动;同一份 App 再标一次以最后一次为准。
 */
internal object AppAfterTask : PhoneTool {
    override val deferred = true
    override val verb = Verb.AppAfterTask
    override val label = "定下 App 做完后留着还是关掉"
    override val risk = Risk.Write
    override val logged = true
    override val def = ToolDef("phone_app_after_task", Prompts.tool("phone_app_after_task"),
        mapOf(
            "package" to str("Exact package name of the app, e.g. com.example.app."),
            "action" to str("keep: leave it running in the background after the task (even if it is playing sound). close: close it when the task ends.", listOf(KEEP, CLOSE)),
            "reason" to str("Why, in a few words (e.g. the user wants the music to keep playing; a one-time sign-in)."),
            "user" to int("Only for another copy of the app (a clone or work-profile copy): the user value of that copy's phone_list_apps entry. Leave out for the main app.", min = 0, max = MAX_USER),
        ),
        listOf("package", "action", "reason"))

    /** 只是记下,不切换在操作的那块屏。 */
    override fun aimAt(o: JsonObject): String? = null

    private fun mark(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        val action = a.str("action")!!
        if (action != KEEP && action != CLOSE) throw ArgError("action", "must be keep or close")
        val reason = a.str("reason", max = 200)!!.trim()
        val user = a.int("user", 0, MAX_USER)
        val marks = ctx.phone.screen.afterTask ?: return failCode(AFTER_TASK_UNAVAILABLE)
        val previous = marks.mark(p, user, action == KEEP, reason)
        // F3/E B1:只记在本任务的标记表里,记下即生效(tool_check);不进写操作账本([ledgerFree])
        return ToolExecution(okObj {
            put("package", p)
            user?.let { put("user", it) }
            put("action", action)
            previous?.takeIf { it.keep != (action == KEEP) }?.let { put("replaces", if (it.keep) KEEP else CLOSE) }
            put("hint", Feedback[if (action == KEEP) "after_task.keep" else "after_task.close"])
        }).markVerified("tool_check", "$p $action")
    }

    override val ledgerFree = true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        mark(a, ctx).let { if (it.content["ok"] == JsonPrimitive(true)) it else it.markNotOk(setOf(AFTER_TASK_UNAVAILABLE)) }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) =
        listOfNotNull(o.argStr("package"), o.argStr("action")).joinToString(" ").ifEmpty { null }

    const val KEEP = "keep"
    const val CLOSE = "close"
    const val AFTER_TASK_UNAVAILABLE = "after_task_unavailable"
    private const val MAX_USER = 99_999
}

/**
 * 把一段文字分享给一个 App(ACTION_SEND text/plain),在 Huanger 的屏上打开它的分享页:收件人、发出都在那一页上点,
 * 这里不发出任何东西。读不到的界面里打不进字时,经分享把字带进去。
 */
internal object ShareText : PhoneTool {
    override val verb = Verb.ShareText
    override val label = "分享文字到 App"
    override val risk = Risk.Write
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_share_text", Prompts.tool("phone_share_text"),
        mapOf(
            "package" to str("Exact package name of the app to share the text to, e.g. com.example.app."),
            "text" to buildJsonObject { put("type", "string"); put("description", "The text to share, 1-10000 characters."); put("minLength", 1); put("maxLength", 10000) },
        ),
        listOf("package", "text"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        val text = a.str("text", max = 10000)!!
        // 换了 App,之前被拒的付款申报就不是这次的了
        ctx.refusedPay = null
        val r = ctx.action(ctx.phone.screen.shareText(p, text))
        if (r.content["ok"] != JsonPrimitive(true)) return r.markNotOk()
        ctx.appOpened = true
        // 系统先问用哪一个(装了两份、分享页不止一个)时提示已经说了怎么选;到了分享页再说下一步
        val opened = if (r.content["chooser"] != null) r else withHint(r, Feedback["share.opened"])
        // F3/E B1:分享页打开了,发没发出要在目标 App 的会话里读到(期望 send:出现这段字的开头)
        return unreadable(ctx, p, opened, showsScreenAfter).markDispatched(EffectExpect.Present(text.trim().take(SHARE_EXPECT_MAX), p).toJson(EffectKind.Send))
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("package")

    /** 期望里只取分享文字前这么多字:会话里够认出是这一段。 */
    private const val SHARE_EXPECT_MAX = 40

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        return listOfNotNull(o.argStr("package")?.let { p ->
            Observation(ObsKind.Fact, "$name 打开了 $p 的分享页(还没发出)" + (log.appLabels[p]?.let { "(App 名字「$it」)" } ?: ""), source = PHONE)
        })
    }
}

private fun withHint(r: ToolExecution, hint: String): ToolExecution {
    val all = listOfNotNull((r.content["hint"] as? JsonPrimitive)?.content, hint).joinToString(" ")
    return ToolExecution(JsonObject(r.content + ("hint" to JsonPrimitive(all))), changed = r.changed, record = r.record)
}

/**
 * 打开之后先把开屏广告点掉(见 [SplashAdSkipper]),结果里写点了几个,模型拿到的就是广告之后的页面。
 * 系统在问打开哪一个、开到了用户主屏上、被别的窗口盖着时不动。
 */
private suspend fun skipSplashAd(ctx: ToolContext, p: String, opened: ActionResult, r: ToolExecution): ToolExecution {
    val ok = opened as? ActionResult.Ok ?: return r
    if (ok.chooser != null || ok.opened != null || ok.coveredBy != null) return r
    val tapped = SplashAdSkipper.run(ctx.phone.screen, p).tapped
    // 晚来的广告(首页出来之后才弹)交给后台接着盯;点了就把模型手里那屏标成过时
    ctx.phone.splashWatch?.cancel()
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext().minusKey(kotlinx.coroutines.Job) + kotlinx.coroutines.SupervisorJob())
    ctx.phone.splashWatch = SplashAdSkipper.watch(scope, ctx.phone.screen, p) { ctx.sessions[ctx.phone.id]?.movedByHuanger() }
    if (tapped.isEmpty()) return r
    return r.with(content = JsonObject(r.content + ("splashAdSkipped" to JsonPrimitive(tapped.size))))
}

/**
 * 到了前台却读不到窗口(安全窗口、启动画面……):照实说,免得模型以为没打开又去启动。
 * C-6: 当 inlineScreen 开启且工具自带 [showsScreenAfter] 时,紧接着会在 Interfaces.finish() 调用
 * session.withScreen() 轮询最多 8s 再统一计算 readable 与提示,此处不提前用单次 peek() 误写 readable=false。
 */
private suspend fun unreadable(ctx: ToolContext, p: String, r: ToolExecution, showsScreenAfter: Boolean): ToolExecution {
    if (ctx.config.inlineScreen && showsScreenAfter) return r
    var s = ctx.session.peek()
    // 冷启动时新窗口常晚几秒才报上来:在这一步里等它,等到了再看一眼
    if (s?.windowPending == true && ctx.phone.screen.awaitWindow()) s = ctx.session.peek()
    if (s?.unreadableApp != p || s.elements.any { it.meaningful }) return r
    // 无障碍在哪块屏上都读不到窗口:说成闲晃自己的连接问题,不说成这个 App 的窗口特别
    val key = if (s.accessibilityBlind) ai.xianhuang.agent.core.uistate.blindKey(s) else "unreadable_window"
    return withHint(ToolExecution(JsonObject(r.content + ("readable" to JsonPrimitive(false))), changed = r.changed, record = r.record), Feedback.format(key, "app" to p))
}
