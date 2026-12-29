package ai.xianhuang.agent.lushu

import android.content.Context
import java.security.MessageDigest

/**
 * 路书授权升到 lushu-v5(0.7.3.9,路书不设步数门槛,短的也自动发到广场,见 [LushuAutoScope])后的重新同意弹窗,每个账号只问一次:
 * 服务端开关 [LushuAutoScope.SWITCH] 开着、已登录、路书分享开着、开了自动分享、还没同意过 lushu-v5、这个账号这一轮没问过,才问。
 * 点「同意」记下 lushu-v5(之后办成的路书不论长短都自动发);点「暂不」只记下问过,自动发布照旧只发旧授权覆盖的
 * (界面 3 步以上、整条 6 步以上),其余在结果下面问。没开自动分享的账号不问:每次分享都是本人看过预览点的,对他们什么都没变。
 *
 * 0.7.3.7 那一轮(lushu-v4)问过、同意过的账号这一轮照样再问(按轮记,见 [ROUND])。在这一版里自己打开自动发布的
 * (设置、我的路书、结果下面三个入口都一样)不再追问:开启确认框(`rb_auto_share_confirm_text`,带「了解更多」)
 * 和设置页说明写的就是 v5 的那几句,点「开启」即记 lushu-v5([enabledAutoShare],路书分享开着时),不弹窗。
 * 只打开「路书分享」总开关、不开自动发布的,照旧记 lushu-v3(`LushuConsent.grant`)。
 */
class LushuReconsent internal constructor(
    private val store: Store,
    private val accountId: () -> String?,
    private val switchOn: () -> Boolean,
    private val sharingOn: () -> Boolean,
    private val autoShareOn: () -> Boolean,
    private val agreed: () -> Boolean,
    private val agree: () -> Unit,
) {
    /** 问过的账号(按账号 id 的摘要记,不落原 id)。 */
    interface Store {
        fun asked(key: String): Boolean
        fun markAsked(key: String)
    }

    private class Prefs(context: Context) : Store {
        private val p = context.getSharedPreferences("lushu-reconsent", Context.MODE_PRIVATE)
        override fun asked(key: String) = p.getBoolean(key, false)
        override fun markAsked(key: String) { p.edit().putBoolean(key, true).apply() }
    }

    constructor(context: Context, accountId: () -> String?, switchOn: () -> Boolean, sharingOn: () -> Boolean,
        autoShareOn: () -> Boolean, agreed: () -> Boolean, agree: () -> Unit) :
        this(Prefs(context.applicationContext), accountId, switchOn, sharingOn, autoShareOn, agreed, agree)

    /** 现在该不该弹。 */
    fun shouldAsk(): Boolean {
        val id = accountId() ?: return false
        return runCatching { switchOn() }.getOrDefault(false) && sharingOn() && autoShareOn() && !agreed() && !store.asked(keyOf(id))
    }

    /** 点了「同意」。 */
    fun accept() {
        val id = accountId() ?: return
        agree()
        store.markAsked(keyOf(id))
    }

    /** 点了「暂不」或关掉弹窗:这个账号这一轮不再问,自动发布照旧只发旧授权覆盖的。 */
    fun later() {
        val id = accountId() ?: return
        store.markAsked(keyOf(id))
    }

    /**
     * 用户在开启确认框里点了「开启」自动发布(任何入口,请求发出之前调):确认框里的说明就是授权,路书分享开着就记当前版本(lushu-v5);
     * 总开关关着时不替他打开(不记),只是这个账号不再弹窗。
     */
    fun enabledAutoShare() {
        val id = accountId() ?: return
        if (sharingOn()) agree()
        store.markAsked(keyOf(id))
    }

    companion object {
        /** 本机记的轮次:lushu-v5 这一次的弹窗(上一轮是 lushu-v4)。以后再升版本换一个前缀,所有账号重新问。 */
        private const val ROUND = "lushu-v5"

        internal fun keyOf(accountId: String): String = ROUND + ":" +
            MessageDigest.getInstance("SHA-256").digest("reconsent:$accountId".toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}
