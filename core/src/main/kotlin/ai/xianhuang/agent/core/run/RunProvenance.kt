package ai.xianhuang.agent.core.run

/** 谁启动这次运行；与单个动作的 Invoker 完全分开。 */
enum class RunOrigin { Ui, Channel, Trigger, Mcp, Child }

/** 用户能否在本次运行中及时处理提问或确认。 */
enum class Attendance { Present, Reachable, Unattended }

data class RunProvenance(
    val origin: RunOrigin = RunOrigin.Ui,
    val attendance: Attendance = Attendance.Present,
)

/**
 * 用户本人发起的任务:手机界面上发起([RunOrigin.Ui]),或用户在自己电脑上经 MCP / CLI 交来的([RunOrigin.Mcp])。
 * 0.7.2.7 起两者按同一种任务处理(分享路书、学技能、付款开关、续话都一样);付款最后的指纹 / 支付密码照旧由本人在手机上完成
 * (PaymentAuth 不看来源),要用户点的确认卡、付款卡也只能在手机上答(见 RemoteStatus)。
 * 渠道、定时、子任务不算。有人没人在场另看 [Attendance]。
 */
val RunOrigin.byUser: Boolean get() = this == RunOrigin.Ui || this == RunOrigin.Mcp
