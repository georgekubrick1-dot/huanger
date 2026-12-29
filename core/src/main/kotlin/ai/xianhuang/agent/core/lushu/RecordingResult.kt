package ai.xianhuang.agent.core.lushu

/**
 * 副屏录制录完的结果(预览、授权、分享都在这一轮的分享入口里由用户自己点)。
 * 0.7.3.3 起「录制路书」入口和 record_lushu 工具已下线,录制引擎([LushuRecording]、副屏录制)待后续清理。
 */
sealed interface RecordingResult {
    /** 录成了,草稿已挂到这一轮:[steps] 记下几步,[achieved] 达成判定说到没到用户说的终点(判不出为 null)。 */
    data class Draft(val steps: Int, val achieved: Boolean?, val reason: String?) : RecordingResult
    /**
     * 录了,但做不成路书([why]);什么都没上传。
     * [cause]:录制是怎么结束的、途中出过的可能让步数不够的事(如 [MOVED_FOR_TYPING]、[FINISHED_BY_USER]),模型据此如实说明,不归咎用户;
     * [steps]:结束时录下的界面步数(同生成路书的门槛口径),不知道为 null。
     */
    data class Rejected(val why: RecordedLushu.Why, val cause: String? = null, val steps: Int? = null) : RecordingResult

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
