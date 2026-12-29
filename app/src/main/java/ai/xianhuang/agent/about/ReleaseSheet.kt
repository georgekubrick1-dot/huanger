package ai.xianhuang.agent.about

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 有人要打开「版本更新」浮层(0.6.17):点了新版本系统通知、点了晃儿通知里「闲晃有新版本」那一条、关于页「检查更新」。
 * 进程内一份,界面根上的 `ReleaseSheetHost` 看着它弹浮层;[close] 收起。
 *
 * [Offer] 是推送带来的版本信息(版本名、简要说明、要不要强更);从晃儿通知进来时只知道版本名。
 * 具体能不能下载、下哪个包仍以检查更新([UpdateChecker])查到的为准,浮层打开时会马上查一次。
 */
object ReleaseSheet {
    data class Offer(
        val versionName: String,
        val versionCode: Int = 0,
        val notes: String = "",
        /** 本机低于强制升级最低版本(后端 `app.minVersion`):不更新就用不了,浮层不给「稍后」。 */
        val force: Boolean = false,
        /** 从哪儿打开的(日志、测试用)。 */
        val source: Source = Source.About,
    ) {
        fun toIntent(intent: Intent): Intent = intent
            .putExtra(EXTRA_OPEN, true)
            .putExtra(EXTRA_VERSION_NAME, versionName)
            .putExtra(EXTRA_VERSION_CODE, versionCode)
            .putExtra(EXTRA_NOTES, notes)
            .putExtra(EXTRA_FORCE, force)
    }

    enum class Source { Notification, Inbox, About }

    /** 点新版本通知打开 MainActivity 时带的标记和版本信息。 */
    const val EXTRA_OPEN = "open_release_sheet"
    const val EXTRA_VERSION_NAME = "release_version_name"
    const val EXTRA_VERSION_CODE = "release_version_code"
    const val EXTRA_NOTES = "release_notes"
    const val EXTRA_FORCE = "release_force"

    private val _offer = MutableStateFlow<Offer?>(null)
    /** 现在要显示的浮层;为空时不显示。 */
    val offer: StateFlow<Offer?> = _offer.asStateFlow()

    fun open(offer: Offer) {
        // 已经开着一个强更的,不被普通的盖掉
        val now = _offer.value
        _offer.value = if (now != null && now.force && !offer.force && now.versionName == offer.versionName) now else offer
    }

    fun close() { _offer.value = null }

    /** 读通知点进来的意图;不是新版本通知返回 null。读完把标记去掉,旋转屏幕、重建时不再弹。 */
    fun fromIntent(intent: Intent?): Offer? {
        if (intent?.getBooleanExtra(EXTRA_OPEN, false) != true) return null
        val name = intent.getStringExtra(EXTRA_VERSION_NAME)?.takeIf { it.isNotBlank() } ?: return null
        intent.removeExtra(EXTRA_OPEN)
        return Offer(
            versionName = name,
            versionCode = intent.getIntExtra(EXTRA_VERSION_CODE, 0),
            notes = intent.getStringExtra(EXTRA_NOTES).orEmpty(),
            force = intent.getBooleanExtra(EXTRA_FORCE, false),
            source = Source.Notification,
        )
    }

    /** 浮层此刻该给的主操作。 */
    sealed interface Action {
        /** 还在查安装包(刚打开、检查更新还没回来)。 */
        data object Checking : Action
        /** 查到了比本机新的版本:有 APK 就在 App 里下载安装,没有就打开它的发布页。 */
        data class Update(val release: ReleaseInfo) : Action
        /** 本机已经是这个版本或更新(点了旧的晃儿通知)。 */
        data object UpToDate : Action
        /** 查不到安装包(没网、清单读不了):去官网下载。 */
        data object Unavailable : Action
    }

    /** 浮层显示的内容:版本号、说明、强更与否、主操作。 */
    data class Resolved(val version: String, val notes: String, val date: String?, val force: Boolean, val action: Action)

    /**
     * 浮层显示什么(纯函数,单测见 ReleaseSheetTest)。[checked] 是浮层打开后检查更新是否已经回来过一轮。
     * - 检查更新查到的版本不比推送说的旧:用查到的(能下载、带完整说明);
     * - 推送说的版本本机已经有了:已是最新;
     * - 还没查完:先显示推送带来的版本号和说明,按钮转圈;
     * - 查完了只查到更旧的版本(发布页还没更新):也给它(总比本机新);什么都没查到:去官网。
     */
    fun resolve(offer: Offer, state: UpdateState, checked: Boolean, current: String, upgradeRequired: Boolean = false): Resolved {
        val found = state.update
        val force = offer.force || upgradeRequired
        fun of(r: ReleaseInfo) = Resolved(r.version, r.notes.ifBlank { offer.notes }, r.date, force, Action.Update(r))
        if (found != null && !AppVersion.isNewer(offer.versionName, found.version)) return of(found)
        if (!AppVersion.isNewer(offer.versionName, current) && !state.migrate) {
            return Resolved(offer.versionName, offer.notes, null, false, Action.UpToDate)
        }
        if (!checked || state.status == CheckStatus.Checking) return Resolved(offer.versionName, offer.notes, null, force, Action.Checking)
        if (found != null) return of(found)
        return Resolved(offer.versionName, offer.notes, null, force, Action.Unavailable)
    }
}
