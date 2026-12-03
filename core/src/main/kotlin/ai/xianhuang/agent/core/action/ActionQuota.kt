package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.risk.IrrevAction

/** 网关按平台计数的几类动作(只报类型,不报内容);[wire] 是上报时的名字。 */
enum class SocialKind(val wire: String) {
    Comment("comment"), Message("message"), Like("like"), Follow("follow"), Order("order"), Post("post");

    companion object {
        private val LIKE = Regex("^(点赞|赞|喜欢|like|赞同)[\\s,，(（]*[0-9.]*[万wk+]?[)）]?$", RegexOption.IGNORE_CASE)
        private val FOLLOW = Regex("^(\\+\\s*)?(关注|加关注|关注ta|关注他|关注她|follow)[\\s+]*$", RegexOption.IGNORE_CASE)
        private val COMMENT = listOf("评论", "回复", "reply", "comment")
        private val POST = listOf("发布", "发表", "post", "publish")

        /**
         * 这一步算哪类动作:[hit] 是不可逆判定的结果,[target] 是点到的元素的名字。
         * 下单按判定;发送里按按钮的字分评论、发布和私信;点赞、关注不是不可逆动作,按按钮的字认(「已赞」「已关注」不算)。
         */
        fun of(hit: Irreversible?, target: String?): SocialKind? {
            val name = target?.trim().orEmpty()
            when (hit?.action) {
                IrrevAction.order -> return Order
                IrrevAction.send -> {
                    val m = (hit.matched + " " + name).lowercase()
                    return when {
                        COMMENT.any { it in m } -> Comment
                        POST.any { it in m } -> Post
                        else -> Message
                    }
                }
                else -> Unit
            }
            if (name.isEmpty() || name.length > 12) return null
            return when {
                LIKE.matches(name) -> Like
                FOLLOW.matches(name) -> Follow
                else -> null
            }
        }
    }
}

/** 某个平台上某类动作今天做到哪一步了:正常、超过阈值要用户确认、超得太多今天暂停。 */
enum class QuotaState { Ok, Confirm, Pause }

/**
 * 同类动作每天的上限(见网关 /me/actions):做成一次报一次(宿主异步报,记下网关回的结论),
 * 下一次做之前按记下的结论放行、要确认或暂停。[site] 是 App 包名或网站域名。
 */
interface ActionQuota {
    fun state(site: String, kind: SocialKind): QuotaState
    fun done(site: String, kind: SocialKind)

    companion object {
        val Off = object : ActionQuota {
            override fun state(site: String, kind: SocialKind) = QuotaState.Ok
            override fun done(site: String, kind: SocialKind) {}
        }
    }
}
