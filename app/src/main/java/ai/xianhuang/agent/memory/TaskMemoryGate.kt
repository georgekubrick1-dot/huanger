package ai.xianhuang.agent.memory

import ai.xianhuang.agent.settings.MemorySwitches

/**
 * 跨对话任务摘要什么时候写、什么时候查(ADR 0025):同时满足才行——
 * 登录了、当前账号开着「云端同步」([cloudSync],账号设置里那一项,默认关)、本机明文属于当前账号、
 * 记忆总开关和「记住做过的事」都开着。缺一条就一条不写、也不给检索工具;已有的摘要留在本机(随账号封存),设置里照样能看、能删。
 */
object TaskMemoryGate {
    fun allowed(signedIn: Boolean, cloudSync: Boolean, plainIsOurs: Boolean, switches: MemorySwitches): Boolean =
        signedIn && cloudSync && plainIsOurs && switches.useMemory && switches.rememberTasks
}
