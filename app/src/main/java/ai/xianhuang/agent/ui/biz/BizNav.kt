package ai.xianhuang.agent.ui.biz

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue

/** 二级页面底部的 5 个 Tab;[Huanger] 回对话页,不是二级页面。 */
enum class BizTab(val label: String) { Discover("发现"), Plan("日程"), Huanger("晃儿"), Friends("晃友"), Me("我的") }

/** 发现页的三个页签。 */
enum class DiscoverTab(val label: String) { Shops("宝藏店铺"), Routes("今日路线"), People("找晃友") }

/** 安排页顶上的切换:按时间看的时间线,和按规则看的「重复的」(原来的定时任务页)。 */
enum class PlanView { Timeline, Repeating }

/** 二级页面里的一页。Tab 根页面下面有底栏,详情页没有。 */
sealed interface BizPage {
    data class Tab(val tab: BizTab) : BizPage
    data class Shop(val id: String) : BizPage
    data class Spot(val type: SpotType, val id: String) : BizPage
    /** 景区 / 酒店列表,顶上一个类型筛选。 */
    data class Spots(val type: SpotType) : BizPage
    /** 精选榜单的店铺。 */
    data class Curation(val listId: String, val title: String?) : BizPage
    /** 某城市的精选榜单;城市取发现页选的,没选为 null(用 [DEFAULT_CITY])。 */
    data class Curations(val city: String?) : BizPage
    data class Route(val id: String) : BizPage
    /** 发布本人草稿(定人数、集合地点、时间)。 */
    data class RoutePublish(val id: String) : BizPage
    /** 发起人的报名管理。 */
    data class RouteApplications(val id: String) : BizPage
    /** 路线成员名单。 */
    data class RouteMembers(val id: String) : BizPage
    data class User(val accountId: String) : BizPage
    data class Follows(val accountId: String, val kind: FollowKind) : BizPage
    data class Conversation(val id: String) : BizPage
    /** 从用户主页「发私聊」进来:先开会话再进私聊页。 */
    data class DirectWith(val peerAccountId: String) : BizPage
    data object Inbox : BizPage
    /**
     * 旧的「定时任务」页。0.6.7 起并进安排页:[BizNavigator] 收到它一律换成安排页并切到「重复的」,
     * 只为兼容旧通知、深链和恢复的页面栈里存着的 "schedules" 留着。
     */
    data object Schedules : BizPage
    data object EditProfile : BizPage
    data object Favorites : BizPage
    /** 会员中心:总等级、成长线、勋章、贡献记录。 */
    data object Membership : BizPage
    /** 一枚勋章(成长线或认证)的详情:等级一览、佩戴、贡献记录。 */
    data class Badge(val code: String) : BizPage
    /** 管理佩戴:最多 3 枚。 */
    data object BadgeWear : BizPage
    /** 全部贡献记录;[track] 不为空只看这条线。 */
    data class Contributions(val track: String? = null) : BizPage
    /** 情报站:三种投稿入口与我的投稿。 */
    data object Tips : BizPage
    /** 我的一条投稿。 */
    data class Tip(val id: String) : BizPage
    /** 写投稿;[resubmissionOfId] 不为空是驳回后重提那一条。 */
    data class TipCompose(val kind: TipKind, val resubmissionOfId: String? = null) : BizPage
    /**
     * 一张 React Native 业务页(由别的 RN 页经桥 `openRnPage` 打开):[component] 是 `rn/src/pages/registry.ts` 的登记名,
     * [propsJson] 是初始属性(JSON 对象文本)。见 docs/dev/rn.md。
     */
    data class Rn(val component: String, val propsJson: String = "{}") : BizPage
    /**
     * 「闲晃有新版本」(晃儿通知里 targetType=APP_RELEASE 那一条,0.6.17):不是一张页面,点开拉起版本更新浮层
     * ([ai.xianhuang.agent.about.ReleaseSheet]),[BizNavigator] 不把它压进页面栈。
     */
    data class Release(val versionName: String) : BizPage

    companion object {
        /** 精选榜单接口城市必填;发现页没选城市时用它(与后端「不传默认武汉」一致)。 */
        const val DEFAULT_CITY = "wuhan"

        /** 存进 rememberSaveable 用的一行字;认不出的返回 null。 */
        fun encode(p: BizPage): String = when (p) {
            is Tab -> "tab|${p.tab.name}"
            is Shop -> "shop|${p.id}"
            is Spot -> "spot|${p.type.name}|${p.id}"
            is Spots -> "spots|${p.type.name}"
            is Curation -> "curation|${p.listId}|${p.title.orEmpty()}"
            is Curations -> "curations|${p.city.orEmpty()}"
            is Route -> "route|${p.id}"
            is RoutePublish -> "rpublish|${p.id}"
            is RouteApplications -> "rapps|${p.id}"
            is RouteMembers -> "rmembers|${p.id}"
            is User -> "user|${p.accountId}"
            is Follows -> "follows|${p.accountId}|${p.kind.name}"
            is Conversation -> "conv|${p.id}"
            is DirectWith -> "direct|${p.peerAccountId}"
            Inbox -> "inbox"
            Schedules -> "schedules"
            EditProfile -> "edit"
            Favorites -> "favorites"
            Membership -> "membership"
            is Badge -> "badge|${p.code}"
            BadgeWear -> "wear"
            is Contributions -> "units|${p.track.orEmpty()}"
            Tips -> "tips"
            is Tip -> "tip|${p.id}"
            is TipCompose -> "tipnew|${p.kind.name}|${p.resubmissionOfId.orEmpty()}"
            is Rn -> "rn|${p.component}|${p.propsJson}"
            is Release -> "release|${p.versionName}"
        }

        fun decode(s: String): BizPage? = runCatching {
            val f = s.split('|')
            when (f[0]) {
                "tab" -> Tab(BizTab.valueOf(f[1]))
                "shop" -> Shop(f[1])
                "spot" -> Spot(SpotType.valueOf(f[1]), f[2])
                "spots" -> Spots(SpotType.valueOf(f[1]))
                "curation" -> Curation(f[1], f.drop(2).joinToString("|").ifEmpty { null })
                "curations" -> Curations(f.getOrNull(1)?.ifEmpty { null })
                "route" -> Route(f[1])
                "rpublish" -> RoutePublish(f[1])
                "rapps" -> RouteApplications(f[1])
                "rmembers" -> RouteMembers(f[1])
                "user" -> User(f[1])
                "follows" -> Follows(f[1], FollowKind.valueOf(f[2]))
                "conv" -> Conversation(f[1])
                "direct" -> DirectWith(f[1])
                "inbox" -> Inbox
                "schedules" -> Schedules
                "edit" -> EditProfile
                "favorites" -> Favorites
                "membership" -> Membership
                "badge" -> Badge(f[1])
                "wear" -> BadgeWear
                "units" -> Contributions(f.getOrNull(1)?.ifEmpty { null })
                "tips" -> Tips
                "tip" -> Tip(f[1])
                "tipnew" -> TipCompose(TipKind.valueOf(f[1]), f.getOrNull(2)?.ifEmpty { null })
                "release" -> Release(f[1].also { require(it.isNotBlank()) })
                "rn" -> Rn(f[1].also { require(it.isNotBlank()) }, f.drop(2).joinToString("|").ifEmpty { "{}" })
                else -> null
            }
        }.getOrNull()
    }
}

/**
 * 二级页面自己的页面栈(整个容器在 App 的 `NavStack` 里只占一层 `Route.Biz`)。
 * 从侧栏进是某个 Tab 的根页面;从对话里的卡片、通知进是直接一张详情页,退回去就回到对话页。
 * [back] 返回 false 表示栈空了,容器该退出(回到进来之前的那一页)。
 */
@Stable
class BizNavigator(initial: List<BizPage> = emptyList(), planView: PlanView = PlanView.Timeline) {
    var stack: List<BizPage> by mutableStateOf(emptyList())
        private set

    /** 安排页此刻看的是时间线还是「重复的」;从外面打开 [BizPage.Schedules] 时切到「重复的」。 */
    var planView: PlanView by mutableStateOf(planView)

    init {
        stack = normalize(initial)
    }

    val current: BizPage? get() = stack.lastOrNull()

    /** 此刻在哪个 Tab 的根页面上;在详情页上为 null(不显示底栏)。 */
    val tab: BizTab? get() = (current as? BizPage.Tab)?.tab

    /** 从外面进来(侧栏、卡片、通知):换成只有这一页。 */
    fun start(page: BizPage) {
        if (openRelease(page)) return
        resume = emptyList()
        stack = normalize(listOf(page))
    }

    /**
     * 从业务页外面的入口(升级庆祝「去看看」、系统通知)打开一页:业务页正显示着([showing])时压在当前页上面,
     * 返回回到原来那一页(XH8-023:晃儿通知 › 会员中心返回回到通知列表,不再整个退回对话页);没在显示时同 [start]。
     */
    fun enter(page: BizPage, showing: Boolean) {
        if (showing && stack.isNotEmpty()) push(page) else start(page)
    }

    /**
     * 下面还压着一层业务页(会员中心 › 分享路书 › 路书页)时,从上面那一页(路书页)再打开一页业务页:
     * 先记下原来的页面栈,这一层只有 [page];这一层退空时换回原来的栈,退到路书页再返回还是会员中心。可以叠几层。
     */
    fun overlay(page: BizPage) {
        if (openRelease(page)) return
        resume = resume + listOf(stack)
        stack = normalize(listOf(page))
    }

    /** [overlay] 记下的、各层退空后要换回去的页面栈(最后一个是最近一层)。 */
    private var resume: List<List<BizPage>> = emptyList()

    /** 在二级页面里点开一页;同一页不重复压。 */
    fun push(page: BizPage) {
        if (openRelease(page)) return
        val p = normalize(listOf(page)).single()
        if (current != p) stack = stack + p
    }

    /** 底栏换 Tab:回到那个 Tab 的根页面,详情都丢掉。 */
    fun selectTab(tab: BizTab) {
        stack = listOf(BizPage.Tab(tab))
    }

    /** 把当前页换成另一页(开会话后从「发私聊」换成私聊页,返回不再回到中转页)。 */
    fun replace(page: BizPage) {
        stack = stack.dropLast(1) + normalize(listOf(page))
    }

    /** 「闲晃有新版本」:拉起版本更新浮层,不进页面栈。 */
    private fun openRelease(page: BizPage): Boolean {
        if (page !is BizPage.Release) return false
        ai.xianhuang.agent.about.ReleaseSheet.open(
            ai.xianhuang.agent.about.ReleaseSheet.Offer(page.versionName, source = ai.xianhuang.agent.about.ReleaseSheet.Source.Inbox),
        )
        return true
    }

    fun back(): Boolean {
        if (stack.size <= 1) {
            stack = resume.lastOrNull().orEmpty()
            resume = resume.dropLast(1)
            return false
        }
        stack = stack.dropLast(1)
        return true
    }

    /** 旧的定时任务页换成安排页,并切到「重复的」;连着两层安排页只留一层。 */
    private fun normalize(pages: List<BizPage>): List<BizPage> {
        if (BizPage.Schedules !in pages) return pages
        planView = PlanView.Repeating
        val plan = BizPage.Tab(BizTab.Plan)
        return pages.map { if (it == BizPage.Schedules) plan else it }
            .fold(emptyList()) { acc, p -> if (acc.lastOrNull() == p) acc else acc + p }
    }

    companion object {
        /** 页面栈之外多存一行安排页的切换;旧版存下的栈没有这一行,按时间线。 */
        private const val PLAN_VIEW = "planview|"
        /** [overlay] 记下的下面几层页面栈,每页一行:前缀、第几层、`|`、页面编码。 */
        private const val RESUME = "resume|"

        val Saver: Saver<BizNavigator, ArrayList<String>> = Saver(
            save = {
                ArrayList(it.stack.map(BizPage::encode) + (PLAN_VIEW + it.planView.name) +
                    it.resume.flatMapIndexed { i, layer -> layer.map { p -> "$RESUME$i|" + BizPage.encode(p) } })
            },
            restore = { saved ->
                val view = saved.firstOrNull { it.startsWith(PLAN_VIEW) }
                    ?.let { v -> PlanView.entries.firstOrNull { it.name == v.removePrefix(PLAN_VIEW) } } ?: PlanView.Timeline
                BizNavigator(saved.filterNot { it.startsWith(PLAN_VIEW) || it.startsWith(RESUME) }.mapNotNull(BizPage::decode), view).apply {
                    resume = saved.filter { it.startsWith(RESUME) }.mapNotNull { line ->
                        val rest = line.removePrefix(RESUME)
                        val i = rest.substringBefore('|').toIntOrNull() ?: return@mapNotNull null
                        BizPage.decode(rest.substringAfter('|'))?.let { i to it }
                    }.groupBy({ it.first }, { it.second }).toSortedMap().values.toList()
                }
            },
        )
    }
}
