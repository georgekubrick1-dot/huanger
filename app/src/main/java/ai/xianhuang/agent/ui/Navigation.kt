package ai.xianhuang.agent.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** App 里的页面。对话是根页面,其余都从它(或从设置)进去,返回时回到进来的那一页。 */
enum class Route {
    Chat, Settings, Memory, Skills, Browser, Run, Source, PhoneSetup, Models, Usage, SpeechModel, Welcome, Intro, ModelSetup, About, License, Screens,
    /** 闲晃的二级页面(发现、安排、晃友、我的和各详情页):里面有自己的页面栈 `BizNavigator`。 */
    Biz,
    /** 账号页:设备、解绑、放宽限额、申诉(0.5.4 防刷)。 */
    Account,
    /** 开发票:账号页会员区进来,列已付会员订单与开票申请。 */
    Invoices,
    /** 路书(我的路书 + 路书广场)。 */
    MyRoutes, Plaza,
    /** 帮助与支持(0.6.18):常见问题、写反馈、联系方式,底部吸底「复制诊断信息」。 */
    Help,
    /** 安全中心(0.7.0.1):六条保护和它们此刻的状态;侧栏底部「设置」旁边进。 */
    Safety,
    /** 安全中心 › 应用权限(0.7.2.1):二级菜单「应用系统授权 / 以后都允许 / 应用访问」,三项各进一层。 */
    AppPermissions,
    /** 录制路书:和晃儿说清目标后,在后台屏上亲手示范一遍。 */
}

/**
 * 页面栈:最底下永远是对话页。[push] 进一页,[back] 回上一页(已在对话页时返回 false,交给系统退出)。
 * 返回键和页面上的返回按钮走同一个 [back],所以两者总是一致。
 * 从业务页(安排、晃友›晃儿提醒……)或后台屏打开某个对话时用 [openChat]:对话页压在来源页上面,返回回到来源页;
 * 只有对话页在栈底(没有来源)时,返回才打开侧栏。
 */
@Stable
class NavStack(initial: List<Route> = listOf(Route.Chat), drawerDepth: Int? = null) {
    var stack: List<Route> by mutableStateOf(normalize(initial))
        private set

    /**
     * 从侧栏进页面时侧栏所在那一层对话页的栈深(1 是栈底);退回到这一层时侧栏重新打开。
     * 从别处(对话里的链接、通知、业务页)进去的不记。
     */
    private var drawerDepth: Int? = drawerDepth?.takeIf { it < stack.size && stack.getOrNull(it - 1) == Route.Chat }

    /** 从侧栏进去的页面刚退回到了对话页,侧栏该当场打开;打开后调 [drawerReopened]。 */
    var reopenDrawer: Boolean by mutableStateOf(false)
        private set

    val current: Route get() = stack.last()
    val canGoBack: Boolean get() = stack.size > 1

    /**
     * 没登录时停在登录页:返回键不能把登录页当普通页面弹掉、露出下面的对话页(0.7.0.0 回归 g1-D1),
     * 交给系统退出 App。已登录时(侧栏点账号卡等进来的登录页不会出现)照常退回上一页。
     */
    fun backLeavesApp(signedIn: Boolean): Boolean = current == Route.Welcome && !signedIn

    /** 对话页上面压着来源页:返回回到来源页,而不是打开侧栏。 */
    val chatHasSource: Boolean get() = current == Route.Chat && canGoBack

    /** 进一页;已经在这一页时不重复压栈。 */
    fun push(route: Route) {
        if (route == Route.Chat) return reset()
        if (current != route) stack = stack + route
    }

    /**
     * 从侧栏进页面:[go] 里照常 push(或打开业务页容器);从对话页出发并真的进了一页时记下来,
     * 之后系统返回键、页面左上角返回(Compose 页和 RN 业务页的 nav.back 都走 [back])一路退回对话页时侧栏是打开的。
     */
    fun enterFromDrawer(go: () -> Unit) {
        if (current != Route.Chat) return go()
        val depth = stack.size
        go()
        if (stack.size > depth) drawerDepth = depth
    }

    /** 从来源页(业务页、后台屏)打开一个对话:对话页压在来源页上面,返回回到来源页。已在对话页时不动。 */
    fun openChat() {
        if (current != Route.Chat) stack = stack + Route.Chat
    }

    fun back(): Boolean {
        if (!canGoBack) return false
        stack = stack.dropLast(1)
        val d = drawerDepth
        if (d != null && stack.size <= d) {
            drawerDepth = null
            reopenDrawer = stack.size == d && current == Route.Chat
        }
        return true
    }

    fun drawerReopened() {
        reopenDrawer = false
    }

    /** 只留对话页和 [route] 两层(首次上手的每一步用)。 */
    fun show(route: Route) {
        drawerDepth = null
        stack = normalize(listOf(route))
    }

    /** 回到对话页(打开某个对话时)。 */
    fun reset() {
        drawerDepth = null
        reopenDrawer = false
        stack = listOf(Route.Chat)
    }

    companion object {
        private const val DRAWER_MARK = "drawer:"

        /** 栈底补上对话页;相邻重复的只留一个(对话页可以压在来源页上面,所以中间允许出现)。 */
        private fun normalize(list: List<Route>): List<Route> =
            (listOf(Route.Chat) + list).fold(emptyList()) { acc, r -> if (acc.lastOrNull() == r) acc else acc + r }

        val Saver: Saver<NavStack, ArrayList<String>> = Saver(
            save = { ArrayList(it.stack.map(Route::name) + listOfNotNull(it.drawerDepth?.let { d -> "$DRAWER_MARK$d" })) },
            restore = { names ->
                NavStack(
                    names.mapNotNull { n -> Route.entries.firstOrNull { it.name == n } },
                    names.firstOrNull { it.startsWith(DRAWER_MARK) }?.removePrefix(DRAWER_MARK)?.toIntOrNull(),
                )
            },
        )
    }
}

/** [initial] 只在第一次创建时用(冷启动按登录态给起始页);重建 Activity 时按存下的栈恢复。 */
@Composable
fun rememberNavStack(initial: List<Route> = listOf(Route.Chat)): NavStack = rememberSaveable(saver = NavStack.Saver) { NavStack(initial) }
