# 副屏加速（页面规则）

晃儿在副屏干活时，自动关掉挡路的更新提示、红包 / 优惠券大窗和通知权限引导，省掉一轮「截屏 → 模型看到弹窗 → 点关闭」。只点关闭一类按钮，从不点领取、开通、付款。取舍见 [ADR 0050](../decisions/0050-副屏加速用自有页面规则并在客户端写死禁点.md)。

## 只在副屏、只在任务里

- 只认晃儿的 agent display（`TaskRun` 里的 `agentDisplay.current?.contentDisplayId`）；拿不到副屏或是主屏（`Display.DEFAULT_DISPLAY`）时什么都不做。
- 用户接管（手动操作、交给用户）期间暂停。
- 两个入口：任务运行时跟着无障碍事件跑（`PageRuleRunner.start`）；每次截屏 / 读界面之前先跑一轮（`AndroidScreen` 的 `beforeObserve`，最多 3 轮，每轮点完等界面稳定），这样模型看到的已经是关掉弹窗之后的样子。
- 开关：0.7.1.2 起客户端没有「副屏加速」开关，默认开（`FeatureFlags.pageRules`，旧版本机存的用户开关值不再读）。按 App 的开关在晃儿运营后台「App 运营 › 副屏加速」页，随 `GET /v1/huanger/page-rules` 的 `accel`（`default` + 按包名的 `apps`）下发；没列出的包跟 `accel.default`。App 缓存最后一次拿到的结果，离线用缓存，从没拉到过按开。单条清障规则可关（`FeatureFlags.setPageRuleOn`，按规则 id 记在本机）。

## 规则文件

内置一份在 `core/src/main/resources/page-rules/page-rules.json`，后端 `GET /v1/huanger/page-rules` 返回同格式的静态文件（后端仓库 `apps/api/src/modules/huanger/page-rules/page-rules.json`）。App 启动时拉一次，0.7.2.2 起回到前台（距上次满 10 分钟）和进程活着时每 30 分钟再拉（带 `If-None-Match`，304 不换），`revision` 比内置的大才用，缓存在本机（`PageRuleStore`）。0.7.2.2 起请求带 `?caps=speed1,scope1,report1`，另收按品牌和版本范围下发的提速开关表、加速与回放细分行、`replay.default`、命中上报开关（`ScopedSwitches.kt`、`ServerSwitchStore`；字段见后端仓库 docs 目录下 huanger-side-accel 文档的「0.7.2.2」一节）。命中上报（`RuleHits.kt`、`RuleHitReporter`）：服务端下发 `report.hits = true` 时，每个任务结束把清障规则命中、页面流结束原因、回放断在第几步按「包名、该 App 版本号、品牌、编号、原因码」聚合后 `POST /page-rules/hits`；只有编号、原因码和次数，没有屏幕文字、输入和任务原话；默认不下发，不下发时一个请求都不发。解析在 `PageRules.kt`。

```json
{"version":1,"revision":2,"updated":"2026-11-18","apps":[{"package":"com.example.shop","rules":[{
  "id":"shop.update.later","name":"升级提示：以后再说","scene":"update",
  "activityIds":[".MainActivity"],
  "match":{"text":{"regex":"^(以后再说|暂不升级)$"},"clickable":true},
  "near":[{"match":{"text":{"contains":"新版本"}},"depth":4}],
  "click":"self","actionCd":2000,"actionMaximum":2,"matchTime":15000,"enabled":true}]}]}
```

| 字段 | 含义 |
|---|---|
| `version` | 格式版本；比 App 认得的高，整份不用 |
| `revision` | 内容修订号，改规则就 +1 |
| `id` | `[a-z0-9][a-z0-9._-]{2,63}`，全文件唯一；单条开关、命中日志都用它 |
| `scene` | `update` / `promo` / `notification` / `other` |
| `activityIds` | 可选；全名，或以 `.` 开头按结尾比 |
| `match` | 节点条件，写了的都要满足：`text`、`desc`、`vid`（字符串为相等，或 `{eq\|contains\|regex}`），`className`（全名或短名），`clickable` |
| `parent` | `{match, depth}`：往上 `depth` 层内有祖先满足 |
| `near` | `[{match, depth}]`：往上最多 `depth` 层的子树里（不含命中节点自己）有节点满足；可写多条，都要满足 |
| `click` | `"self"`、`{"ancestor":n}`、`{"near":{…},"depth":n}`（点附近另一个节点） |
| `actionCd` | 同一条两次点击至少隔多少毫秒（300～600000） |
| `actionMaximum` | 同一页面最多点几次（1～5），换页面重计 |
| `matchTime` | 进页面后多少毫秒内生效，不写为一直生效 |
| `unlabeledClose` | 目标没字时允许按「小图标关闭键」点（仍受下文限制） |

写坏的单条整条丢掉，不影响其他规则。文字比较前去空白、繁转简。

## 客户端硬约束

在 `PageRuleGuard.kt`，服务端规则改不了：

- **禁点**：目标节点自己、它子树里的文字、以及实际接收点击的最近可点祖先，只要出现领取、开通、付款、支付、购买、确认、提交、同意、授权、允许、开启、更新、升级、红包等词（前面是「暂不 / 不 / 别 / 拒绝 / 残忍」的否定说法除外），或被 `IrreversibleDetector.matchName` 认成付款、下单、发送、删除一类，就不点。
- **只点关闭类**：文字必须在允许集合里（关闭、×、以后再说、稍后再说、暂不…、跳过、取消、不允许、我知道了等），或以「暂不 / 跳过 / 以后再说 / 关闭」开头且多出不超过几个字；长于 12 个字的是内容不是按钮。
- **没字的图标**：资源名像关闭键（close、skip、dismiss…），或规则写了 `unlabeledClose` 且图标宽不超过屏宽 16%。

## 节流

`PageRuleEngine.Limits`：窗口事件防抖、两次扫描最小间隔、每次最多看的节点数、单次扫描时间上限；超了这次就放弃，下个事件再来。App 侧数值在 `PageRuleRunner.APP_LIMITS`。

## 命中日志

本机 `files/page-rules/hits.jsonl`（`PageRuleHitLog`），每次点击一行：规则 id、包名、点的那个按钮的文字（最多 24 字）、时间。不记屏幕上的其他内容，不上传。

## 改规则

2. 改两边的 `page-rules.json`（内容保持一致），`revision` +1；跑 `:core:test` 和后端 `huanger-page-rules.spec.ts`。
3. 后端部署后生效，不用发 App。

## 证据字段和产出标准


## 页面卡片

副屏加速的另一半：认出副屏上现在是哪个 App 的哪一页、这页上几个关键控件各是哪个元素。和清障规则在同一份文件里，写在 `apps[].pages` 下；老版本 App 不认识 `pages` 和 `cards` 这两个键，照旧只用清障规则。App 侧由 `HuangerApp.pageCardsPort` 与 `TaskRun` 接入任务读屏和工具分发，评测可通过 `-e evalCards off|shadow|hint|act` 临时覆盖档位。

```json
{ "version": 1, "revision": 2, "cards": { "mode": "shadow" },
  "apps": [ { "package": "com.example.shop", "pages": [
    { "id": "shop.results", "type": "search_results", "name": "示例商城·搜索结果", "verified": true,
      "activityIds": [".SearchActivity"],
      "match": { "all": [ { "vid": "search_edit" }, { "desc": "筛选" } ], "none": [ { "text": "历史搜索" } ] },
      "controls": {
        "filter": { "label": "筛选", "sel": { "desc": "筛选" }, "risk": "reversible" },
        "back":   { "label": "返回", "sel": { "vid": "btn_back" }, "risk": "reversible", "to": "search" }
      } } ] } ] }
```

- 认页面（`PageCardMatcher`）：包名对得上，`match.all` 每条都有节点满足，`match.none` 一条都没有。选择器写法和清障规则的 `match` 相同。只用功能文字和结构（资源名、控件类、「搜索」「筛选」这类固定字），不用商品名、价格、店名这类内容文字。
- 控件：键是跨 App 一致的语义名（小写加下划线）。候选不唯一时先筛可点元素；仍不唯一时，仅当这些候选是同一按钮的多层嵌套包装框（外框两两包含且最外框面积不超过最内框 3 倍）才取最内层元素，并排的不同按钮不替模型乱挑。
- `verified`：是否已对照真机无障碍界面树核对（默认 `false`）。未经核对的卡片仅用于认页面、影子记录和提示，引擎一律不点（`card_unverified`）。
- `risk`：`reversible`（返回、搜索框、切标签、筛选）、`commit`（加购、去结算这类往提交推一步的）、`irreversible`（付款、发送、下单、转账）。没写或写错按 `commit` 算。
- `to`：点完应该到的页面类型或卡片 id（说明用；页面流以步骤的 `expect` 核对）。
- `cards.mode`（服务端运行时配置下发全量档位，App 设置里的「副屏加速」是总闸；没写或写错为 `off`）：
  - `off`：不认页面，读屏结果和运行记录跟没有卡片时一样。
  - `shadow`：认页面，只写运行记录（工具结果的 `pageCard` 字段：每次读屏认出了哪张卡片、哪些控件；模型按编号点按时，点的是不是卡片上的控件、什么风险），不给模型看。
  - `hint`：在 `shadow` 之上，读屏结果里多一行 `page`（只有页面名和类型，不列控件编号，避免诱导模型抢答）。
  - `act`：在 `hint` 之上给模型 `phone_intent`（声明一次意图），引擎认出页面流里的页就连续执行（见下文「页面流」）。
- 坏卡片（id、类型、选择器不合规，或 id 和别的规则、卡片重复）整张丢掉并记进 `problems`，不影响其它规则和卡片。

## 格式 2（version 2）

`version` 为 2 的文件在 1 的基础上多出下面这些（1 照旧能读；比客户端认得的更高的整份不用）：

- 选择器：规则和卡片可以用字符串选择器（gkd 选择器语法的子集，自研实现，见 `Selector`）：`matches`（全部满足）、`anyMatches`（任一满足）、`excludeMatches`（任一命中就不算），控件的 `sel` 也可以写成字符串。属性有 `text desc vid id name clickable focusable editable checked selected visibleToUser childCount index depth` 和位置大小；关系有 `>`、`<`、`<<`、`+`、`-`，`@` 标出要点的节点。遍历上限写死在客户端（子孙 4096、每个节点子节点 512、250ms），超限记为没看完，不算没命中。首个属性是 `vid=` / `id=` / `text=` 一类时走快查（App 侧用系统按资源名、文字直接找）。
- `activityIds`：前缀匹配（`.Main` 补全成包名开头）；`excludeActivityIds` 排除。读不到 activity 时不作为否决条件。
- 执行参数：`actionCd`、`actionDelay`、`matchDelay`、`matchTime`、`actionMaximum`、`forcedTime`（这段时间内每 300ms 主动查，不等事件）、`resetMatch`（`activity` / `match` / `app`）、`fastQuery`、`order`。
- `global`：全局清障组（开屏跳过、更新、青少年模式、登录引导、定位/通知引导），`apps` / `excludeApps` 限定范围；和各 App 的规则一起跑，同样只点客户端放行的字。
- `apps[].groups`：和 `rules` 等价的另一个键（并入规则）。
- 卡片：`matches` / `anyMatches` / `excludeMatches` 认页面；`forbidden: true` 或类型为 `pay` / `cashier` / `call_confirm` / `compose` 的页是禁区，引擎在这页上一下都不点；`content` / `frame` 预留给读屏压缩；控件 `input: "true"` 表示引擎可以往里输入槽值。
- `apps[].flows`：页面流（见下）。

## 页面流（引擎连续执行）

```json
{"id":"tb.shop.search","intent":"search","slots":["query"],"actionCd":800,"maxSteps":6,"steps":[
  {"on":"tb.home","do":"tap","control":"search_box","expect":"search"},
  {"on":"tb.search","do":"input","control":"search_box","slot":"query","submit":true,"expect":"search_results"},
  {"on":"tb.results","do":"stop","reason":"read"}]}
```

- `on` 是卡片 id 或类型，`do` 是 `tap` / `input` / `pick` / `back` / `stop`，`expect` 是做完要落到的卡片 id 或类型；`pick` 用 `list`（控件名）和 `match`（`first` 或 `slot:<名>`，逐字一致）。
- 引擎按当前页找 `on` 对得上的那一步做，不按序号对齐；`stop` 是正常结束，读结果、下结论永远是模型的事。停步说明里要是说了某个值「not on this page」、该去哪里读，交还时那句「不要点、不要返回」会给这个值留口子（`RuleFlowRunner.handbackText`）：用户问了才去读，读不到就说没显示。
- 读经期的流停下时，引擎用一路抄下的读数算「最近一次开始日」和「周期天数」（`PeriodConclusion`）。OPPO 首页卡的「M月D日结束」是卡上写着的那个阶段的结束日，只有黄体期的才当周期结束日；算出来的和屏上「平均周期」差一周以上就不下结论，整屏交给模型读。结论只管这两个值，用户还问了别的照样要去读。停步说明不写具体年月，按今天说
- 可选槽 `optional`：步骤上写 `when: <槽名>` 的，只在这个可选槽给了值、且本次还没填进去时才做；没给值时这些步骤像不存在，流照原样走。引擎从原话推意图时，可选槽抽得到就带上，抽不到照推。
- 核对槽 `verify`（如打车的 `origin`、`destination`）：交还说明写明引擎填了什么、在列表里点中了哪一项、哪些核对槽没动过（是 App 自己的默认值）；停在读结果处时不再要求照屏直接作答，而是先核对、不对先改、改不了如实说。原话里说了某个核对槽、流却没有填它的步骤时，引擎不从原话推意图、不接手（`FlowIntent`），交给模型。没写这两个字段的流行为不变。
- 模型在任务里调一次 `phone_intent`（意图名 + 槽值）；之后路书回放交还时、模型每次动作之后，引擎（`RuleTakeover` → `RuleFlowRunner`）认出页面流里的页就接手，每一步重新读屏认页、目标唯一、过安全闸，经执行入口（`Origin.Rule`，运行记录 `source=rule`）做，做完核对去处；对不上就停。交还给模型的只有每步一行经过、停下原因和一份当前屏。
- 防震荡：同一个流在一次任务里最多接手 3 次，失败 2 次就停用；两次动作至少隔 `actionCd`（下限 600ms）；默认最多 10 步、30 秒。
- 运行事件：`rule_flow_start`、`rule_flow_end`（含停下原因）、`rule_guard_stop`、`rule_routine_order`。

### 引擎的安全闸（写死在客户端）

`EngineGuard` 按顺序判，任何一道不放行就停在这一步之前，交给模型：

1. 页面级禁区：禁区卡片、身份验证页（`PaymentAuth`）、收银台（`PurchaseDispatchBoundary.cashier`）上一下都不点；指纹、支付密码、确认支付、免密支付永远交给用户。
3. 「去结算 / 提交订单 / 确认下单」条件可点：和模型同一套常规外卖判定（`RoutineOrder.judge`，同一个 Book；0.7.2.0 起没有开关、固定开启）；通过才点，不通过或没有历史单就停。
4. 永不点词表：叫车、确认呼叫、去支付、立即购买、抢购、发送、发布、评论、确认收货、领取、开通等（`EngineGuard.NEVER`、`NeverTap.NEVER`、`IrreversibleDetector`），否定说法（暂不、不）除外。记经期、保存记录不在其中。
5. 控件风险：卡片上没标 `reversible` 的不点。
6. 之后执行入口自己的判定（付款先问、不可逆、PaymentAuth）照常生效。

