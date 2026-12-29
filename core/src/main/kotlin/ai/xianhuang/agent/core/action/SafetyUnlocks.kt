package ai.xianhuang.agent.core.action

/**
 * 解除限制(0.7.1 安全设置呈现,设置 › 确认与解除限制):三项默认都关,用户看过风险说明、长按约 1.5 秒才开,任务进行中开不了。
 * - [systemSettings]:系统授权框的「允许」、系统开关、改系统设置的命令不再先问(见 [AskFirst.Kind.Permission]、[AskFirst.Kind.Toggle])。
 * - [secrets]:给用户没给过的号码发验证码不再先问(见 [AskFirst.Kind.SendCode])。付款验证(支付密码、指纹、人脸)不在此列,永远交用户本人。
 * - [ownApp]:可以在晃儿自己(闲晃)里点按、输入(见 [Decision.OwnApp])。
 *
 * 只在手机上有人的运行里生效:无人值守、子任务、渠道 / 定时发起的照旧不做,不因解除限制放宽。
 */
data class SafetyUnlocks(val systemSettings: Boolean = false, val secrets: Boolean = false, val ownApp: Boolean = false) {
    val any: Boolean get() = systemSettings || secrets || ownApp

    /** 这一类先问因解除限制而不用问。 */
    fun covers(kind: AskFirst.Kind): Boolean = when (kind) {
        AskFirst.Kind.Permission, AskFirst.Kind.Toggle -> systemSettings
        AskFirst.Kind.SendCode -> secrets
        // 付款、删提醒、单个任务询问的 App、替用户登录 / 同意协议、数据授权不能靠解除限制放开
        AskFirst.Kind.Payment, AskFirst.Kind.DeleteReminder, AskFirst.Kind.AppStep, AskFirst.Kind.Login,
        AskFirst.Kind.DataGrant, AskFirst.Kind.Call, AskFirst.Kind.InstallApp, AskFirst.Kind.RunningTimer, AskFirst.Kind.UninstallApp -> false
    }

    companion object {
        val NONE = SafetyUnlocks()
    }
}
