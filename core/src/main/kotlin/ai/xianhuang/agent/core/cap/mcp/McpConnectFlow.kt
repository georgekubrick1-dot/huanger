package ai.xianhuang.agent.core.cap.mcp

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 「连接应用」接入流程的纯逻辑部分:按目录声明排授权方式、把失败归成用户看得懂的几类。
 * 界面(app 的 ConnectedAppsScreen)只按这里给的结果走,不认具体是哪家服务。
 */
object McpConnectFlow {
    /** 粘贴整串地址输入框的虚拟字段 id(仅用于表单状态与错误展示)。 */
    const val PASTE_URL_FIELD_ID = "__paste_url__"
    private val TEMPLATE_SLOT = Regex("^\\{([a-z][a-z0-9_]{0,30})\\}$")
    private val SEGMENT = Regex("^[A-Za-z0-9._~-]{1,64}$")

    /**
     * 这个条目按什么顺序尝试授权:目录里的顺序,去掉 App 现在走不了的(预注册 client 没给的)。
     * 拉端([McpAuthType.App])留在第一位:真拉不起来(没装、对方 App 不接这个授权页)时由界面降级到下一种。
     */
    fun plan(connector: McpConnector): List<McpAuthMethod> = connector.methods.filter { it.usable }

    /** 当前生效授权方式是否声明了「粘贴完整地址」模式。 */
    fun usesPasteUrl(connector: McpConnector): Boolean = plan(connector).firstOrNull()?.pasteUrl == true

    /** 表单要填的字段(第一种能走的方式声明的),非密在前、密钥在后。 */
    fun fields(connector: McpConnector): List<McpConnectorField> =
        plan(connector).firstOrNull()?.fields.orEmpty().sortedBy { it.type == McpFieldType.Secret }

    /** 字段的初始值:目录给的默认值,已连过的用上次填的(密钥永远留空,不回显)。 */
    fun initialValues(connector: McpConnector, previous: Map<String, String> = emptyMap()): Map<String, String> =
        fields(connector).associate { f -> f.id to if (f.type == McpFieldType.Secret) "" else previous[f.id] ?: f.default }

    /** 按字段声明逐个校验;全对返回空表,否则 字段 id → 原因代号(required / format / option)。 */
    fun validate(connector: McpConnector, values: Map<String, String>): Map<String, String> =
        fields(connector).mapNotNull { f -> f.check(values[f.id].orEmpty())?.let { f.id to it } }.toMap()

    /**
     * 解析用户粘贴的整串接入地址(用于 `pasteUrl: true` 的服务,如钉钉 `https://mcp-gw.dingtalk.com/server/<id>?key=<密钥>`
     * 或企业微信 `https://qyapi.weixin.qq.com/mcp/v2/bot/<能力>?apikey=<密钥>`)。
     *
     * 校验要求:
     * 1. 必须是合法 `https://` URL,不含账号密码,host 与端口必须和条目 `url` 模板完全一致;
     * 2. 路径段数与模板一致,静态路径段逐段相等,`{字段id}` 段提取后满足安全路径段且通过对应字段的 `check()`;
     * 3. 若授权方式为 `key` 且密钥字段为 `query:<参数>`,从查询参数里提取该密钥并通过密钥字段 `check()`。
     */
    sealed interface PasteUrlResult {
        data class Ok(val values: Map<String, String>) : PasteUrlResult
        data class Invalid(val reason: String) : PasteUrlResult
    }

    fun parsePastedUrl(connector: McpConnector, rawUrl: String): PasteUrlResult {
        val text = rawUrl.trim()
        if (text.isEmpty()) return PasteUrlResult.Invalid("required")
        if (text.any { it.isWhitespace() }) return PasteUrlResult.Invalid("format")
        val method = plan(connector).firstOrNull() ?: return PasteUrlResult.Invalid("format")
        val actual = text.toHttpUrlOrNull() ?: return PasteUrlResult.Invalid("format")
        if (!actual.isHttps || actual.username.isNotEmpty() || actual.password.isNotEmpty()) {
            return PasteUrlResult.Invalid("format")
        }
        val probeUrl = connector.resolveUrl(connector.templateFields.associateWith { "x" })?.toHttpUrlOrNull()
            ?: return PasteUrlResult.Invalid("format")
        if (!actual.host.equals(probeUrl.host, ignoreCase = true) || actual.port != probeUrl.port) {
            return PasteUrlResult.Invalid("format")
        }
        val tplPath = connector.url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
        val tplSegments = tplPath.trim('/').takeIf { it.isNotEmpty() }?.split('/').orEmpty()
        val actualSegments = actual.pathSegments.filter { it.isNotEmpty() }
        if (tplSegments.size != actualSegments.size) return PasteUrlResult.Invalid("format")

        val extracted = LinkedHashMap<String, String>()
        method.fields.filter { it.type != McpFieldType.Secret && it.default.isNotEmpty() }.forEach { f ->
            extracted[f.id] = f.default
        }
        for (i in tplSegments.indices) {
            val tplSeg = tplSegments[i]
            val actSeg = actualSegments[i]
            val slot = TEMPLATE_SLOT.matchEntire(tplSeg)?.groupValues?.get(1)
            if (slot != null) {
                if (!SEGMENT.matches(actSeg)) return PasteUrlResult.Invalid("format")
                extracted[slot] = actSeg
            } else if (tplSeg != actSeg) {
                return PasteUrlResult.Invalid("format")
            }
        }

        method.secretField?.let { secret ->
            val queryPlacement = McpKeyPlacement.parse(secret.placement) as? McpKeyPlacement.Query
                ?: return PasteUrlResult.Invalid("format")
            val secretVal = actual.queryParameter(queryPlacement.param)?.trim().orEmpty()
            if (secretVal.isEmpty()) return PasteUrlResult.Invalid("format")
            extracted[secret.id] = secretVal
        }

        for (f in method.fields) {
            val err = f.check(extracted[f.id].orEmpty())
            if (err != null) return PasteUrlResult.Invalid("format")
        }
        return PasteUrlResult.Ok(extracted)
    }

    /** 连接失败的分类,界面据此给出原因和下一步。 */
    enum class Failure {
        /** Key / 令牌不对或过期(401、invalid key)。 */
        BadKey,
        /** 登录过期或被撤销,要重新授权。 */
        Reauthorize,
        /** 账号没有权限、没开通这项服务(403)。 */
        Forbidden,
        /** 网络不通、超时、DNS 失败。 */
        Network,
        /** 用户在授权页取消或没在时限内完成。 */
        Cancelled,
        /** 对方服务出错(5xx)或返回了看不懂的东西。 */
        Server,
        /** 授权服务暂不支持当前客户端注册或授权参数异常(如 oauth_registration_http_400),避免暴露内部英文码。 */
        OAuthProtocol,
        Other,
    }

    fun classify(error: Throwable, method: McpAuthType?): Failure {
        val chain = generateSequence(error) { it.cause }.take(6).toList()
        if (chain.any { it is java.net.UnknownHostException || it is java.net.SocketTimeoutException ||
                it is java.net.ConnectException || it is javax.net.ssl.SSLException || it is java.net.NoRouteToHostException }) {
            return Failure.Network
        }
        val msg = chain.mapNotNull { it.message }.joinToString(" ").lowercase()
        return when {
            "oauth_timeout" in msg || "access_denied" in msg || "oauth_cancel" in msg || "oauth_denied" in msg || "oauth_no_code" in msg -> Failure.Cancelled
            "oauth_login_required" in msg || "invalid_grant" in msg || "oauth_refresh" in msg || "oauth_state_mismatch" in msg -> Failure.Reauthorize
            "oauth_registration_" in msg || "oauth_no_registration" in msg || "oauth_metadata_" in msg ||
                "oauth_no_auth_server" in msg || "oauth_token_" in msg || "oauth_no_token" in msg ||
                "oauth_insecure_endpoint" in msg || "connector_not_supported" in msg -> Failure.OAuthProtocol
            Regex("http (401)\\b").containsMatchIn(msg) || "invalid api key" in msg || "invalid token" in msg ||
                "unauthorized" in msg || "key_format" in msg || "invalid_user_key" in msg ||
                "userkey_plat_nomatch" in msg || "user_key_recycled" in msg || "authentication failed" in msg ||
                "authfailure" in msg || "api key not valid" in msg || "850001" in msg ||
                "ak有误" in msg || "key格式错误" in msg || "鉴权失败" in msg || "未找到mcp实例" in msg ->
                if (method == McpAuthType.Key) Failure.BadKey else Failure.Reauthorize
            Regex("http (403)\\b").containsMatchIn(msg) || "forbidden" in msg || "permission" in msg ||
                "insufficient_privileges" in msg || "daily_query_over_limit" in msg -> Failure.Forbidden
            Regex("http 5\\d\\d\\b").containsMatchIn(msg) || "no response" in msg || "no result" in msg -> Failure.Server
            "timeout" in msg || "timed out" in msg || "unable to resolve host" in msg || "failed to connect" in msg -> Failure.Network
            else -> Failure.Other
        }
    }

    /**
     * 执行连接器声明的轻量只读探测([McpKeyProbe]):当服务端 `tools/list` 含探测工具时调一次,
     * 拦截握手阶段不校验 Key、调用阶段才拒绝(甚至 `isError=false` 返回「无实时天气信息」或 `errcode: 850001`)的无效 Key。
     */
    suspend fun verifyKeyProbe(connector: McpConnector, endpoint: McpEndpoint) {
        val probes = plan(connector).firstOrNull { it.type == McpAuthType.Key }?.allProbes.orEmpty()
        if (probes.isEmpty()) return
        val available = endpoint.tools().map { it.name }.toSet()
        val probe = probes.firstOrNull { it.tool in available } ?: return
        val res = endpoint.call(probe.tool, probe.args)
        val text = res.text.trim()
        val matchedReject = probe.rejectIfContains.firstOrNull { text.contains(it, ignoreCase = true) }
        if (!res.isError && matchedReject == null) return
        throw McpClientException(describeProbeFailure(text, matchedReject))
    }

    private fun describeProbeFailure(rawText: String, matchedReject: String?): String {
        val summary = rawText.replace(Regex("\\s+"), " ").trim().take(160)
        val lower = rawText.lowercase()
        return when {
            "userkey_plat_nomatch" in lower ->
                "Key 平台类型不匹配，请选择「Web 服务」类型的 Key（invalid api key: USERKEY_PLAT_NOMATCH）"
            "invalid_user_key" in lower || "user_key_recycled" in lower ->
                "Key 无效或已失效，请核对后重试（invalid api key: ${summary.ifEmpty { "INVALID_USER_KEY" }}）"
            "daily_query_over_limit" in lower || "access_too_frequent" in lower ->
                "Key 调用配额已用尽或超限（permission: $summary）"
            "insufficient_privileges" in lower ->
                "该 Key 未开通所需接口权限（permission: $summary）"
            "authentication failed" in lower || "ak有误" in lower || "app不存在" in lower ->
                "AK 无效或应用类型不是「服务端」（invalid api key: $summary）"
            matchedReject == "无实时天气信息" ->
                "Key 未通过实时天气探测（返回「无实时天气信息」），请确认已勾选 WebServiceAPI 并核对 Key（invalid api key）"
            else -> "invalid api key: ${summary.ifEmpty { matchedReject ?: "probe_failed" }}"
        }
    }
}
