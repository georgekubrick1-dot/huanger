# 连接应用目录格式（schema 4）

「连接应用」（设置首页）里的每个应用都由这份数据描述；App 端的接入流程（`McpConnectFlow`、`ConnectedAppsScreen`）只认这份格式，新增一个 MCP 只加一条 JSON，不改代码。新增步骤见 [connectors-playbook.md](connectors-playbook.md)。

- **当前格式版本：4**（`McpConnectorCatalog.SCHEMA`）。App 只认不高于自己的版本；更高的整份不用、退回打包版。
- **为什么从 3 升到 4**：
  1. 新增 `provider: "community"`（第三方开源服务）：旧版（schema 3）客户端不认识 `provider` 字段，若拉到含 `provider: "community"` 的远程目录，会把它当作默认官方服务处理——不仅不展示「第三方」标签与连接前免责声明弹窗，还会错误签发 `McpCatalogBinding` 官方豁免（绕过 `McpNonPaymentContract` 安全闸门）。
- 打包版：`core/src/main/resources/connectors/mcp-connectors.json`；远程版：后端 `GET /v1/huanger/connectors/catalog`（后端仓库 `apps/api/src/modules/huanger/connectors/connectors-catalog.json`）。App 启动时拉远程版，`revision` 比当前用的大才换上并落盘（`ConnectorCatalogStore`），失败回退打包版。
- 旧格式（schema 1、2：`auth` 是字符串，另有 `key`/`oneTap`/`trading`）读入时自动转成 3/4；schema 3 目录可无损按默认 `provider: "official"`、`pasteUrl: false` 读入。
- 改了条目必须把 `revision` +1；格式本身改了（新字段改变含义、旧 App 会读错）才动 `schema`。

## 顶层

| 字段 | 说明 |
|---|---|
| `schema` | 格式版本，整数 |
| `revision` | 目录修订号，整数，每次改动 +1 |
| `updated` | 日期 `YYYY-MM-DD` |
| `categories` | 场景分类顺序（不超过 10 个）：`life` `travel` `office` `docs` `search` `finance` `dev` `design` `maps` |
| `connectors` | 条目列表 |

## 条目

| 字段 | 必填 | 说明 |
|---|---|---|
| `id` | 是 | `[a-z0-9][a-z0-9-]{1,40}`，全目录唯一，上线后不改（配置里按它对应） |
| `name` / `nameZh` | name 必填 | 英文名 / 中文名 |
| `iconUrl` / `icon` | 否 | https 图标地址（优先 `iconUrl`，由后端 `/v1/huanger/connectors/icons/:id` 静态托管）；没有或加载失败时用名字首字圆角方块占位 |
| `category` | 是 | 上面的场景之一 |
| `region` | 是 | `cn` 国内 / `intl` 国际；选择页按系统地区默认显示一边 |
| `description` | 否 | `{zh, en}` |
| `url` | 是 | 端点，https；可以带 `{字段id}` 模板，只能出现在路径里，由非密字段填（host 必须写死） |
| `transport` | 否 | `streamable-http`（默认）或 `http-sse` |
| `auth.methods` | 是 | 授权方式，**按优先级排列**，见下 |
| `headers` | 否 | 官方要求的固定非密请求头（不能是 `Authorization`） |
| `allowedTools` | 否 | 只暴露这些工具；不写为全部 |
| `capabilities` | 否 | 能力说明，卡片上标出：`trading` = 「可下单交易」 |
| `status` | 否 | `available`（默认）/ `soon`（灰显「即将支持」）/ `hidden`（不显示，收付款类） |
| `mainland` | 否 | 大陆网络能否直连：`yes` / `no` / `unknown` |
| `provider` | 否 | `official`（默认，官方出品）/ `community`（开源社区第三方服务，不拿官方豁免且强制弹风险确认） |
| `repo` | `community` 必填 | 第三方开源项目的 GitHub 仓库地址 `https://github.com/<owner>/<repo>` |
| `stars` | `community` 必填 | 第三方开源项目的 GitHub Star 数快照（正整数） |
| `targetApp` | 否 | `{zh, en}`，第三方服务对应的上游应用名（用于「不是 `<应用名>` 官方出品」声明；未填时回退条目显示名） |
| `source` | 是 | 核实端点的官方文档或仓库 https 链接 |
| `official` | 否 | 布尔，默认 false：这个 MCP 是该 App / 服务官方自己出的（服务端逐条核定；`provider` 为 `official` 的条目也可能不是 App 官方出的）。应用商店精简包只列、只连 `true` 的（见 [store-build.md](store-build.md#连接应用只限官方-mcp)） |

## 授权方式 `auth.methods[]`

App 按顺序选第一种「现在能走」的；拉端不成功时自动降级到下一种。

| `type` | 参数 | 行为 |
|---|---|---|
| `app` | `packages`（授权页域名 `assetlinks.json` 里登记的包名）、`dcr` / `clientId` | 装了对方 App 且它能接管授权页时，让它打开授权页，授权完回跳闲晃；没装或接不了，降级到后面的 `oauth` |
| `oauth` | `dcr`（默认 true，RFC 7591 动态注册）、`clientId` / `redirectUri`（预注册 client）、`scopes` | 浏览器（Custom Tabs）+ OAuth 2.1（PKCE、RFC 8707 resource），回调落在本机回环地址；`dcr:false` 又没给 `clientId` 的不能走 |
| `key` | `keyUrl`（对方控制台创建 Key 或专属地址的具体页面）、`steps`（分步说明 `{zh,en}`）、`fields`（含一个 `secret`）、可选 `pasteUrl` / `pasteDescription`、可选 `probe` 或 `probes[]`（`{tool, args, rejectIfContains}`） | 页面列步骤、按钮打开 `keyUrl`。默认按 `fields` 逐项输入；当 `pasteUrl: true`（且密钥 `placement` 为 `query:<参数>`）时，界面只展示一个「粘贴完整地址」输入框（`McpConnectFlow.parsePastedUrl`），自动核对 `https`、固定域名与端口、固定路径段，拆出 `{字段id}` 路径段（满足各字段 `pattern` / `options`）和查询参数里的密钥，任一不符即报地址格式错误。若声明 `probe` / `probes`，握手后按工具列表匹配第一条可用探测工具调一次确认 Key 有效 |
| `none` | 可有非密 `fields`（若带路径模板同样可配 `pasteUrl: true`） | 直接连 |

`app` 后面必须跟一条 `oauth`。一个条目只有 `dcr:false` 且没有 `clientId` 时显示「即将支持」。

## 字段 `fields[]`

| 字段 | 说明 |
|---|---|
| `id` | `[a-z][a-z0-9_]{0,30}`；端点模板里的 `{id}` 引用它 |
| `type` | `text` / `secret` / `select` / `region` |
| `label`、`description` | `{zh, en}` |
| `default` | 默认值，表单预先填好 |
| `pattern` | 整串匹配的正则；不符不让保存（「格式不对」） |
| `required` | 默认 true |
| `options` | `select` / `region` 的选项 `[{value, label}]` |
| `helpUrl` | 帮助链接 |
| `placement` | 只对 `secret`：`bearer`（`Authorization: Bearer`）、`header:<名>`、`query:<参数>`（连接时才拼进地址，配置里不存） |

## 保存与安全

- 保存前实测 initialize + tools/list，成功才保留；失败按类别给原因（Key 不对、需要重新授权、没有权限、网络不通、对方出错、已取消）并可重试，没通过的撤回（换 Key 的恢复原样）。
- 密钥与 OAuth 令牌用 Android Keystore 加密存（`KeyCipher`），不进配置、日志和健康状态；查询参数里的 Key 出错时从消息里抹掉。
- 从目录接入的配置 `source=catalog`，只在「连接应用」里出现，地址不能在「MCP 服务器」里改；豁免（官方 MCP 不套 non-payment 合约）按当前目录核对条目和端点（模板段按安全路径段匹配），对不上就失效。
- 用户自己在「MCP 服务器」里手动添加的远程服务（`source` 不是 catalog、没有 `connectorId`、不是 stdio）：宿主给连接标 `McpConnection.userAdded`，工具调用不要求 non-payment 合约（用户 2026-11-19 定「全部放行」），审批风险仍按注解；目录社区条目不在此列。
- **第三方开源条目（`provider: "community"`）安全边界**：
  1. 卡片展示「第三方 / Community」标签及「第三方开源 · 闲晃不承诺安全」醒目说明；
  2. 点击连接前弹出风险确认框（明确说明是开源社区第三方服务、非上游官方出品、闲晃不审核也不承诺安全性与可用性、数据会发给该服务），用户点确认才发起连接；
  3. 接入页与已连接详情页常驻展示同样的风险提示与开源仓库链接；
  4. **绝不给官方豁免**：`McpConnectorCatalog.officialBinding` 对 `provider == "community"` 一律返回 `null`，工具调用必须过 `McpNonPaymentContract` 安全闸门。
