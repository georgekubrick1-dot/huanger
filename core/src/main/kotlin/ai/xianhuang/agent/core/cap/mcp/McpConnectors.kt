package ai.xianhuang.agent.core.cap.mcp

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 「连接应用」目录:预置的远程 MCP 服务。数据在 `connectors/mcp-connectors.json`,格式见
 * docs/dev/connectors-schema.md(schema 4);每条都核实过官方端点与鉴权方式。
 *
 * App 端的接入流程只认这份数据:新增一个 MCP 只加一条 JSON,不改代码。目录可以由后端
 * `GET /v1/huanger/connectors/catalog` 下发新版本替换([McpConnectorCatalog.newer]),拿不到时用打包的这份。
 * 解析对未知字段宽容、对坏条目整条丢弃;旧格式(schema 1、2)读进来时转成 schema 3/4。
 */
@Serializable
data class McpConnectorCatalog(
    /** 数据格式版本;App 只认 [SCHEMA] 及以下,更高的整份不用、退回打包的。 */
    val schema: Int = SCHEMA,
    /** 目录本身的修订号,远程版本比打包的大才替换。 */
    val revision: Int = 0,
    val updated: String = "",
    val categories: List<String> = emptyList(),
    val connectors: List<McpConnector> = emptyList(),
) {
    fun byId(id: String): McpConnector? = connectors.firstOrNull { it.id == id }

    /** 只留 App / 服务官方自己出的条目([McpConnector.official]);应用商店精简包只用这一份。 */
    fun officialOnly(): McpConnectorCatalog {
        val ok = connectors.filter { it.official }
        return copy(connectors = ok, categories = categories.filter { cat -> ok.any { it.category == cat } })
    }

    /**
     * 按分类、地区、提供方与关键词筛选:关键词匹配名称、中文名、说明和分类,不分大小写;
     * [region] 为 null 不限地区,[provider] 为 null 不限提供方(0.7.0.3「第三方 MCP」筛选项传 [McpConnectorProvider.Community])。
     */
    fun filter(category: String?, query: String, region: McpConnectorRegion? = null, provider: McpConnectorProvider? = null): List<McpConnector> {
        val q = query.trim().lowercase()
        return connectors.filter { c ->
            (category == null || c.category == category) &&
                (region == null || c.region == region) &&
                (provider == null || c.provider == provider) &&
                (q.isEmpty() || listOfNotNull(c.name, c.nameZh, c.description.zh, c.description.en, c.category, c.id)
                    .any { it.lowercase().contains(q) })
        }
    }

    /**
     * 给一条服务器配置签发「目录官方服务」豁免:[catalogId] 在目录里、能连(隐藏的、即将支持的都不算)、
     * 且为官方提供([McpConnector.provider] == [McpConnectorProvider.Official]),
     * 同时 [configuredUrl] 规范化后的 host+path 和目录端点(模板按字段填好后)完全一致。
     * 第三方开源(community)、手动添加的、目录里没有的、地址被改过的都返回 null,照旧走 [McpNonPaymentContract] 闸门。
     */
    fun officialBinding(catalogId: String?, configuredUrl: String): McpCatalogBinding? {
        val connector = catalogId?.let(::byId)?.takeIf { it.connectable && !it.isCommunity } ?: return null
        val actual = mcpEndpointKey(configuredUrl) ?: return null
        if (!connector.endpointMatches(actual)) return null
        return McpCatalogBinding(connector.id, revision, actual)
    }

    companion object {
        const val SCHEMA = 4
        const val RESOURCE = "/connectors/mcp-connectors.json"
        private val json = Json { ignoreUnknownKeys = true; isLenient = false; coerceInputValues = true }

        /**
         * 解析一份目录;条目不合规(缺端点、非 HTTPS、id 重复、Key 类没说放哪……)的整条丢弃,
         * 不让一条坏数据拖垮整页。格式版本比 App 新时返回 null。
         */
        fun parse(text: String): McpConnectorCatalog? {
            val tree = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
            val schema = (tree["schema"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: SCHEMA
            if (schema > SCHEMA) return null
            val upgraded = if (schema < 3) McpConnectorLegacy.upgrade(tree) else tree
            // 逐条解码:一条写坏(类型不对)只丢这一条
            val connectors = (upgraded["connectors"] as? JsonArray).orEmpty().mapNotNull { el ->
                runCatching { json.decodeFromJsonElement(McpConnector.serializer(), el) }.getOrNull()
            }
            val raw = runCatching {
                json.decodeFromJsonElement(serializer(), JsonObject(upgraded - "connectors"))
            }.getOrNull() ?: return null
            val seen = HashSet<String>()
            val ok = connectors.filter { c -> c.problem() == null && seen.add(c.id) }
            val cats = raw.categories.ifEmpty { ok.map { it.category }.distinct() }
            return raw.copy(connectors = ok, categories = cats.filter { cat -> ok.any { it.category == cat } })
        }

        /** 打包在 core 里的那份;读不到时是空目录。 */
        fun bundled(): McpConnectorCatalog =
            McpConnectorCatalog::class.java.getResourceAsStream(RESOURCE)?.use { parse(it.readBytes().toString(Charsets.UTF_8)) }
                ?: McpConnectorCatalog()

        /** 远程下发的和打包的之间选一份:远程能解析且修订号更新才用。 */
        fun newer(bundled: McpConnectorCatalog, remote: String?): McpConnectorCatalog {
            val r = remote?.let(::parse) ?: return bundled
            return if (r.revision > bundled.revision && r.connectors.isNotEmpty()) r else bundled
        }
    }
}

@Serializable
data class McpConnectorText(val zh: String = "", val en: String = "") {
    fun pick(chinese: Boolean): String = if (chinese) zh.ifBlank { en } else en.ifBlank { zh }
}

/** 一个条目的主要连接方式(由 [McpConnector.auth] 推出,给界面标签和旧代码用)。 */
@Serializable
enum class McpConnectorAuth {
    /** 不用登录,点一下就连。 */
    @SerialName("none") None,
    /** OAuth 2.1 + 动态注册客户端(RFC 7591)。 */
    @SerialName("oauth-dcr") OAuthDcr,
    /** OAuth,但服务方不开放动态注册,要事先登记 client;目录没给 client 时灰显「即将支持」。 */
    @SerialName("oauth-client") OAuthClient,
    /** 用户自己去服务方后台申请 Key / 个人令牌后填进来。 */
    @SerialName("key") Key,
}

/** 服务所属地区:国内(cn)或国际(intl)。页面按用户所在地区默认显示一边。 */
@Serializable
enum class McpConnectorRegion {
    @SerialName("cn") Cn,
    @SerialName("intl") Intl,
}

/** 大陆网络下能否直连。只有实测或厂商写明的才写 yes/no,其余 unknown。 */
@Serializable
enum class McpConnectorReach {
    @SerialName("yes") Yes,
    @SerialName("no") No,
    @SerialName("unknown") Unknown,
}

/** 条目提供方:厂商官方(official)或开源社区第三方(community)。 */
@Serializable
enum class McpConnectorProvider {
    @SerialName("official") Official,
    @SerialName("community") Community,
}

/** 条目在页面上的状态。 */
@Serializable
enum class McpConnectorStatus {
    /** 正常显示、能连。 */
    @SerialName("available") Available,
    /** 显示但灰掉,写「即将支持」(如要预注册 client 的)。 */
    @SerialName("soon") Soon,
    /** 不显示(收付款类)。 */
    @SerialName("hidden") Hidden,
}

/** 授权方式,按 [McpConnectorAuthSpec.methods] 的顺序优先。 */
@Serializable
enum class McpAuthType {
    /** 不用授权。 */
    @SerialName("none") None,
    /** 拉起对方 App 授权:授权页是对方 App 登记的 App Link,装了就由 App 打开;没装降级到下一种。 */
    @SerialName("app") App,
    /** 网页登录授权:Custom Tabs + OAuth(PKCE + 动态注册或预注册 client)。 */
    @SerialName("oauth") OAuth,
    /** 网页登录取 Key:打开对方控制台建 Key 的页面,用户回来粘贴。 */
    @SerialName("key") Key,
}

/** 表单字段类型。 */
@Serializable
enum class McpFieldType {
    @SerialName("text") Text,
    /** 密钥:输入框遮挡,存进 Android Keystore 加密区,不进日志、配置和健康状态。 */
    @SerialName("secret") Secret,
    @SerialName("select") Select,
    /** 地区/站点:和 select 一样从 [McpConnectorField.options] 里选,单列出来好给图标和默认值。 */
    @SerialName("region") Region,
}

@Serializable
data class McpFieldOption(val value: String, val label: McpConnectorText = McpConnectorText())

/**
 * 接入表单的一个字段。非密字段填进端点模板 `{id}`;密钥字段按 [placement] 放进请求
 * (`bearer` | `header:<名>` | `query:<参数>`,见 [McpKeyPlacement])。
 */
@Serializable
data class McpConnectorField(
    val id: String,
    val type: McpFieldType = McpFieldType.Text,
    val label: McpConnectorText = McpConnectorText(),
    val description: McpConnectorText = McpConnectorText(),
    val default: String = "",
    /** 整串匹配的正则;填的内容不符就不让保存,并提示格式。 */
    val pattern: String? = null,
    val helpUrl: String = "",
    val required: Boolean = true,
    val options: List<McpFieldOption> = emptyList(),
    /** 只对 secret:放在请求的哪里。 */
    val placement: String? = null,
) {
    /** 按格式校验;合格为 null,否则是给用户看的原因代号(`required` / `format` / `option`)。 */
    fun check(value: String): String? {
        val v = value.trim()
        if (v.isEmpty()) return if (required) "required" else null
        if ((type == McpFieldType.Select || type == McpFieldType.Region) && options.none { it.value == v }) return "option"
        pattern?.let { p -> if (runCatching { !Regex(p).matches(v) }.getOrDefault(true)) return "format" }
        return null
    }
}

/**
 * 连接保存前的轻量只读探测:部分 Key 类 MCP(如高德、百度、腾讯地图)在 `initialize` 和 `tools/list`
 * 阶段不校验 Key,只有实际调一次工具才返回鉴权结果(甚至在 `ok=true` 文本里返回「无实时天气信息」)。
 * 声明 [probe] 后,保存/检测连接时若服务端工具列表包含 [tool],会用 [args] 调一次确认 Key 真正可用。
 */
@Serializable
data class McpKeyProbe(
    val tool: String,
    val args: JsonObject = JsonObject(emptyMap()),
    /** 即使 `isError=false`,返回文本包含任一子串(忽略大小写)也视为探测未通过(如腾讯地图假 Key 回「无实时天气信息」)。 */
    val rejectIfContains: List<String> = emptyList(),
)

/** 一种授权方式的参数。 */
@Serializable
data class McpAuthMethod(
    val type: McpAuthType,
    /** app:能接管授权页的对方 App 包名(按授权页域名的 assetlinks.json 核过)。 */
    val packages: List<String> = emptyList(),
    /** app/oauth:是否用动态注册(RFC 7591)。false 时要有 [clientId](预注册的 client)。 */
    val dcr: Boolean = true,
    val clientId: String? = null,
    /** 预注册 client 登记的回调地址;没给用本机回环地址。 */
    val redirectUri: String? = null,
    val scopes: List<String> = emptyList(),
    /** key:对方控制台创建 Key 的页面(深链到具体页)。 */
    val keyUrl: String = "",
    /** key:页面上给出的分步说明。 */
    val steps: List<McpConnectorText> = emptyList(),
    /** 表单字段(key 必有一个 secret;其他方式可以有非密字段,填进端点模板)。 */
    val fields: List<McpConnectorField> = emptyList(),
    /**
     * 为 true 时接入表单只显示一个「粘贴完整地址」输入框:用户粘贴服务方签发的整串 URL
     * (如 `https://mcp-gw.dingtalk.com/server/<id>?key=<密钥>`),App 自动按端点模板和查询参数拆出字段与密钥。
     */
    val pasteUrl: Boolean = false,
    /** `pasteUrl: true` 时输入框下方展示的可选格式说明(如示例 URL)。 */
    val pasteDescription: McpConnectorText = McpConnectorText(),
    /** key:保存/检测连接时额外执行的轻量只读工具探测。 */
    val probe: McpKeyProbe? = null,
    /** key:多能力端点(如企业微信按路径段分能力)可声明多个探测,命中服务端首个可用工具时执行。 */
    val probes: List<McpKeyProbe> = emptyList(),
) {
    /** 这种方式 App 现在能不能走:OAuth 要么动态注册,要么目录给了预注册的 client。 */
    val usable: Boolean get() = when (type) {
        McpAuthType.None, McpAuthType.Key -> true
        McpAuthType.App, McpAuthType.OAuth -> dcr || !clientId.isNullOrBlank()
    }

    val secretField: McpConnectorField? get() = fields.firstOrNull { it.type == McpFieldType.Secret }

    val allProbes: List<McpKeyProbe> get() = listOfNotNull(probe) + probes
}

@Serializable
data class McpConnectorAuthSpec(val methods: List<McpAuthMethod> = emptyList())

/**
 * 旧代码看到的 Key 说明(schema 2 的 `key`):从 Key 方式的密钥字段推出来。
 * - `bearer`:`Authorization: Bearer <key>`;
 * - `header:<名字>`:原样放进这个请求头;
 * - `query:<参数>`:拼到地址的查询参数里。地址里不存 Key,连接时才拼。
 */
data class McpConnectorKey(
    val placement: String = "bearer",
    val label: McpConnectorText = McpConnectorText(),
    val helpUrl: String = "",
) {
    fun valid(): Boolean = McpKeyPlacement.parse(placement) != null
}

@Serializable
data class McpConnector(
    val id: String,
    val name: String,
    val nameZh: String? = null,
    /** 图标地址(https);兼容 `iconUrl` 与旧 `icon`,没有时界面用名字首字占位。 */
    val iconUrl: String? = null,
    val icon: String? = null,
    val category: String,
    val region: McpConnectorRegion = McpConnectorRegion.Intl,
    val description: McpConnectorText = McpConnectorText(),
    /** 端点模板:可以带 `{字段id}`(只允许在路径里),由表单的非密字段填。 */
    val url: String,
    /** streamable-http | http-sse */
    val transport: String = "streamable-http",
    @SerialName("auth") val authSpec: McpConnectorAuthSpec = McpConnectorAuthSpec(),
    /** 官方文档要求的固定请求头(非密,如腾讯会议的 `X-Skill-Version`);Key 另放。 */
    val headers: Map<String, String> = emptyMap(),
    /** 默认只暴露这些工具;null 为全部。 */
    val allowedTools: List<String>? = null,
    /** 能力说明,卡片上标出来:`trading`(可下单交易)。 */
    val capabilities: List<String> = emptyList(),
    val status: McpConnectorStatus = McpConnectorStatus.Available,
    val mainland: McpConnectorReach = McpConnectorReach.Unknown,
    /** 提供方:`official`(默认,官方出品) | `community`(开源社区第三方,不拿官方豁免且连接前弹声明)。 */
    val provider: McpConnectorProvider = McpConnectorProvider.Official,
    /** 第三方开源条目的 GitHub 仓库地址(`https://github.com/<owner>/<repo>`)。 */
    val repo: String? = null,
    /** 第三方开源条目的 GitHub star 数快照。 */
    val stars: Int? = null,
    /** 第三方服务对应的上游应用名(用于「不是 <应用名> 官方出品」声明);未填时回退 [displayName]。 */
    val targetApp: McpConnectorText = McpConnectorText(),
    /** 官方文档或官方仓库;核实端点的来源。 */
    val source: String,
    /**
     * 这个 MCP 是不是该 App / 服务的官方自己出的(服务端目录标注;没写为 false)。
     * 应用商店精简包只列、只连 official=true 的条目(见 docs/dev/store-build.md)。
     */
    val official: Boolean = false,
) {
    /** 测试和旧调用用的简写:按 schema 2 的 auth/key/oneTap/trading 拼出一条。 */
    constructor(
        id: String, name: String, category: String, url: String, auth: McpConnectorAuth, source: String,
        nameZh: String? = null, key: McpConnectorKey? = null, oneTap: Boolean = true, trading: Boolean = false,
        headers: Map<String, String> = emptyMap(), region: McpConnectorRegion = McpConnectorRegion.Intl,
        transport: String = "streamable-http", description: McpConnectorText = McpConnectorText(),
    ) : this(
        id = id, name = name, nameZh = nameZh, category = category, region = region, description = description, url = url,
        transport = transport, authSpec = McpConnectorLegacy.spec(auth, key), headers = headers,
        capabilities = if (trading) listOf(CAP_TRADING) else emptyList(),
        status = when {
            !oneTap -> McpConnectorStatus.Hidden
            auth == McpConnectorAuth.OAuthClient -> McpConnectorStatus.Soon
            else -> McpConnectorStatus.Available
        },
        source = source,
    )

    fun displayName(chinese: Boolean): String = if (chinese) nameZh ?: name else name

    /** 第三方声明里展示的 `<应用名>`:优先取 [targetApp],没写则回退显示名。 */
    fun upstreamAppName(chinese: Boolean): String = targetApp.pick(chinese).ifBlank { displayName(chinese) }

    val isCommunity: Boolean get() = provider == McpConnectorProvider.Community

    /** 有效图标地址:`iconUrl` 优先,其次兼容 `icon`。 */
    val resolvedIconUrl: String? get() = (iconUrl ?: icon)?.takeIf { it.isNotBlank() }

    val methods: List<McpAuthMethod> get() = authSpec.methods

    /** 主要连接方式:第一种能走的(都不能走时取第一种)。 */
    val auth: McpConnectorAuth get() {
        val m = methods.firstOrNull { it.usable } ?: methods.firstOrNull() ?: return McpConnectorAuth.None
        return when (m.type) {
            McpAuthType.None -> McpConnectorAuth.None
            McpAuthType.Key -> McpConnectorAuth.Key
            McpAuthType.App, McpAuthType.OAuth -> if (m.usable) McpConnectorAuth.OAuthDcr else McpConnectorAuth.OAuthClient
        }
    }

    /** Key 方式的密钥字段(旧代码的 `key`);不是 Key 方式时为 null。 */
    val key: McpConnectorKey? get() {
        if (auth != McpConnectorAuth.Key) return null
        val f = methods.first { it.type == McpAuthType.Key }.secretField ?: return null
        return McpConnectorKey(f.placement.orEmpty(), f.label, f.helpUrl)
    }

    /** 进不进列表;false 的只在报告里列出(收付款类)。 */
    val oneTap: Boolean get() = status != McpConnectorStatus.Hidden

    /** 能不能从页面直接连上:显示着、不是「即将支持」、至少有一种 App 现在能走的授权方式。 */
    val connectable: Boolean get() = status == McpConnectorStatus.Available && methods.any { it.usable }

    val trading: Boolean get() = CAP_TRADING in capabilities

    /** 端点模板里引用的字段 id。 */
    val templateFields: Set<String> get() = TEMPLATE.findAll(url).map { it.groupValues[1] }.toSet()

    /** 把非密字段填进端点模板;值只能是一个路径段里的安全字符。 */
    fun resolveUrl(values: Map<String, String>): String? {
        var bad = false
        val out = TEMPLATE.replace(url) { m ->
            val v = values[m.groupValues[1]]?.trim().orEmpty()
            if (!SEGMENT.matches(v)) bad = true
            v
        }
        return out.takeUnless { bad }
    }

    /** 实际地址(规范化后)是不是这个条目的官方端点(模板段可以是任意一个安全路径段)。 */
    fun endpointMatches(endpointKey: String): Boolean {
        if (templateFields.isEmpty()) return mcpEndpointKey(url) == endpointKey
        // 把模板段换成通配后整串比:host、端口、其余路径段都必须一模一样
        val parts = mcpEndpointKey(TEMPLATE.replace(url, SLOT))?.split(SLOT) ?: return false
        val pattern = parts.joinToString("[A-Za-z0-9._~-]{1,64}") { Regex.escape(it) }
        return Regex("^$pattern$").matches(endpointKey)
    }

    /** 不合规时返回原因;合规为 null。 */
    fun problem(): String? {
        if (!Regex("^[a-z0-9][a-z0-9-]{1,40}$").matches(id)) return "bad id"
        if (name.isBlank() || category.isBlank()) return "missing name/category"
        val probe = resolveUrl(templateFields.associateWith { "x" }) ?: return "bad url"
        val u = probe.toHttpUrlOrNull() ?: return "bad url"
        if (!u.isHttps) return "url must be https"
        if (u.username.isNotEmpty() || u.password.isNotEmpty()) return "url must not carry user info"
        // 模板只许出现在路径里,host 必须写死(豁免按 host 核对)
        if (TEMPLATE.containsMatchIn(url.substringBefore("://", "") + url.substringAfter("://").substringBefore('/'))) return "template outside path"
        if (transport !in setOf("streamable-http", "http-sse")) return "bad transport"
        if (!source.startsWith("https://")) return "missing source"
        iconUrl?.let { if (!it.startsWith("https://")) return "bad iconUrl" }
        icon?.let { if (!it.startsWith("https://")) return "bad icon" }
        if (isCommunity) {
            if (repo.isNullOrBlank() || !GITHUB_REPO.matches(repo)) return "missing community repo"
            if (stars == null || stars <= 0) return "missing community stars"
        } else {
            repo?.let { if (!it.startsWith("https://")) return "bad repo" }
            stars?.let { if (it < 0) return "bad stars" }
        }
        if (methods.isEmpty()) return "no auth method"
        for (m in methods) {
            if (m.fields.map { it.id }.toSet().size != m.fields.size) return "duplicate field"
            if (m.fields.any { !FIELD_ID.matches(it.id) }) return "bad field id"
            if (m.fields.any { f -> f.pattern != null && runCatching { Regex(f.pattern) }.isFailure }) return "bad pattern"
            if (m.fields.any { f -> (f.type == McpFieldType.Select || f.type == McpFieldType.Region) && f.options.isEmpty() }) return "select without options"
            val secrets = m.fields.filter { it.type == McpFieldType.Secret }
            when (m.type) {
                McpAuthType.Key -> {
                    if (secrets.size != 1 || McpKeyPlacement.parse(secrets.single().placement) == null) return "key placement missing"
                    if (m.keyUrl.isNotEmpty() && !m.keyUrl.startsWith("https://")) return "bad key url"
                    for (p in m.allProbes) {
                        if (!PROBE_TOOL.matches(p.tool) || p.rejectIfContains.any { it.isBlank() }) return "bad key probe"
                    }
                }
                else -> {
                    if (secrets.isNotEmpty()) return "key given for non-key auth"
                    if (m.allProbes.isNotEmpty()) return "probe given for non-key auth"
                }
            }
            if (m.pasteUrl) {
                val queryKey = m.type == McpAuthType.Key && McpKeyPlacement.parse(m.secretField?.placement) is McpKeyPlacement.Query
                if (m.type == McpAuthType.Key && !queryKey) return "pasteUrl requires query key placement"
                if (templateFields.isEmpty() && !queryKey) return "pasteUrl without url parts"
                val nonSecretExtra = m.fields.filter { it.type != McpFieldType.Secret && it.id !in templateFields && it.required && it.default.isEmpty() }
                if (nonSecretExtra.isNotEmpty()) return "pasteUrl has unmapped required field"
            }
            if (m.type == McpAuthType.App && (m.packages.isEmpty() || m.packages.any { !PACKAGE.matches(it) })) return "bad app package"
            // 端点模板里引用的字段每种方式都要有(非密)
            if (!templateFields.all { t -> m.fields.any { it.id == t && it.type != McpFieldType.Secret } }) return "template field missing"
        }
        if (headers.keys.any { !Regex("^[A-Za-z0-9-]{1,40}$").matches(it) || it.equals("Authorization", true) }) return "bad header"
        return null
    }

    companion object {
        const val CAP_TRADING = "trading"
        private const val SLOT = "__slot__"
        private val TEMPLATE = Regex("\\{([a-z][a-z0-9_]{0,30})\\}")
        private val SEGMENT = Regex("^[A-Za-z0-9._~-]{1,64}$")
        private val FIELD_ID = Regex("^[a-z][a-z0-9_]{0,30}$")
        private val PROBE_TOOL = Regex("^[A-Za-z0-9_-]{1,80}$")
        private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        private val GITHUB_REPO = Regex("^https://github\\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/?$")
    }
}

/** 旧格式(schema 1、2:`auth` 是字符串、另有 `key`/`oneTap`/`trading`)转 schema 3。 */
internal object McpConnectorLegacy {
    fun spec(auth: McpConnectorAuth, key: McpConnectorKey?): McpConnectorAuthSpec = McpConnectorAuthSpec(
        listOf(
            when (auth) {
                McpConnectorAuth.None -> McpAuthMethod(McpAuthType.None, fields = keyField(key))
                McpConnectorAuth.OAuthDcr -> McpAuthMethod(McpAuthType.OAuth, dcr = true, fields = keyField(key))
                McpConnectorAuth.OAuthClient -> McpAuthMethod(McpAuthType.OAuth, dcr = false, fields = keyField(key))
                McpConnectorAuth.Key -> McpAuthMethod(McpAuthType.Key, keyUrl = key?.helpUrl.orEmpty(), fields = keyField(key))
            },
        ),
    )

    private fun keyField(key: McpConnectorKey?): List<McpConnectorField> =
        key?.let { listOf(McpConnectorField("key", McpFieldType.Secret, it.label, placement = it.placement, helpUrl = it.helpUrl)) }.orEmpty()

    fun upgrade(tree: JsonObject): JsonObject {
        val list = (tree["connectors"] as? JsonArray).orEmpty().map { el ->
            val c = el as? JsonObject ?: return@map el
            val authText = (c["auth"] as? JsonPrimitive)?.contentOrNull ?: return@map el
            val auth = McpConnectorAuth.entries.firstOrNull { a -> a.name.equals(authText.replace("-", ""), true) }
                ?: return@map JsonObject(c - "auth") // 不认识的方式:没有 auth,整条判坏
            val keyObj = c["key"] as? JsonObject
            val key = keyObj?.let { k ->
                McpConnectorKey(
                    placement = (k["placement"] as? JsonPrimitive)?.contentOrNull ?: "bearer",
                    label = McpConnectorText(
                        ((k["label"] as? JsonObject)?.get("zh") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                        ((k["label"] as? JsonObject)?.get("en") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    ),
                    helpUrl = (k["helpUrl"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                )
            }
            val oneTap = (c["oneTap"] as? JsonPrimitive)?.booleanOrNull ?: true
            val trading = (c["trading"] as? JsonPrimitive)?.booleanOrNull ?: false
            val spec = Json.encodeToJsonElement(McpConnectorAuthSpec.serializer(), spec(auth, key))
            val status = when {
                !oneTap -> "hidden"
                auth == McpConnectorAuth.OAuthClient -> "soon"
                else -> "available"
            }
            val rest = c - setOf("auth", "key", "oneTap", "trading")
            JsonObject(rest + mapOf<String, JsonElement>(
                "auth" to spec,
                "status" to JsonPrimitive(status),
                "capabilities" to JsonArray(if (trading) listOf(JsonPrimitive(McpConnector.CAP_TRADING)) else emptyList()),
            ))
        }
        return JsonObject(tree + ("connectors" to JsonArray(list)))
    }
}

/** [McpConnectorField.placement] 的解析结果。 */
sealed interface McpKeyPlacement {
    data object Bearer : McpKeyPlacement
    data class Header(val name: String) : McpKeyPlacement
    data class Query(val param: String) : McpKeyPlacement

    /** 连接时把 [key] 放进去:返回实际地址和要加的请求头。 */
    fun apply(url: String, key: String): Pair<String, Map<String, String>> = when (this) {
        Bearer -> url to mapOf("Authorization" to "Bearer $key")
        is Header -> url to mapOf(name to key)
        is Query -> (url.toHttpUrlOrNull()?.newBuilder()?.setQueryParameter(param, key)?.build()?.toString()
            ?: throw McpClientException("invalid MCP server URL")) to emptyMap()
    }

    fun encode(): String = when (this) {
        Bearer -> "bearer"
        is Header -> "header:$name"
        is Query -> "query:$param"
    }

    companion object {
        private val token = Regex("^[A-Za-z0-9_-]{1,40}$")

        fun parse(text: String?): McpKeyPlacement? {
            val t = text?.trim().orEmpty()
            return when {
                t == "bearer" -> Bearer
                t.startsWith("header:") -> t.removePrefix("header:").takeIf { token.matches(it) }?.let(::Header)
                t.startsWith("query:") -> t.removePrefix("query:").takeIf { token.matches(it) }?.let(::Query)
                else -> null
            }
        }
    }
}

/**
 * 目录官方服务的豁免凭据,只能由 [McpConnectorCatalog.officialBinding] 签发(构造函数不公开)。
 * [covers] 再拿实际连上的地址核一次:连接过程中地址变了(或是 stdio/替身,没有地址)就不豁免。
 */
class McpCatalogBinding internal constructor(
    val catalogId: String,
    val catalogRevision: Int,
    /** 规范化后的官方端点([mcpEndpointKey])。 */
    val endpointKey: String,
) {
    fun covers(endpoint: McpEndpoint): Boolean = endpoint.address?.let(::mcpEndpointKey) == endpointKey

    override fun toString(): String = "McpCatalogBinding($catalogId@r$catalogRevision, $endpointKey)"
}

/**
 * 端点比对用的规范形式:只认 https;host 小写、去掉默认端口,path 去掉末尾的 `/`;
 * 查询参数(Key 放在这里的服务)和片段不参与比对。地址不合法返回 null。
 */
fun mcpEndpointKey(url: String): String? {
    val u = url.trim().toHttpUrlOrNull() ?: return null
    if (!u.isHttps || u.username.isNotEmpty() || u.password.isNotEmpty()) return null
    val port = if (u.port == 443) "" else ":${u.port}"
    val path = u.encodedPath.trimEnd('/').ifEmpty { "/" }
    return "${u.host.lowercase()}$port$path"
}
