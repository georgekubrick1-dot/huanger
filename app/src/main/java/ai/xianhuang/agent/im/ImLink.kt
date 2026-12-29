package ai.xianhuang.agent.im

/**
 * JuggleIM 接收通道(只收不发,ADR 0022:发消息一律调后端,SDK 的发送接口不准用)。
 * 安卓实现是 [JuggleImLink];测试里换成假的。回调可能在任意线程。
 */
interface ImLink {
    fun connect(session: ImSession, listener: Listener)
    /** [clearLocal]:同时清掉 SDK 的本地消息库(退出登录、换账号时)。 */
    fun disconnect(clearLocal: Boolean = false)

    interface Listener {
        fun onMessage(message: SdkMessage)
        fun onState(state: ImLinkState)
        /** 令牌失效、被封禁、被踢:由仓库重新取一次令牌;[code] 是 JuggleIM 错误码。 */
        fun onAuthFailed(code: Int)
    }
}
