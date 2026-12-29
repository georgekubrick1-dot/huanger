package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.cap.phone.pagerule.CardsMode

/**
 * 副屏提速对照评测的三档(DESIGN §9.1;EvalRunTest `-e evalTier A|B|C`):同机、同号、同题,只切这三样。
 * - A 纯模型:规则总闸关、页面卡片 off、路书回放关。
 * - B 规则 + 模型:总闸开(清障)、卡片 act(页面流引擎执行)、回放关。
 * - C 路书 + 规则 + 模型:B 再开回放(同号先跑 A 组办成的题沉淀路书)。
 * 其余提速开关三档一致,由 evalFlags 统一给。
 */
enum class SideAccelTier(val rulesOn: Boolean, val cards: CardsMode, val replay: Boolean) {
    A(false, CardsMode.Off, false),
    B(true, CardsMode.Act, false),
    C(true, CardsMode.Act, true);

    /** 在评测统一给的开关上只改回放这一项。 */
    fun apply(flags: SpeedFlags): SpeedFlags = flags.copy(replay = replay)

    companion object {
        /** 统一步数上限(三档、各场景一样)。 */
        const val STEP_CAP = 45

        fun parse(s: String?): SideAccelTier? = entries.firstOrNull { it.name.equals(s?.trim(), ignoreCase = true) }
    }
}
