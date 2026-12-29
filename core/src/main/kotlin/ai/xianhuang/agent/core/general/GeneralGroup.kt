package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.tool.AgentTool

/** 通用工具(不属于哪块屏):等待、回看、问用户、确认、交给用户、处理障碍、没办成就结束、查读知识与技能、按用户要求写下技能、记忆、查这个对话之前几轮的记录、查以前做过的事(跨对话的任务摘要)、把办成的带时间的事记到安排、把密码存进密码箱。按发给模型的顺序。 */
internal object GeneralGroup {
    val tools: List<AgentTool> = listOf(
        Wait, ViewPastScreens, ViewUserScreen, AskUser, RequestConfirmation, HandToUser, HandleObstacle, EndNotDone,
        KnowledgeSearch, KnowledgeRead, SkillSearch, SkillRead, SkillSave, MemorySearch, MemorySave, MemoryForget, ProfileEdit, HistoryRead, NoticesRead, TaskMemorySearch, TaskMemoryRead, ScheduleTask, PlanAdd, CycleCareTool, ai.xianhuang.agent.core.followup.DeliveryFollowupTool, ai.xianhuang.agent.core.ride.RideResultCardTool, ai.xianhuang.agent.core.order.OrderResultCardTool, ai.xianhuang.agent.core.order.PriceCompareCardTool, ai.xianhuang.agent.core.inquiry.InquiryCardTool, GetLocation, DeviceStatus, AppStorage, WebSearch, UpdatePlan, PriceTable, SpawnAgent, ToolLoad, ReadResult, VaultSave,
        ai.xianhuang.agent.core.settings.SettingsList, ai.xianhuang.agent.core.settings.SettingsSet, CheckNumbers,
    )
}
