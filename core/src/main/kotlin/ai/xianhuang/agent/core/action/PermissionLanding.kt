package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.prompt.Feedback
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 用户在先问卡上允许过之后,晃儿在系统授权框上点的那一下有没有落到框上。
 *
 * 0.7.1.2 回归 2 PLD110(run 20261121-021055-hpevnu,包 531bef5d3):高德在晃儿的副屏上弹出 AOSP 定位授权框
 * (com.android.permissioncontroller,树读不到)。用户在卡上选「允许这一次」(`ask_first permission:location once`),
 * 晃儿按 OCR 中心点「仅本次使用时允许」,结果 `ok:true changed:false effect.kind=no_effect`——副屏上注入的点按被授权框忽略
 * (同 [ai.xianhuang.agent.core.agent.PermissionPageTaps] 记的荣耀 / OPPO 现象),高德仍没拿到定位。
 * 执行层只把它当普通的「没变化」交给模型,「允许这一次」已经用掉,模型换着法再点,同一张卡又弹了一次。
 *
 * 现在执行层核对这一下:
 * - [Result.Landed]:界面变了(框关了、换页了),或端口说不出有没有变化,照常;
 * - [Result.NoEffect]:点下去了但框还在、界面没变:明确失败(`permission_not_landed`),本任务里这一类不再点、不再问,
 *   交给用户亲手点(hand_to_user);
 * - [Result.NotSent]:这一下没派发出去(编号过期、投递前核对没过):用户的允许带到紧接着的那一下(只带一次)。
 */
object PermissionLanding {
    const val NOT_LANDED = "permission_not_landed"

    enum class Result { Landed, NoEffect, NotSent }

    fun of(content: JsonObject, changed: Boolean?, notDispatched: Boolean = false): Result {
        val ok = !StatusRead.isError(content)
        val kind = ((content["effect"] as? JsonObject)?.get("kind") as? JsonPrimitive)?.contentOrNull
        val executed = (content["executed"] as? JsonPrimitive)?.contentOrNull != "false"
        if (changed == true) return Result.Landed
        if (notDispatched || !executed || (!ok && kind == null)) return Result.NotSent
        if (changed == false || kind == NO_EFFECT) return Result.NoEffect
        return Result.Landed
    }

    /** 没落到框上:改成明确的失败,保留原来的效果、屏幕,告诉模型交给用户亲手点。 */
    fun notLanded(content: JsonObject, hit: AskFirst.Hit): JsonObject = JsonObject(content + mapOf(
        "ok" to JsonPrimitive(false),
        "error" to JsonPrimitive(NOT_LANDED),
        "category" to JsonPrimitive(hit.category),
        "subject" to JsonPrimitive(hit.subject),
        "message" to JsonPrimitive(Feedback.format("permission_not_landed.tap", "subject" to hit.subject, "app" to (hit.app ?: "the app"))),
        "recoverable" to JsonPrimitive(false),
        "counts_as_failure" to JsonPrimitive(false),
    ) - "hint")

    private const val NO_EFFECT = "no_effect"
}
