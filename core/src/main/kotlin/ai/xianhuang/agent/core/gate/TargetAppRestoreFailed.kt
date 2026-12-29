package ai.xianhuang.agent.core.gate

/** 目标 App 无法恢复到晃儿的屏幕,把原因交给模型,不再让用户一遍遍点「继续」(移植 Mika #840)。 */
class TargetAppRestoreFailed(val packageName: String, message: String) : Exception(message) {
    internal companion object { const val CODE = "target_app_restore_failed" }
}
