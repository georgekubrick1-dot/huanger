package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.ui.Exchange
import ai.xianhuang.agent.ui.HuangerMood
import ai.xianhuang.agent.ui.HuangerMoods

/**
 * 悬浮球上晃儿形象此刻的样子(0.7.2.7):和对话页顶栏同一套形象([ai.xianhuang.agent.ui.HuangerFace])、同一套状态。
 *
 * - 进行中的那件事有这一轮的样子([exchange])时按顶栏同一个算法 [HuangerMoods.ofStatus] 推(思考中、正在输出、操作手机、等你决定),
 *   点了停止还在收尾的是停止;
 * - 没有时按胶囊的状态推:要你处理、App 交到你手上、等条件都是等你决定,在跑是操作手机;
 * - 办好了 / 没办成 / 已停止各自是完成、出错、停止;
 * - 空闲、只有提醒条数、后台网页运行中都是待命。
 *
 * 胶囊上不显示「听你说」「无网络」:按住胶囊说话时胶囊自己放大加蓝边,网络状态不在胶囊的输入里。
 */
object CapsuleMood {
    fun of(kind: CapsuleKind, exchange: Exchange? = null): HuangerMood = when (kind) {
        CapsuleKind.Done -> HuangerMood.Done
        CapsuleKind.Failed -> HuangerMood.Failed
        CapsuleKind.Cancelled -> HuangerMood.Stopped
        CapsuleKind.Idle, CapsuleKind.Notice, CapsuleKind.KeptPage -> HuangerMood.Idle
        CapsuleKind.HandedOver, CapsuleKind.Recording,
        CapsuleKind.NeedTakeover, CapsuleKind.NeedConfirm, CapsuleKind.NeedAnswer, CapsuleKind.NeedStep,
        CapsuleKind.Held -> HuangerMood.Asking
        CapsuleKind.Running -> exchange?.let(::fromExchange) ?: HuangerMood.Operating
    }

    /** 在跑的这一轮按顶栏的算法;推出来不是「在干活」的(状态刚换、这一轮还没跟上)按操作手机。 */
    private fun fromExchange(ex: Exchange): HuangerMood? {
        if (ex.stopping) return HuangerMood.Stopped
        return when (val m = HuangerMoods.ofStatus(ex.status, ex.waitingForModel, hasDraft = ex.draft != null)) {
            HuangerMood.Thinking, HuangerMood.Speaking, HuangerMood.Operating -> m
            else -> null
        }
    }
}
