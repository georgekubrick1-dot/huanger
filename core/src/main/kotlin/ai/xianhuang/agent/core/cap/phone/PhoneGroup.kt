package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.uistate.ScreenFamily
import ai.xianhuang.agent.core.uistate.tools.ScreenTool
import ai.xianhuang.agent.core.tool.AgentTool

/** 手机能力的 id,也是手机那一套工具名字的前缀。 */
const val PHONE = "phone"

/** 手机读屏的 snapshotId 以它开头(端口的随机编号与稳定编号都是),看编号就知道是手机的。 */
const val PHONE_SNAPSHOT_PREFIX = "p"

/** 手机那一套屏幕工具:经验路线只记手机上的做法。 */
internal val PHONE_FAMILY = ScreenFamily(PHONE, snapshotPrefix = PHONE_SNAPSHOT_PREFIX, routable = true, sandboxCallable = true, ownPrompts = setOf("observe", "back", "scroll", "type_text", "clear_text"))

/** 手机专属的工具。 */
internal interface PhoneTool : AgentTool {
    override val capability: String get() = PHONE
    override val sandboxCallable: Boolean get() = true
}

/**
 * 手机一组:那一套屏幕工具(读屏、看图、点、滑、输入、按键、诊断屏幕),再加列出、打开 App 与链接,按住拖动,接管主屏回桌面(编辑桌面),
 * 标出任务结束时 App 留着还是关掉,经系统标准接口设闹钟、计时器、日程,转滚轮,和用户授权后把密码箱里的密码填进副屏上的密码框。按发给模型的顺序。
 */
internal object PhoneGroup {
    val tools: List<AgentTool> = ScreenTool.of(PHONE_FAMILY) + listOf(
        PhoneQuery, PhoneFind, PhoneExtract, PhoneCollect, PhoneWait, PhoneEventTool,
        PhoneDialog, PhoneGesture, PhoneDrag, SetWheel, PhoneRun, PhoneIntent, PhoneCommand, ListApps, LaunchApp, HomeScreen, AppAfterTask, ShareText, OpenLink,
        SetAlarm, SetTimer, ShowAlarms, ComposeSms, PhoneComparisonTool, PhoneParallelRunTool, AddCalendarEvent, BulkAddCalendarEvents, PhoneVaultFill,
    )
}
