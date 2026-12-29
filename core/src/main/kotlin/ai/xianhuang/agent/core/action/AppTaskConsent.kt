package ai.xianhuang.agent.core.action

import java.util.concurrent.ConcurrentHashMap

/**
 * 「单个任务询问」的 App 在本任务里的答复(ADR 0063):用户在询问卡上同意过的不再问,明确不同意的不再问也不做。
 *
 * 一次任务一份:主任务和它派出的子任务(比价、同时办)共用,子任务问不到人,只认主任务里已经答过的;
 * 任务结束这一份就丢掉,不落盘、不带到「从断点继续」「重新开始」和下一条消息起的新任务里。
 * 没答、超时、卡片发不出去都不记(之后再到这个 App 里操作照常再问)。
 *
 * 和确认卡的「本次任务内都允许」([ai.xianhuang.agent.core.gate.ConfirmationGate],ADR 0062,只管不花钱的同类删除)、
 * 先问卡的「以后都允许」([AskFirstGrants])是互不相通的三份记录:这里同意了,不放行那两处要问的任何一步;反过来也一样。
 * 按包名记,几个子任务会同时读写。
 */
class AppTaskConsent {
    private val agreed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val declined: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 用户在询问卡上同意了:本任务里这个 App 不再问。 */
    fun agree(packageName: String) {
        declined -= packageName
        agreed += packageName
    }

    /** 用户在询问卡上明确不同意:本任务里这个 App 不再问,也不在它里面操作。 */
    fun decline(packageName: String) {
        agreed -= packageName
        declined += packageName
    }

    fun agreed(packageName: String): Boolean = packageName in agreed

    fun declined(packageName: String): Boolean = packageName in declined
}
