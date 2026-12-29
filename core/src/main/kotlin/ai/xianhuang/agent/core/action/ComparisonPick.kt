package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.child.ComparisonIntent

/**
 * 多副屏比价交回之后父任务的加购、收藏(见 [ComparisonIntent]),由 phone_parallel_compare 在本任务里装上
 * (`ToolContext.comparisonPick`):
 * - [ComparisonIntent.Compare]「比比看」:对选中的那一个商品不用问就加入购物车,加不了就收藏。只认一个平台:
 *   第一次加购或收藏落在哪个比过的平台,这次就是它;别的平台、没比过的 App 一律不加购、不收藏。
 * - [ComparisonIntent.Order]「找最便宜的下单」:直接走到下单(支付留给用户),不另外加购;用户原话明说了加购、收藏才做。
 *
 * 领券、问商家不在这里放开,照旧要用户亲口要求([UserAsked])。比价子任务自己一律不加购、不收藏([CHILD])。
 */
class ComparisonPick(val intent: ComparisonIntent, val compared: Set<String>) {
    @Volatile var chosen: String? = null
        private set

    /** 在 [packageName] 上加购或收藏能不能做:是比过的平台,且还没选别的。第一次放行时把它记成选中的那一个。 */
    @Synchronized fun allows(packageName: String?): Boolean {
        if (packageName == null || packageName !in compared) return false
        val c = chosen ?: packageName.also { chosen = it }
        return c == packageName
    }

    companion object {
        /** 比完后按这里放开的两类。 */
        val KINDS = setOf(UserAsked.Kind.cart, UserAsked.Kind.favorite)
        /** [Decision.NotAsked.why]:比价子任务里加购、收藏(只由父任务比完后做)。 */
        const val CHILD = "child"
        /** [Decision.NotAsked.why]:已经选了别的平台,或这个 App 没比过。 */
        const val NOT_CHOSEN = "not_chosen"
        /** [Decision.NotAsked.why]:「下单」那一档不另外加购、收藏。 */
        const val ORDERING = "ordering"
    }
}
