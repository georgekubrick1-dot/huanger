package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import java.util.concurrent.ConcurrentHashMap

/**
 * 本任务自己点出来的关注(0.7.3.7 S2,R4-03):查询类任务里误点了「关注」(抖音头像下的「+」、马蜂窝的「关注」),
 * 晃儿可以自己撤回,只限这种情况;别的取消关注(用户原来关注的人)照旧拦。
 * - 记([note]):本任务点了一个「关注」按钮(不是顶上的「关注」选项卡、底栏入口,见 [followButton]),派发了,
 *   点完那个位置上的「关注」没了、或屏上出了「已关注 / 互相关注」(见 [followed]):记在那个 App 名下。
 *   运行记录写一条 [EVENT]:这次运行发生过关注,结局与学习那一侧据此标不可学(不进知识池、不存回放路线);
 *   detail 里带 asked=用户原话提没提关注,用户明说要关注的那一种由那一侧自己定学不学。
 * - 放([undo]):之后同一个 App 里点「取消关注 / 不再关注」(含确认框上的那一下),本任务在这个 App 里点出过关注就放行,
 *   每个关注最多放行 [UNDO_TAPS] 下(菜单里的「取消关注」和确认框上的「不再关注」);运行记录写 [UNDONE],
 *   工具结果里告诉模型这是撤回它自己点的关注。
 */
class SelfFollows {
    private val follows = ConcurrentHashMap<String, Int>()
    private val undos = ConcurrentHashMap<String, Int>()

    /** 本任务在 [pkg] 里点出了一个关注。 */
    fun note(pkg: String) { follows.merge(pkg, 1, Int::plus) }

    /** 本任务在 [pkg] 里点出过关注、撤回的次数还没用完。 */
    fun allows(pkg: String?): Boolean = pkg != null && (undos[pkg] ?: 0) < (follows[pkg] ?: 0) * UNDO_TAPS

    /** 放行了 [pkg] 里的一下撤回;没有可撤的为 false(不放行)。 */
    fun undo(pkg: String?): Boolean {
        if (pkg == null || !allows(pkg)) return false
        undos.merge(pkg, 1, Int::plus)
        return true
    }

    /** 新任务开始:从零记。 */
    fun clear() { follows.clear(); undos.clear() }

    /** 本任务点出过的关注个数(所有 App)。 */
    val count: Int get() = follows.values.sum()

    companion object {
        /** 运行记录:本任务点出了一个关注(detail「pkg=… asked=true|false name=…」)。 */
        const val EVENT = "self_follow"
        /** 运行记录:放行了一下撤回本任务自己点的关注(detail「pkg=… name=…」)。 */
        const val UNDONE = "self_follow_undone"
        /**
         * 发生过误关注的运行不可学(不进知识池、不存回放路线、不自动上传路书)时记的原因码,走统一入口 `ToolContext.markUnlearnable`:
         * 用户原话没提关注却点出了关注([EVENT] 里 asked=false),或撤回过本任务自己点的关注([UNDONE])。用户明说要关注的照常学。
         */
        const val UNLEARNABLE = "mistaken_follow"
        /** 每个关注最多放行几下撤回(菜单「取消关注」+ 确认框「不再关注 / 确定」)。 */
        const val UNDO_TAPS = 2

        /** 关注上了的样子:按钮变成这些字。 */
        private val FOLLOWED = Regex("^(?:已关注|互相关注|相互关注|已互关|互关|关注成功|已关注TA)$")
        /** 撤回关注的按钮(去空白后整句)。 */
        private val UNFOLLOW = Regex("^(?:取消关注|不再关注|(?i)unfollow)$")
        /**
         * 用户原话提到要关注(不算「取消关注」「我关注的」「看看我关注了谁」这类);「帮我关注 / 给我关注一下」算要关注
         * (合版时修:原先前面是「我」一律不算,「帮我关注这个博主」被当成没要,误关注又会让运行不可学)。
         */
        private val ASKED = Regex("(?<!取消|不再|已)(?<![^帮给替请让]我)关注(?!的|列表|页|了|过)|(?i)\\bfollow\\b")

        private fun fold(n: String?) = Hant.fold(n.orEmpty()).filterNot(Char::isWhitespace)

        /** 名字是关注按钮(「关注」「+关注」「关注TA」;和每日配额认关注是同一个口径 [SocialKind])。 */
        private fun followName(name: String?): Boolean = SocialKind.of(null, name) == SocialKind.Follow

        /** [t] 是 [s] 上的关注按钮(不是顶上的「关注」选项卡、底栏入口、个人页统计格)。 */
        fun followButton(t: UiElement?, s: ScreenSnapshot?): Boolean {
            if (t == null || s == null || !followName(t.name)) return false
            return !UserAsked.navEntry(t, s)
        }

        /**
         * 点完之后的 [after] 上看得出关注上了:屏上出了「已关注」一类,或还是同一页([page] 上的字大半还在)而原来的位置
         * ([before] 的框)上不再是关注按钮(抖音头像下的「+」点完就没了)。换了一页(跳去登录页、别的页)不算关注上了。
         */
        fun followed(before: UiElement, page: ScreenSnapshot, after: ScreenSnapshot?): Boolean {
            after ?: return false
            if (after.elements.any { FOLLOWED.matches(fold(it.name)) }) return true
            val b = before.bounds.takeIf { it.size == 4 } ?: return false
            if (!samePage(page, after, before)) return false
            return after.elements.none { e -> followName(e.name) && e.bounds.size == 4 && overlaps(e.bounds, b) }
        }

        /** [after] 和 [page] 是同一个 App 的同一页:[page] 上除 [button] 以外的字至少一半还在。 */
        private fun samePage(page: ScreenSnapshot, after: ScreenSnapshot, button: UiElement): Boolean {
            if (page.packageName != after.packageName) return false
            val names = page.elements.filter { it !== button }.map { fold(it.name) }.filter { it.isNotEmpty() && it != fold(button.name) }.toSet()
            if (names.isEmpty()) return false
            val now = after.elements.map { fold(it.name) }.toSet()
            return names.count { it in now } * 2 >= names.size
        }

        /** [name] 是撤回关注的按钮(只认关注;取消收藏不在这个口子里)。 */
        fun unfollow(name: String?): Boolean = UNFOLLOW.matches(fold(name))

        /** 用户原话里提到要关注。 */
        fun asked(said: List<String>?): Boolean = said.orEmpty().any { ASKED.containsMatchIn(Hant.fold(it)) }

        private fun overlaps(a: List<Int>, b: List<Int>): Boolean = a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]
    }
}
