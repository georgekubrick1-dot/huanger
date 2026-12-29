package ai.xianhuang.agent.confirm

import ai.xianhuang.agent.core.model.takeWhole
import ai.xianhuang.agent.core.general.PriceChange
import ai.xianhuang.agent.core.general.PriceFormat
import java.time.ZoneId
import ai.xianhuang.agent.i18n.tr
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import ai.xianhuang.agent.R
import ai.xianhuang.agent.task.alertQuietly
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction

/**
 * 确认卡片和通知上的文字。字段都是模型写的:只当纯文本用(不解析任何标记);
 * 换行、行分隔符压成空格,去掉控制字符、零宽字符和文字方向控制符;
 * 字段里的「·」和冒号换成别的符号,拼不出假的「· 金额:」一类字段。
 */
object ConfirmationCopy {
    /** 收起时那一行里内容显示的字数。 */
    const val CONTENT_MAX = 60
    /** 展开的卡片和通知里内容最多显示的字数(和申报时的上限一致)。 */
    const val DETAIL_MAX = 200
    /** 确认卡片上的说明:只有花钱的操作要你同意,每次只同意这一次。 */
    val NOTE: String get() = tr(R.string.confirm_note)

    fun actionLabel(action: IrrevAction): String = when (action) {
        IrrevAction.send -> tr(R.string.chat_send)
        IrrevAction.pay -> tr(R.string.confirm_pay)
        IrrevAction.delete -> tr(R.string.confirm_delete)
        IrrevAction.order -> tr(R.string.confirm_order)
        IrrevAction.submit -> tr(R.string.confirm_submit)
        IrrevAction.other -> tr(R.string.confirm_other)
    }

    /**
     * 这一次要同意的事叫什么(XH2-010):检测器把「取消订单」和叫车都归成 order,卡片上不能一律写「下单」。
     * 内容或对象里说的是取消就写「取消订单」,是打车就写「叫车」,其余按种类。
     */
    fun actionLabel(r: ConfirmationRequest): String = when {
        isCall(r) -> tr(R.string.confirm_action_call)
        (r.action == IrrevAction.other || r.action == IrrevAction.delete) &&
            (CANCEL.containsMatchIn(r.content) || CANCEL.containsMatchIn(r.target)) -> tr(R.string.confirm_cancel_order)
        r.action != IrrevAction.order -> actionLabel(r.action)
        CANCEL.containsMatchIn(r.content) || CANCEL.containsMatchIn(r.target) -> tr(R.string.confirm_cancel_order)
        RIDE.containsMatchIn(r.content) || RIDE.containsMatchIn(r.target) -> tr(R.string.confirm_ride)
        else -> actionLabel(r.action)
    }

    private val CANCEL = Regex("取消|撤销|退单|cancel", RegexOption.IGNORE_CASE)
    private val RIDE = Regex("打车|叫车|快车|专车|出租车|网约车|顺风车|拼车|特惠|一口价|上车")

    fun title(r: ConfirmationRequest) = tr(R.string.confirm_title, actionLabel(r))

    /**
     * 卡片底下那行说明:取消订单、删除这类不花钱的,不说「花钱」(0.7.0.3 r1:取消卡写「花钱的操作每次都要你同意」,和「取消不产生费用」矛盾)。
     */
    fun note(r: ConfirmationRequest): String = when {
        isCall(r) -> tr(R.string.calls_confirm_note)
        r.action == IrrevAction.pay || r.action == IrrevAction.order && !isCancel(r) -> NOTE
        isCancel(r) -> tr(R.string.confirm_note_cancel)
        r.action == IrrevAction.delete && !ai.xianhuang.agent.core.gate.FieldEdit.declared(r.action, r.target, r.content) -> tr(R.string.confirm_note_delete)
        else -> NOTE
    }

    /** AI 电话的拨号确认(见 [ai.xianhuang.agent.core.cap.calls.CALL_CONFIRM_APP]):对象是要拨的号码。 */
    fun isCall(r: ConfirmationRequest) = r.app == ai.xianhuang.agent.core.cap.calls.CALL_CONFIRM_APP

    private fun isCancel(r: ConfirmationRequest) = CANCEL.containsMatchIn(r.content) || CANCEL.containsMatchIn(r.target)

    /** 收起的一行:「在 <App 名> · 对象:<对谁> · 内容:<前 60 字> · 金额:<多少>」;空的字段不写。 */
    fun body(r: ConfirmationRequest, appName: String): String = fields(r, appName, CONTENT_MAX).joinToString(" · ")

    /** 展开的卡片和通知大字:一行一个字段,内容显示完整(最多 200 字)。 */
    fun detail(r: ConfirmationRequest, appName: String): String = fields(r, appName, DETAIL_MAX).joinToString("\n")

    /**
     * 对话里「晃儿请你确认」那一问:「<中文动作名> · 在 <App 名> · 对象:… · 内容:… · 金额:…」。
     * 不写动作的枚举名;[appName] 读不到(为 null 或还是包名)时不写 App 这一栏。
     */
    fun question(r: ConfirmationRequest, appName: String?): String =
        (listOf(actionLabel(r)) + fields(r, appName.orEmpty(), DETAIL_MAX)).joinToString(" · ")

    /** 像 com.sdu.didi.psnger 这样的包名(给用户看的字段里不出现)。 */
    fun looksLikePackage(s: String): Boolean = ai.xianhuang.agent.core.tool.PACKAGE_NAME_RE.matches(s.trim())

    private fun fields(r: ConfirmationRequest, appName: String, contentMax: Int): List<String> {
        val content = plain(ai.xianhuang.agent.core.privacy.Pii.maskPhones(r.content)).let { if (it.length > contentMax) it.takeWhole(contentMax) + "…" else it }
        // App 名读不到时调用方会传包名进来:包名不给用户看,这一栏不写
        val app = plain(ai.xianhuang.agent.core.privacy.Pii.maskPhones(appName)).takeIf { it.isNotEmpty() && !looksLikePackage(it) }
        return listOfNotNull(
            app?.let { tr(R.string.confirm_in_app, it) },
            // 拨号确认上的号码不打码:用户要看清拨给谁才能同意(确认过后对话里留下的那一条照常打码)
            plain(if (isCall(r)) r.target else ai.xianhuang.agent.core.privacy.Pii.maskPhones(r.target)).takeIf { it.isNotEmpty() && !looksLikePackage(it) }?.let { tr(R.string.confirm_target, it) },
            content.takeIf { it.isNotEmpty() }?.let { tr(R.string.confirm_content, it) },
            r.amount?.let(::plain)?.takeIf { it.isNotEmpty() }?.let { tr(R.string.payment_amount, it) },
            r.priceChange?.let(::priceChange),
        )
    }

    /** 同一对话里上一轮比过价、这次金额变了:「刚才 16:32 是 26.1,现在 28.8(+2.7)」。 */
    fun priceChange(c: PriceChange, zone: ZoneId = ZoneId.systemDefault()): String =
        tr(R.string.confirm_price_change, PriceFormat.time(c.beforeAt, zone), PriceFormat.number(c.before), PriceFormat.number(c.now), PriceFormat.delta(c.delta))

    private val INVISIBLE = Regex("[\\u061C\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]")
    private val SPACES = Regex("[\\s\\u2028\\u2029\\u0085\\u00A0\\u3000]+")

    private fun plain(s: String) = s.replace(INVISIBLE, "").replace(SPACES, " ")
        .filterNot { Character.isISOControl(it) }
        .replace('·', '/').replace(':', '∶').replace('：', '∶')
        .trim()
}

/** 确认关卡的醒目通知:和接管同一个高优先级频道,按钮「同意」「不同意」。 */
object ConfirmationNotifier {
    /** 通知按钮和卡片按钮带上它,服务据此丢掉点在旧通知、旧卡片上的回答。 */
    const val EXTRA_REQUEST = "confirmation_request"

    /** App 的显示名;读不到(没装、包不可见)时用包名。 */
    fun appLabel(context: Context, packageName: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString().ifBlank { packageName }
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    /** 每次申报一个编号:循环每次申报都新建一个等待状态,同一进程里的服务和界面拿到的是同一个对象。 */
    fun requestKey(state: TaskState.WaitingConfirmation): Int = System.identityHashCode(state)

    /** 按钮 Intent 的 data:每次申报、每个按钮各不相同,系统不会把旧通知上的按钮换成新申报的。 */
    fun intentData(key: Int, approve: Boolean, forTask: Boolean = false) =
        "huanger-confirm://request/$key/" + if (!approve) "decline" else if (forTask) "approve-task" else "approve"

    fun build(
        context: Context, channel: String, state: TaskState.WaitingConfirmation, service: Class<*>, approveAction: String, declineAction: String,
        contentIntent: PendingIntent,
        /** 几个任务同时等确认时各用一段请求码,按钮再带上 [runExtra] 标明是哪个任务的。 */
        codeOffset: Int = 0,
        runExtra: Pair<String, String>? = null,
        /** 照发但不响、不弹横幅(悬浮胶囊正在显示时),见 [alertQuietly]。 */
        quiet: Boolean = false,
        /** 给了、而且这次确认能选「本次任务内都允许」([TaskState.WaitingConfirmation.taskWide])时多一个按钮。 */
        approveTaskAction: String? = null,
    ): Notification {
        val r = state.request
        val key = requestKey(state)
        val app = appLabel(context, r.app)
        fun button(title: Int, action: String, approve: Boolean, code: Int, forTask: Boolean = false): Notification.Action {
            val pi = PendingIntent.getService(
                context, code + codeOffset,
                Intent(context, service).setAction(action).setData(Uri.parse(intentData(key, approve, forTask))).putExtra(EXTRA_REQUEST, key)
                    .apply { runExtra?.let { (k, v) -> putExtra(k, v) } },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT,
            )
            return Notification.Action.Builder(null, context.getString(title), pi).apply {
                // 锁屏上点「同意」要先解锁
                if (approve && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAuthenticationRequired(true)
            }.build()
        }
        // 锁屏上只露出要同意哪一类操作,对象和内容解锁后才看得到
        val public = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ConfirmationCopy.title(r))
            .setContentText(context.getString(R.string.confirmation_locked_hint))
            .build()
        return Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ConfirmationCopy.title(r))
            .setContentText(ConfirmationCopy.body(r, app))
            .setStyle(Notification.BigTextStyle().bigText(ConfirmationCopy.detail(r, app)))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .addAction(button(R.string.action_approve, approveAction, true, 20))
            .apply { if (state.taskWide && approveTaskAction != null) addAction(button(R.string.confirm_allow_task, approveTaskAction, true, 22, forTask = true)) }
            .addAction(button(R.string.action_decline, declineAction, false, 21))
            .apply { if (quiet) alertQuietly() }
            .build()
    }
}
