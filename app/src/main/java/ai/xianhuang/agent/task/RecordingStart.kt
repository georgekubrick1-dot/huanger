package ai.xianhuang.agent.task

/**
 * 录制路书开录与「离开即停」的判定(见 docs/dev/route-recording.md)。
 *
 * 平时录制在闲晃的副屏上,画面在闲晃的小窗里,闲晃必须在用户眼前;闲晃退到后台就算离开(RecordingStop.AppLeft)。
 * 前台模式下 Agent 屏就是主屏(display 0,AgentDisplay.foreground):openApp 把目标 App 开到主屏,
 * 闲晃这时理应在后台,用户直接在主屏上示范,用胶囊顶部录制条上的「录完了」录完(0.6.14 RC1 起不再是接管条的「处理好了」)。0.6.14 荣耀 S5 之前一律要求闲晃在前台,
 * 前台模式下必然报 NoScreen cause=app_background,录不了。
 */
internal object RecordingStart {
    /** 开录时画面在不在用户眼前:主屏录制([onMain])时 App 就在主屏上,不看闲晃在不在前台。 */
    fun inFront(onMain: Boolean, huangerVisible: Boolean): Boolean = onMain || huangerVisible

    /** 闲晃退到后台要不要当成离开、停下录制:只在副屏录制时。 */
    fun watchesAppLeft(onMain: Boolean): Boolean = !onMain

    /** 开录前的确认卡:前台模式录在主屏上,不说「在副屏上打开」(0.6.14 X60 GT S5)。 */
    fun confirmCard(onMain: Boolean): Int = if (onMain) ai.xianhuang.agent.R.string.rec_confirm_card_foreground else ai.xianhuang.agent.R.string.rec_confirm_card
}

/** 录制是怎么结束的,换成给模型的 cause(见 RecordingResult.Rejected.cause):做不成路书时照实说,不归咎用户。 */
internal object RecordingEnd {
    /** [stop] 为 null 是用户点了「录完了」;别的停法(任务停了)为 null,不猜。为打字挪到过主屏优先:那是步数可能没记全的原因。 */
    fun cause(movedToMain: Boolean, stop: ai.xianhuang.agent.core.routebook.RecordingStop?): String? = when {
        movedToMain -> ai.xianhuang.agent.core.routebook.RecordingResult.MOVED_FOR_TYPING
        stop == null -> ai.xianhuang.agent.core.routebook.RecordingResult.FINISHED_BY_USER
        stop == ai.xianhuang.agent.core.routebook.RecordingStop.AppLeft -> ai.xianhuang.agent.core.routebook.RecordingResult.APP_LEFT
        stop == ai.xianhuang.agent.core.routebook.RecordingStop.AccessibilityOff -> ai.xianhuang.agent.core.routebook.RecordingResult.ACCESSIBILITY_OFF
        // 任务被停下等:不说成用户点了录完
        else -> null
    }
}
