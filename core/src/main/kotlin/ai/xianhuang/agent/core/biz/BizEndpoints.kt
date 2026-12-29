package ai.xianhuang.agent.core.biz

/**
 * 业务后端的地址。App 只配一个根地址([root],如 `https://api.example.com`,也可以带路径前缀),所有接口用完整路径拼在它后面:
 * 晃儿接口 `根地址/v1/huanger/…`,官方模型 `根地址/v1/huanger/llm`,业务接口 `根地址/v1/…`、`根地址/account/…`,
 * WebSocket 把 http(s) 换成 ws(s)。见后端仓库 `docs/product/v1/App联调方案.md` 决定 2。
 */
class BizEndpoints(root: String) {
    val root: String = root.trim().trimEnd('/')

    /** 根地址后面接一段完整路径([path] 以 `/` 开头,可带查询串)。 */
    fun api(path: String): String = root + normalize(path)

    /** 晃儿接口:`根地址/v1/huanger` + [path]。 */
    fun huanger(path: String): String = api(HUANGER + normalize(path))

    /** 官方模型(OpenAI 兼容)的地址。 */
    val llm: String get() = huanger("/llm")

    /** WebSocket 地址:根地址的 http(s) 换成 ws(s),再接 [path]。 */
    fun ws(path: String): String = when {
        root.startsWith("https://") -> "wss://" + root.removePrefix("https://")
        root.startsWith("http://") -> "ws://" + root.removePrefix("http://")
        else -> root
    } + normalize(path)

    private fun normalize(path: String): String = if (path.isEmpty() || path.startsWith("/")) path else "/$path"

    companion object {
        const val HUANGER = "/v1/huanger"
        /** 实时推送(私聊、站内消息)的 WebSocket 路径。 */
        const val REALTIME_WS = "/ws"
    }
}
