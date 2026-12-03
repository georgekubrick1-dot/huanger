package ai.xianhuang.agent.core.routebook

/**
 * 录制路书在 App 里的那一半(见 docs/dev/route-recording.md):在本任务的副屏上打开 App、交给用户亲手示范、
 * 用户点左上角「录完了」(或闲晃退到后台、无障碍关了、任务停下)时结束,做好草稿挂到这一轮的分享入口。
 * 由 [ai.xianhuang.agent.core.general.RecordRoute] 在用户确认过要录的内容之后调用;返回时录制已经结束。
 */
interface RouteRecordingPort {
    /**
     * 这一轮是「录制路书」入口开的对话里录制的那几轮(见 [RecordingKickoff]:第一句是替用户发的 rec_kickoff,还没录成、没被停下)。
     * 这时本任务不给任何屏幕能力(手机、网页、沙箱),晃儿不能自己去 App 里做,只能问清并调 record_route 交给用户亲手示范。
     */
    fun recordingConversation(): Boolean = false

    /** 装着的 App(包名 → 名字),认用户说的 App 用。 */
    suspend fun apps(): List<Pair<String, String>>

    /** 对话里确认卡片上的话:要录的内容 + 「录制结束后点左上角录完了」的提醒(各语言由 App 给)。 */
    fun confirmText(brief: RecordingBrief): String
    /** 确认卡片上的两个选项:开始录制 / 再改改。 */
    fun startLabel(): String
    fun editLabel(): String

    /** 录一遍。[brief] 已确认、认出了 App。 */
    suspend fun record(brief: RecordingBrief): RecordingResult
}

/** 录完的结果,交给模型在对话里如实告诉用户(预览、授权、分享都在这一轮的分享入口里由用户自己点)。 */
sealed interface RecordingResult {
    /** 录成了,草稿已挂到这一轮:[steps] 记下几步,[achieved] 达成判定说到没到用户说的终点(判不出为 null)。 */
    data class Draft(val steps: Int, val achieved: Boolean?, val reason: String?) : RecordingResult
    /**
     * 录了,但做不成路书([why]);什么都没上传。
     * [cause]:录制是怎么结束的、途中出过的可能让步数不够的事(如 [MOVED_FOR_TYPING]、[FINISHED_BY_USER]),模型据此如实说明,不归咎用户;
     * [steps]:结束时录下的界面步数(同生成路书的门槛口径),不知道为 null。
     */
    data class Rejected(val why: RecordedRoute.Why, val cause: String? = null, val steps: Int? = null) : RecordingResult

    companion object {
        /** 录制中 App 为打字被挪到主屏过(副屏弹不出键盘的机器,如安卓 12 荣耀不许给不可信虚拟屏设输入法策略)。 */
        const val MOVED_FOR_TYPING = "moved_to_main_for_typing"
        /** 用户点了「录完了」结束(步数不够时界面已先问过一句);只是结束的方式,不是用户的错。 */
        const val FINISHED_BY_USER = "finished_by_user"
        /** 闲晃退到后台,录制停了(副屏录制)。 */
        const val APP_LEFT = "app_left"
        /** 无障碍服务关了,录制停了。 */
        const val ACCESSIBILITY_OFF = "accessibility_off"
    }
    /**
     * 没录成:副屏开不起来、无障碍没开、闲晃不在前台。[cause] 是 NoScreen 时具体卡在哪
     * (打开 App 的失败原因如 app_not_in_front / app_in_use_by_user,或 no_display、app_in_background),[hint] 是那次失败自带的说明;
     * 给模型照实告诉用户该做什么,不再只说一句「副屏显示不出来」(0.6.13 OPPO 回归 P2)。
     */
    data class NotStarted(val why: StartRefusal, val cause: String? = null, val hint: String? = null) : RecordingResult
}
