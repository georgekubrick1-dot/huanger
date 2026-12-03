package ai.xianhuang.agent.task

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.takeover.Takeover

/** 对话里接管这一来回怎么记(见 [TaskRun.takeOver]):同一次接管只记一条「我来操作」。 */
object TakeoverNotes {
    const val KIND = "takeover"
    const val TAKE_OVER = "我来操作"
    const val HAND_BACK = "已完成，交回"

    /**
     * 这一次接管已经记过「我来操作」了:还有没回答的接管卡片时不算(这一下就是回答它);
     * 否则最后一条来回就是接管记的「我来操作」(连点几下「我来处理」、接手后又在小窗里碰画面)就不再加一条。
     * 中间插过话、交回过的,是新的一次,照记。
     */
    fun alreadyTaken(interactions: List<Interaction>): Boolean {
        if (interactions.any { it.kind == KIND && it.answer == null }) return false
        val last = interactions.lastOrNull() ?: return false
        return (last.kind == KIND || last.kind == SELF_KIND) && last.answer == TAKE_OVER
    }

    /**
     * 这一次已经记过「已完成，交回」了:最后一条来回就是接管记的交回(小窗交回先收起亲手操作、再交回接管,两处都会走到)。
     * 还有没回答的接管卡片时不算(这一下就是回答它)。
     */
    fun alreadyHandedBack(interactions: List<Interaction>): Boolean {
        if (interactions.any { it.kind == KIND && it.answer == null }) return false
        val last = interactions.lastOrNull() ?: return false
        return (last.kind == KIND || last.kind == SELF_KIND) && last.answer == HAND_BACK
    }

    /**
     * 晃儿没发接管卡、你自己抢了屏(小窗「我来操作」、碰画面、拉到主屏、多屏某块屏接管)记的那一条:不是决策卡,
     * 对话里画成一行系统灰字「你已接管<App名>，等待交回」(见 [selfLine])。[Interaction.question] 记当时副屏前台 App 的名字
     * (取不到为空,画成「这个应用」);[Interaction.answer] 是 [TAKE_OVER],交回后改成 [HAND_BACK](交回那一行仍是「你已交回，晃儿继续」)。
     * 旧版本不认这个 kind,只当普通来回不画卡。
     */
    const val SELF_KIND = "self_takeover"

    /** 这一条是自己抢屏记的系统行(不画决策卡)。 */
    fun isSelf(q: Interaction): Boolean = q.kind == SELF_KIND

    /**
     * 此刻这次接管是不是晃儿发的接管卡带出来的:最近一条接管类来回([KIND] / [SELF_KIND])是接管卡,且还没回答、或回答的就是「我来操作」。
     * 最近一条是自己抢屏的系统行、接管卡早已交回 / 处理完、或这一轮根本没有接管卡,都不算(= 你自己抢的屏)。
     * 「我来操作」刚点下、来回记录还没跟上的那一下,最近一条要么是没回答的接管卡(算卡),要么不是(算自己抢屏),
     * 所以对话页不会先闪一下暂停卡再收掉(0.7.1)。
     */
    fun byCard(interactions: List<Interaction>): Boolean {
        val last = interactions.lastOrNull { it.kind == KIND || it.kind == SELF_KIND } ?: return false
        return last.kind == KIND && (last.answer == null || last.answer == TAKE_OVER)
    }

    /**
     * 记「我来操作」:有没回答的接管卡就回答它(晃儿发的卡不变);没有卡就是你自己抢了屏,记一条 [SELF_KIND] 系统行,
     * [app] 取当时副屏前台 App 的名字。这一次已经记过([alreadyTaken])不再记。返回是否改了 [list]。
     */
    fun takeOver(list: MutableList<Interaction>, now: Long, app: () -> String?): Boolean {
        if (alreadyTaken(list)) return false
        val i = list.indexOfLast { it.kind == KIND && it.answer == null }
        if (i >= 0) list[i] = list[i].copy(answer = TAKE_OVER, answeredAt = now)
        else list += Interaction(SELF_KIND, app()?.trim().orEmpty(), answer = TAKE_OVER, at = now, answeredAt = now)
        return true
    }

    /**
     * 记「已完成，交回」:有没回答的接管卡就回答它;最近一次接管是自己抢屏的,把那条系统行记成交回(不另加一条接管卡);
     * 否则同以前另记一条。这一次已经记过不再记。返回是否改了 [list]。
     */
    fun handBack(list: MutableList<Interaction>, now: Long): Boolean {
        if (alreadyHandedBack(list)) return false
        val open = list.indexOfLast { it.kind == KIND && it.answer == null }
        if (open >= 0) { list[open] = list[open].copy(answer = HAND_BACK, answeredAt = now); return true }
        val j = list.indexOfLast { it.kind == KIND || it.kind == SELF_KIND }
        if (j >= 0 && list[j].kind == SELF_KIND) {
            if (list[j].answer != TAKE_OVER) return false
            list[j] = list[j].copy(answer = HAND_BACK)
            return true
        }
        list += Interaction(KIND, answer = HAND_BACK, at = now, answeredAt = now)
        return true
    }

    /** 自己抢屏那一行的字:「你已接管<App名>，等待交回」,App 名取不到写「这个应用」。 */
    fun selfLine(q: Interaction, string: (Int) -> String = { tr(it) }, format: (Int, String) -> String = { id, a -> tr(id, a) }): String =
        format(R.string.takeover_self_line, q.question.trim().ifEmpty { string(R.string.takeover_self_app_fallback) })

    /**
     * 接管没成时卡片(对话页、胶囊卡)上写的那句:挪不到主屏、挪不回、网页登录那边占着;挪不动改成在主屏重新打开时也说一句。不说就成了「点了没反应」。
     * 付款页不对([Takeover.Problem.NotPaymentPage])另有一句带页面名的,卡片已经按 movedPage 写,这里不重复。
     */
    fun problemText(problem: Takeover.Problem?, string: (Int) -> String = { tr(it) }): String? = when (problem) {
        Takeover.Problem.MoveToMainFailed -> string(R.string.takeover_move_to_main_failed)
        Takeover.Problem.MoveBackFailed -> string(R.string.takeover_move_back_failed)
        Takeover.Problem.WebBusy -> string(R.string.takeover_web_busy)
        Takeover.Problem.Reopened -> string(R.string.takeover_reopened)
        Takeover.Problem.PageRefreshes -> string(R.string.takeover_page_refreshes)
        Takeover.Problem.NotPaymentPage, null -> null
    }

    /**
     * 卡片、胶囊卡和通知上接管那一句的全部内容:[problemText] 之外,这个 App 换屏会刷新页面([pageRefreshes],
     * 见 [Takeover.pageRefreshes])时,用户点「我来操作」之前就先说一句;挪过去之后由 [Takeover.Problem.PageRefreshes] 说,不重复。
     * 在主屏重新打开了([Takeover.Problem.Reopened])就不再说会刷新:那已经是另一页了。
     */
    fun note(problem: Takeover.Problem?, pageRefreshes: Boolean, string: (Int) -> String = { tr(it) }): String? {
        val warn = pageRefreshes && problem != Takeover.Problem.PageRefreshes && problem != Takeover.Problem.Reopened
        return listOfNotNull(problemText(problem, string), if (warn) string(R.string.takeover_page_will_refresh) else null)
            .joinToString("\n").ifEmpty { null }
    }
}
