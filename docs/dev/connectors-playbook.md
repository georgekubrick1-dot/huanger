# 新增一个连接应用（MCP）的标准步骤

格式见 [connectors-schema.md](connectors-schema.md)。只改数据，不改代码。

## 1. 核实端点
- 只收**官方**、**远程 http**（streamable-http 或 http-sse）的 MCP；只有 stdio 本地版的不收。
- 端点与鉴权以官方文档为准，`source` 写那篇文档。
- 实发一次 `initialize`（不带凭据）：
  - 200 → 免登录（`none`），接着 tools/list，再实调一个只读工具；
  - 401 且 `WWW-Authenticate` 带 `resource_metadata`，或 `/.well-known/oauth-protected-resource` 有内容 → OAuth；
  - 401 但文档说用 Key / 个人令牌 → `key`，按文档定 `placement`（`bearer` / `header:<名>` / `query:<参数>`）。
- 记下大陆网络能否直连（`mainland`）。

## 2. 选授权方式（按优先级写进 `auth.methods`）
1. **拉端 `app`**：取授权页（authorization_endpoint）域名的 `/.well-known/assetlinks.json`，里面登记了对方 App 包名（`delegate_permission/common.handle_all_urls`）才可能拉端。真机装上对方 App 实测一次：点「连接」能不能由 App 打开授权页并回跳。能就写 `app`，后面再跟一条 `oauth` 作降级。
2. **网页授权 `oauth`**：授权服务器有 `registration_endpoint` 且接受本机回环回调（`http://127.0.0.1:<端口>/auth/callback`）时 `dcr:true`；拒绝的（如 `invalid_redirect_uri`）要找对方预注册 client，拿到前写 `dcr:false` + `status: soon`。
3. **取 Key `key`**：`keyUrl` 深链到对方控制台「创建 Key」的具体页面；`steps` 写 2~4 步；`fields` 里一个 `secret`，能确定格式的写 `pattern`。

## 3. 填 JSON
- 加一条到 `core/src/main/resources/connectors/mcp-connectors.json`，`revision` +1、`updated` 改今天。
- 选场景 `category`、`region`；能动钱的写 `capabilities: ["trading"]`；收付款类 `status: hidden`。
- 跑 `./gradlew :core:test --tests '*McpConnector*'`：每条都要通过 `McpConnector.problem()`。

## 4. 实测
- `HUANGER_MCP_LIVE=1 ./gradlew :app:testDebugUnitTest --tests '*McpConnectorLiveTest*'`：握手、tools/list、OAuth 发现与动态注册。
- 真机或自己起的模拟器上走一遍「设置 › 连接应用 › + › 选应用 › 连接」，到「连接成功 · N 个工具」，在详情页看到工具列表。
- 记下结果是实测过的，还是只对照了文档。

## 5. 上线远程目录
- 把同一份 JSON 复制到后端仓库 `apps/api/src/modules/huanger/connectors/connectors-catalog.json`，跑后端单测 `huanger-connectors-catalog.spec.ts`，按后端发布流程部署。
- 已装的 App 下次启动拉到更高 `revision` 就换上，不用发版。要是用了 App 还不认的新字段或新方式，先发 App 再上目录（并升 `schema`）。
