@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package ai.xianhuang.agent.account

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable

/*
 * 路书卡片执行侧的接口形状(0.7.2):回报、批量查状态、分享计分。
 * 卡片本身以 :core 的 [ai.xianhuang.agent.core.lushu.LushuCard] 为准;广场列表、详情、「用这个」、我的路书这些界面用的投影
 * 和客户端在 account/cardui(界面线程),卡片里的步骤、asks、触发等字段一律用 core 的类型。全部按可选解析、未知键忽略。
 */

/** 卡片状态(详情 state、批量查状态)。 */
object CardState {
    const val LIVE = "live"
    const val WITHDRAWN = "withdrawn"
    const val REMOVED = "removed"
    const val MISSING = "missing"
}

/** 执行回报的结局(POST …/result 的 outcome;achieved / pay_stop / wait_user 算成功)。 */
object CardRunOutcome {
    const val ACHIEVED = "achieved"
    const val PAY_STOP = "pay_stop"
    const val WAIT_USER = "wait_user"
    const val FAILED = "failed"
    const val USER_CANCEL = "user_cancel"
    val OK = setOf(ACHIEVED, PAY_STOP, WAIT_USER)
}

/** 回报里的一段(契约 §3.5)。 */
@Serializable
data class CardRunSegment(
    val n: Int,
    @kotlinx.serialization.SerialName("package") val packageName: String,
    val appVersion: String? = null,
    val result: String,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val ruleHit: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val replayHit: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val steps: Int = 0,
)

/**
 * 执行回报(POST /lushu/cards/:id/result)。不带账号号(服务端自己算去标识化的号)、不带原话和读到的值。
 * [trigger] manual / scheduled;没办成时 [stuckStep]、[stuckReason] 必填。
 */
@Serializable
data class CardRunReport(
    val useId: String,
    val outcome: String,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val trigger: String = "manual",
    val stuckStep: Int? = null,
    val stuckReason: String? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val segments: List<CardRunSegment> = emptyList(),
    val engine: String? = null,
) {
    init {
        require(outcome != CardRunOutcome.FAILED || (stuckStep != null && stuckReason != null)) { "failed report needs stuckStep and stuckReason" }
    }

    companion object {
        /** core 拼好的回报([ai.xianhuang.agent.core.lushu.CardRun.report])换成请求体。 */
        fun of(b: ai.xianhuang.agent.core.lushu.CardReportBody) = CardRunReport(b.useId, b.outcome, b.trigger, b.stuckStep, b.stuckReason,
            b.segments.map { CardRunSegment(it.n, it.packageName, it.appVersion, it.result, it.ruleHit, it.replayHit, it.steps) }, b.engine)
    }
}

/** 0.7.2 分享回包里新增的计分说明(ShareResult.scoring)。 */
@Serializable
data class ShareScoring(val track: String? = null, val credited: Boolean = false, val reason: String? = null)

/** 回报回包(只用 recorded;统计由界面线程的详情接口另取)。 */
@Serializable
data class CardReportResult(val recorded: Boolean = false)
