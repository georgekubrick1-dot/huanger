package ai.xianhuang.agent.settings

import kotlinx.coroutines.flow.StateFlow

/** 主模型用闲晃官方的还是用户自己的。模型页经它切换,由账号([ai.xianhuang.agent.account.HuangerAccount])实现。 */
interface ModelSource {
    /** 在用自己的模型。 */
    val own: StateFlow<Boolean>

    /** 换到闲晃官方,记下自己的那套用途选择。没接上时留在自己的模型,返回 false。 */
    fun useOfficial(): Boolean

    /**
     * 换到自己的模型:先接回上次记下的用途选择,再做 [apply](例如选定一个主模型)。
     * 做完主模型仍不是自己的(从没选过)就还是官方,返回 false。
     */
    fun useOwn(apply: () -> Unit = {}): Boolean
}
