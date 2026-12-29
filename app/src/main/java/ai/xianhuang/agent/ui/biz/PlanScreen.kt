package ai.xianhuang.agent.ui.biz

import androidx.compose.runtime.Composable

/**
 * 超级日程(原生 Jetpack Compose,0.7.1 起全面取代 RN 安排页):
 * 融合手机系统日历、钉钉/飞书办公同步与群消息待确认收件箱、生理节律日历、晃儿定时任务与出行路线。
 * 保留默认参数签名兼容旧调用方,同时透传 [onOpenConversationAt]、[onAskHuanger]、[onSendToHuanger] 强化晃儿联动。
 */
@Composable
fun PlanScreen(
    open: (BizPage) -> Unit,
    onOpenConversation: (String) -> Unit,
    view: PlanView = PlanView.Timeline,
    onView: (PlanView) -> Unit = {},
    /** 0.7.2.1 起必填:默认值会把定位串丢掉。 */
    onOpenConversationAt: (String, String?) -> Unit,
    onAskHuanger: (String) -> Unit = {},
    onSendToHuanger: (String) -> Unit = onAskHuanger,
) {
    val c = rememberScheduleController()
    SuperAgendaScreen(
        scheduleController = c,
        open = open,
        onOpenConversation = onOpenConversation,
        onOpenConversationAt = onOpenConversationAt,
        onAskHuanger = onAskHuanger,
        onSendToHuanger = onSendToHuanger,
        view = view,
        onView = onView,
    )
    ScheduleDialogs(c, onOpenConversation, onOpenConversationAt)
}
