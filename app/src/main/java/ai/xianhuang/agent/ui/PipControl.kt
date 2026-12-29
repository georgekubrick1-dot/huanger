package ai.xianhuang.agent.ui

import ai.xianhuang.agent.takeover.Takeover
import ai.xianhuang.agent.task.TaskGate

/**
 * 小窗拉满时左上角的两样东西:谁在操作副屏([operator],只显示、不能点)和此刻能做的那一个动作([action])。
 * 只看已有的状态,不另记一份:
 * - 录制路书时用户在示范 → 你在示范(已录 N 步),录完了;
 * - 用户在小窗里亲手操作副屏(`TaskRun.handControl`)→ 你在操作,交回;
 * - 晃儿请用户接手(hand_to_user 等着,或已交到用户手上,[Takeover.Stage])→ 你在操作,交回(=「处理好了」);
 * - 用户把副屏上的 App 拉到主屏、任务因此暂停([TaskGate.MOVED_AWAY])→ 你在操作,交回(=继续,挪回副屏);
 * - 其余 → 晃儿在操作,接管。
 */
data class PipControl(val operator: Operator, val action: Action, val recordedSteps: Int? = null) {
    enum class Operator { Huanger, You }

    enum class Action {
        /** 晃儿在操作:接管,在小窗里亲手操作副屏(`TaskRun.handControl(true)`,晃儿在下一个动屏幕的工具前停下)。 */
        TakeOver,
        /** 你在小窗里操作:交回(`TaskRun.handControl(false)`;录制路书时即录完;同时有等着交回的接管一并交回)。 */
        HandBackFromPip,
        /** 晃儿请你接手还没交回:交回就是接管卡片上的「处理好了」(`Takeover.handBack`)。 */
        HandBackTakeover,
        /** 拉到主屏后任务暂停着:交回就是「继续」(`TaskRun.resume`,挪回副屏接着做)。 */
        HandBackResume,
        /**
         * 录制路书时你在示范:「录完了」(`TaskRun.handControl(false)`,结束录制)。以前和接管共用「交回」,
         * 用户以为是交给晃儿,一点就结束了、步数不够没生成(用户反馈 XH4-003);步数不够时界面先问一句。
         */
        FinishRecording,
    }

    companion object {
        val Huanger = PipControl(Operator.Huanger, Action.TakeOver)

        /** [recordingSteps]:正在录制路书时已录下的界面步数,没在录为 null。 */
        fun of(handControl: Boolean, stage: Takeover.Stage, status: ExchangeStatus?, recordingSteps: Int? = null): PipControl = when {
            handControl && recordingSteps != null -> PipControl(Operator.You, Action.FinishRecording, recordingSteps)
            handControl -> PipControl(Operator.You, Action.HandBackFromPip)
            stage != Takeover.Stage.None || status is ExchangeStatus.NeedsTakeover -> PipControl(Operator.You, Action.HandBackTakeover)
            status is ExchangeStatus.Paused && status.why == TaskGate.MOVED_AWAY -> PipControl(Operator.You, Action.HandBackResume)
            else -> Huanger
        }
    }
}
