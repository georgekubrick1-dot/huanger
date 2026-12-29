# 对话里的业务卡片：随对话流排列与出卡时机（方案）

- 状态：已实现，待真机验证。core、app、评测题分别在 `nihaodong/biz-cards-flow-core`、`nihaodong/biz-cards-flow-app`、`nihaodong/biz-cards-flow-eval` 并行完成后合入本分支；剩第五节「真机验证」
- 日期：2026-11-13
- 分支：`nihaodong/biz-cards-in-flow`（从 `main` e803fda9 切出）

## 〇、前置分支：`nihaodong/biz-tools-integration`（已合并）

`nihaodong/biz-tools-integration`（d36d81a6）已经修了业务工具的几处问题。**这个分支里涉及的内容，直接合并到后续的修改分支中去**，本方案不重复做，冲突以它为准。它修的是：

- 修改类工具按清单 v19 的 `payment:"none"` 放行，旧清单回退到本地契约，补上 `biz_research_submit`、`biz_route_order_record`、`biz_route_refund_record` 和发布路线的代买参数（0a3b7144）。
- 信息卡按 `interaction:"brief_card"`、联盟链接按 `keepLinks:true` 判断，不再按工具名（0a3b7144）。`BizRun.publish` 多了一个 `isUnion` 参数，联盟链接结果整批不出卡。
- 后端清单快照的合同测试 `BackendManifestContractTest`（0a3b7144）。
- `get_location` 返回 `gcj02` 坐标，提示词写明业务工具要填它（c036a75a、d36d81a6）。

合并记录：已在本分支合并（37327f09）。

- 冲突处理：工具相关的 `docs/dev/architecture.md` 保留本分支（main 更新），只补上 `Gcj02` 的新位置 `core/geo/Gcj02.kt`；提示词大小快照 `core/src/test/resources/prompt-surface/sizes.txt` 合并后重新生成。
- 对话备份（`RecordCloud`、`RecordV2Api`、`ConversationArchive`、`RecordArchiveReader`）、历史抽屉 `ChatDrawer`、底栏 `HomeTabBar` 的冲突取本分支：这些文件在 main 上已经包含同一批提交的后续版本（0.6.14 多机同步、历史搜索、底栏绘制阶段摆动），前置分支里的是更早的写法。
- 合并后跑过：`core` 的 `cap.biz` 全部单测、`GetLocationTest`、`Gcj02` 相关测试、`PromptLayoutTest`、`DocsConsistencyTest`，以及 `:app:compileDebugKotlin`，都通过。

对本方案的影响：

- 第四节「只写缓存」的改动建在它的 `publish(tool, data, isUnion)` 上：`isUnion` 为真（带 `keepLinks` 的工具）的结果照样不进缓存，也不能展示。
- 路线卡发布按钮仍按 `CardRules.ROUTE_SAVE` 判断是不是这一轮存好的路线，这个分支没改。第四节第 2 条「来源工具名带出」时一起改成按清单声明判断。

## 一、已定的决定

### 1. 卡片不再置底，按出现时刻排进对话流

现状：每一轮的业务卡片固定挂在这一轮最后（`ChatScreen.kt` 的 `exchange()` 里 `item("b$index")`，排在草稿、状态卡、密码箱卡之后）。卡片一出来，后面长出来的回答、新的途中说明、提问卡都插在它上面，卡片被一路往下推。

改为：

- 路线规划按站点或时段描述，每段后立即插入对应景点、店铺卡片，再讲下一段，不在末尾集中堆卡，也不以路线总卡代替各站卡。实体必须来自实际工具，自定义地点无实体时只写文字。单人路线可直接添加具体行程到安排，无需发布、不自动建提醒。路线发布后不存在发布链接，只展示实际路线卡与状态，不得用路线 ID 拼 URL 或承诺发送链接。
- ~~每批卡片作为正文里独立的一行~~（2026-11-13 真机后改，见下一条）。
- 卡片插在回答正文里提到它的地方（2026-11-13 用户选的方案 C）：`biz_show_cards` 给每张卡一个这一轮里的编号（`extra` 里的 `marker`，同一实体沿用原编号），结果里给出占位 `[card:N]`；模型在介绍那个推荐的那句后面单独一行写占位，界面在那一行后面插卡（`BizCardMarkers`，`app/src/main/java/ai/xianhuang/agent/ui/AnswerCards.kt` 的 `answerPieces`）。相邻几行的占位挨成一排横滑。
  - 兜底：引用了不存在的编号的占位去掉；回答里一个有效占位都没写时（模型漏写、旧对话的批次没有编号），这一轮的卡片等这一轮结束后接在最终回答最后；写了占位就只显示写到的那些，没写到的是模型换掉的（2026-11-13 真机：核对目标后重写回答换掉了一家，旧兜底把换掉的那张补在最后，变成文案 3 家、卡片 4 张），不再补，还在写时不画，免得先出现再被挤走；流式回答结尾写到一半的占位先藏起来。
  - 占位只在对话页插卡用：显示的文字、复制与引用、对话搜索、结果通知、朗读、悬浮胶囊里都去掉。
- 卡片画在晃儿的气泡里，不在气泡外单独一行（2026-11-13 真机看过后用户的决定）：每批卡片（一次 `biz_show_cards` 调用产出的 `BizCardBatch`，自带时刻 `at`）放进同一轮里出卡时刻及之后晃儿发布的第一段话，画在那段话的字上面、同一个气泡里；由 `bodyRows` 决定放进哪个气泡（`app/src/main/java/ai/xianhuang/agent/ui/BodyTimeline.kt`）。「同一轮的话」认运行编号相同，旧记录编号对不上时退而认下一轮开始前的话；用户的话、「晃儿帮你主动跟进」那一行不当气泡。
  - 这一轮还在跑、出卡后还没有晃儿的话：放进正在写的回答（列表里那一轮的草稿行，列表键 `d<轮>` 不随有没有字变），回答长出来时就在卡片下面。
  - 这一轮已结束、后面也没有晃儿的话：自己成一个晃儿气泡，按出卡时刻排（键 `b<轮>-<批次序号>`）。
  - 带卡片的气泡占对话区宽的 92%（`QueryBubble.CardsWidth`），左右内边距 10；长按菜单只认下面的字。
- 卡片出现后跟着它所在的那段话：后来的回答、说明、提问都排在它下面。
- 旧对话同样适用：`files/biz/cards/<runId>.json` 里存的批次本来就有 `at`。
- 列表键用 `b$index-<批次序号>`，同一批次在列表里的键不变。
- 卡片数据第一帧就有：`TurnCards` 现在用 `collectAsState(emptyList())` 收的是 `StateFlow.map{}`，滚回屏幕时第一帧是 0 高度，会造成跳动。改为用 `BizCards.forRun(runId).value` 的当前值作初始值。

### 2. 卡片不换行，一行横向滑动

现状：`CardRules.rows` 两两一行（单数时最后一张整行宽），路线卡每张占一整行。

改为：

- 一批卡片只占一行，用 LazyRow 横向滑动，不再两列换行。
- 聊天里的店铺卡通过嵌入 RN 根组件 XhChatShopCard，直接调用宝藏店铺当前实际使用的 `DiscoverShopCard()`（内部为 `MiniShopCard()`），共享数据适配、主题、收藏及封面比例，不再使用旧 Compose `ShopCard()` 或通用 `ResultCard()`。宽度遵循发现页网格列宽；内容高度由 RN 测量回传，点击按卡片实例路由回原生详情页，不覆盖全局导航。
- 聊天里的路线卡同样嵌入 RN 根 XhChatRouteCard，直接画发现页「今日路线」的 `DiscoverRouteCard()`（内部为 `MiniRouteCard()`），不再用 Compose 的路线卡；RN 按路线编号取完整路线，取到前用卡片里的轻量字段画同款卡兜底。草稿路线的「发布到闲晃找搭子」按钮画在 RN 卡下方，点击经 `chatCardEvent` 的 `publish` 事件回到 Compose（见 [RN 业务页](rn.md#聊天店铺卡与路线卡嵌入)、[ADR 0037](../decisions/0037-聊天路线卡嵌入今日路线现用RN组件.md)）。
- 卡宽按气泡内宽算：普通卡（店铺、景区、酒店、精选）约 62%（`CARD_WIDTH`），露出下一张的一部分，提示还能往右滑；路线大卡占满（`ROUTE_WIDTH`）。
- 只有一张时也是同样的宽度，靠左，不拉满整行。
- 横向滑动不抢对话流的上下滑动：横向手势交给 LazyRow，纵向手势交给外层列表。
- `CardRules.rows` 和它的单测（`RouteRound2Test`）一起删掉；ResultCard 改成接受固定宽度（Compose 路线卡后来被 RN 路线卡取代并删除）。
- 深浅色：Compose 卡片（景区、酒店、精选、团购券；路线卡已改为 RN，按宿主深浅色取发现页令牌）只从 `XhTheme.kt` 里的 CompositionLocal LocalXhCardColors 取色，令牌是 `XhTheme.kt` 里的 `XhCardColors`（浅色一份 = 原小程序值，深色一份照 Figma「09 · 决策卡｜店铺推荐｜深色」4740:16031 与发现页深色令牌）；`TurnCardBatch()` 按对话页深浅色提供，业务页默认浅色。RN 店铺卡自己按宿主深浅色取发现页令牌。卡片里不再分散写深浅色判断。

## 二、现在什么时候会出卡片

唯一入口是 core 层的 `BizRun.publish`（`core/src/main/kotlin/ai/xianhuang/agent/core/cap/biz/RemoteBizTool.kt`）。规则：

1. 任何业务工具（单调用或 `biz_batch` 里的每一项）成功返回、且 `items` 不空，就发一批卡。
2. 例外只有两个：`biz_union_search` 整个不发；条目类型在 `NO_CARD_TYPES`（deal、place、transit、weather）里的条目不发。
3. `biz_route_brief` 走 `RouteBrief.confirm`，不经过 `done()`，所以不出卡。
4. 修改类工具在用户确认、执行成功后同样经 `done()` 出卡。

界面再做一层过滤（`CardRules.forTurn`）：同一实体只留一张；这一轮有路线卡时只显示路线卡；这一轮调过 `biz_route_save` 时只显示存下的那条；能点开的排前面；最多 6 张。

## 三、不该出卡却出卡的情况（排查结果）

按后端工具清单（后端仓库 `packages/shared/src/tools.ts`）逐个对照了各工具返回的 `entityType`。

### A. 点不开、给模型看的数据也出了卡（确定是问题）

`NO_CARD_TYPES` 用的是黑名单，后端后来新增的类型都会默认出卡：

| 工具 | 返回的 entityType | 卡片现在的样子 |
| --- | --- | --- |
| `biz_membership` | membership_total、membership_track、certification | 「总等级」「餐饮雷达」这类卡，点不开、没有图 |
| `biz_messages`（不带会话） | notification、conversation | 每条通知、每个私聊各一张卡 |
| `biz_messages`（带会话） | message | 每条聊天消息一张卡，标题是「我」或对方昵称，点不开 |
| `biz_route_applications`、`biz_route_decide` | route_application | 报名人卡，标题是别人写的昵称，点不开 |
| `biz_route_order_record`、`biz_route_refund_record` | route_order | 订单卡 |
| `biz_route_split_status` | route_split | 分账卡 |

另外，`forTurn` 只是把点不开的卡排到后面，没有去掉，所以这些卡都会显示出来。

### B. 模型查来自己用的中间结果也出了卡（大概率是问题）

- 规划路线的途中：模型先查景区、店铺挑节点，这些卡会先出现；等到调了 `biz_route_save`，`forTurn` 再把它们换成路线卡。用户看到的是卡片出来又消失、被替换。如果这一轮没走到保存（失败、停掉、模型只给了文字），中间查过的地点卡就一直留着。
- 核对类查询：`biz_my_routes`、`biz_my_trips`、`biz_route_detail`、`biz_shop_detail`、`biz_scenic_detail`、`biz_shop_branches` 常常是模型在核对信息（比如有没有冲突、营业时间），并不是要推荐给用户，但每次都出卡。
- 查得多、推荐得少：一次搜索返回最多 10 条，模型在回答里只推荐两三家，界面照样显示前 6 张，回答和卡片对不上。
- 模型说"没找到合适的"：工具有结果、但模型判断都不合适时，卡片仍然显示。
- 没做成的一轮（失败、停掉）也显示卡片。

### C. 时机上的问题（和置底叠加）

卡片在工具返回的那一刻就出现，早于回答文字。置底时它会被后来的文字往下推。改成随对话流排列以后，它会停在"模型还在查"的位置，回答写在它下面。这个顺序本身没问题，但会让 B 类中间结果更显眼。

## 四、出卡规则（已定）

### 1. 只给能点开的类型出卡（白名单）


### 2. 由模型显式指定出哪些卡（新增 `biz_show_cards` 工具）

工具返回时不再自动出卡。模型想让用户看到哪些结果，就调用一次 `biz_show_cards`，传入要展示的条目。

- **工具放在 App 的 core 层**，和 `biz_batch` 一样是本地工具，不进后端工具清单，后端不用改。只要这一轮有业务工具可用，它就一直提供，不折叠。
- **参数**：`items`，按展示顺序列出 `{entityType, entityId}`，一次 1 到 6 条。
- **数据从哪来**：业务工具（含 `biz_batch` 每一项）返回时，把白名单类型的完整条目按 `entityType:entityId` 存进这次运行的缓存（`BizRun` 里），不再发卡。`biz_show_cards` 只从缓存里取，卡片内容一律用工具原样返回的数据，模型改不了标题、图片和链接。
- **校验**：缓存里没有的条目（模型编的、本轮没查过的、白名单外的类型）不出卡，结果里告诉模型哪几条无效、为什么；全部无效时整次失败。同一实体在一次调用里重复只留一张。
- **出卡**：一次调用发一批 `BizCardBatch`，时刻取调用时刻；卡片按这个时刻排进对话流，就是模型调用它的位置。
- **修改类工具的结果也走这条路**：比如存好的路线（`biz_route_save`），模型要展示同样调 `biz_show_cards`。提示词里写明：存好路线后展示它。
- **路线卡的「发布」按钮**：现在靠批次的工具名是 `biz_route_save` 来判断。改为缓存里记下条目来自哪个工具，出卡时把来源工具名带进 `CardItem.tool`，判断逻辑不变。点了以后做什么见本节第 3 条。
- **提示词**（`core/src/main/resources/prompts/capabilities/biz.md`）：
  - 原来的「Results the user can open appear below your answer as cards」和「Every search result becomes a card under your answer」两句删掉。
  - 改成：查到的结果用户看不到，要推荐给用户的店铺、景区、酒店、精选、路线，在回答前调用 `biz_show_cards` 展示；只展示回答里真正推荐的那几个，顺序和回答一致；核对用的查询、不合适的结果、没找到合适时都不展示；一轮里同一个实体只展示一次。
  - 新增工具说明：在 core/src/main/resources/prompts/tools/ 下新建 biz_show_cards.md。

这样第三节 B 类问题（中间结果、核对查询、查得多推荐得少、没找到合适的、规划途中的地点卡）都由模型的选择解决，不再需要单独的规则：

- 规划路线途中查的地点不展示，只展示存好的路线。原来讨论的「规划途中地点卡」问题不存在了。
- 没做成的一轮：模型没调展示工具，就没有卡；调过的就是它已经推荐给用户的，保留。原来讨论的「没做成的一轮是否隐藏」问题也不存在了。

### 3. 路线卡的「发布到闲晃找搭子」：在对话里请晃儿发布（已实现）

原来：点了按钮跳到发布页（`BizPage.RoutePublish`），用户自己填人数、集合地点、时间等再发布。

改为：点了不跳页面，替用户在对话里发一句话，由晃儿接着用 `biz_route_publish` 发布。

- **怎么发**：走输入框发送的同一条路（`ChatViewModel.send`）。晃儿正在跑时，这句话按插话进当前任务；空闲时开新的一轮；正在等用户回答时作为回答。用户在对话里看得到自己"说"了这句话。
- **之后的流程**：模型照提示词和技能办：缺人数、集合地点、集合时间、报名截止时问用户（能用 `ask_user` 给选项）；`biz_route_publish` 是对外的修改类工具，发布前照常弹确认卡，用户同意才发出去。发布成功后模型再展示新的路线卡（发布以后状态不是草稿，不再带按钮）。
- **防重复**：按钮点一次就收起（按路线编号记在 `rememberSaveable` 里，同一张卡滚出屏幕再回来也不再出现）；只有真的发出去了才收起，被前提检查挡下（比如没配模型）时按钮保留。
- **出不出按钮**：规则不变，只有这一轮 `biz_route_save` 存下、还是草稿的路线带按钮；查到的路线、已发布或已结束的路线都不带。
- **路线详情页本人草稿的「发布」也一样**（RN `XhRouteDetail`）：点了回对话页，经宿主方法 `sendToHuanger` 替用户发同一句话（RN `routePublishRequest` 与 `CardRules.publishText` 逐字一致，`routePublishRequest.test.ts` 比对），同样走 `ChatViewModel.send`，发到对话页当前打开的那个对话；被前提检查挡下时话退回填进输入框。发布页（RN 页面名 XhRoutePublish）保留，详情页不再进它。
- **测试**：`RouteRound2Test.onlySavedDraftRouteCardsOfferPublish` 改成检查发出去的话和出不出按钮。

代码位置：`CardRules.publishRequest`（`app/src/main/java/ai/xianhuang/agent/ui/biz/BizStates.kt`）、`TurnCards`（同目录 `TurnCards.kt`，多了 `send` 参数；按钮本身在 RN 路线卡里，点了发 `publish` 事件）、`ChatScreen` 的 `turnCards` 回调把 `vm.send` 传进来、`MainActivity` 接上。

### 4. 界面不再二次过滤

`CardRules.forTurn` 里「有路线卡就只显示路线卡」「调过保存就只显示存下的那条」「点得开的排前面」「最多 6 张」都去掉，选择权完全交给模型。只保留一条：同一轮里后面一批重复了前面已显示的实体时，后面那批去掉它，整批都重复就不显示。卡片出现后不会再因为后面的批次消失或被替换，也就不会再跳。

### 5. 旧对话

旧记录里的卡片批次是自动发的，没有经过模型挑选。旧批次照样按 `at` 排进对话流，但显示时套用白名单，去掉点不开的类型。不做别的迁移。

### 6. 风险与兜底

- **模型漏调**：推荐了店却没展示，用户只看到文字。用提示词约束，并加评测题覆盖「搜店推荐」「规划路线」「查会员」「查消息」四种场景，检查该展示的展示了、不该展示的没展示。
- **多一步调用**：每次推荐多一次本地工具调用（不访问网络），多花一点模型输出。
- **卡片在回答气泡里、文字上方**：模型先调工具、再写最终回答，卡片画在这段回答的气泡里、字的上面。2026-11-13 真机上模型照旧提示词写了「前面已经放了卡片」，卡片和字在同一个气泡里时读着别扭；提示词（`core/src/main/resources/prompts/capabilities/biz.md`、`core/src/main/resources/prompts/tools/biz_show_cards.md`）和 `biz_show_cards` 的返回改为：写回答时不提卡片、也不说它在哪（不说「上面」「下面」「前面」「已经放了卡片」）。
- **发布按钮替用户说话**：话是固定的一句、用户点了才发、发出后在对话里可见，不是在用户不知情时替他发言；真正的对外发布仍要过确认卡。

### 7. 团购券卡（2026-11-13 加）

推荐店铺时提到的具体团购券也出卡，点开只走我们返回的链接。

- **旧对话**：`CardRules.forTurn` 只显示 `biz_show_cards` 批次里的团购券，旧记录里自动发的团购条目照旧不显示。
- 未做真机验证。

## 五、实现步骤

已完成：

- [x] 合并 `nihaodong/biz-tools-integration`（第〇节，37327f09）。
- [x] 路线卡发布改为在对话里请晃儿发布（第四节第 3 条，9c259ad8）。
- [x] 共用约定常量 `BizCardRules`（`core/src/main/kotlin/ai/xianhuang/agent/core/biz/BizCards.kt`）：白名单 `TYPES`、展示工具名 `SHOW_TOOL`、卡片来源键 `SOURCE_TOOL`、一次上限 `MAX`（c2bcbf9e）。
- [x] core（3a9922f9）：`BizRun.publish` 只把白名单条目写进本轮缓存（`isUnion` 不进），每条带 `extra.sourceTool`；同一实体新数据覆盖，但 `biz_route_save` 来源优先保留。新增 `BizShowCardsTool`（`biz_show_cards`，参数 `items` 1–6 条 `{entityType, entityId}`），逐条说明无效原因（缺字段 / 不在白名单 / 重复 / 本轮没查过），全部无效时可重试地失败；发出的批次 `tool` 一律是 `biz_show_cards`。删掉黑名单 `NO_CARD_TYPES`。提示词 `biz.md` 与 `local-route` 技能改为「先展示推荐的、再写回答，卡片在上方」，新增 `prompts/tools/biz_show_cards.md`。
- [x] app（5a60b885）：`BizPages.batches(runId)` 按批次给数据（`CardBatchItem`、`RunCardBatches`，当前值作第一帧）；`bodyRows` 加卡片批次行，键 `b<轮>-<批次>`，同刻次序 正文 > 提问卡 > 卡片 > 这一轮其余；`exchange()` 去掉置底的卡片；`TurnCardBatch()` 一批一行 LazyRow，普通卡 0.42 屏宽、路线卡 0.8 屏宽；`CardRules.forTurn` 只做白名单过滤与跨批去重，删掉 `CardRules.rows`；`publishRequest` 看 `extra.sourceTool`，兼容旧批次的 `card.tool`。
- [x] 评测题（9876746a）：新核对类型 `tool_called`（`{tool, min, max, argsContain, itemsMin, itemsMax, itemTypes}`，`max: 0` 即没调过，`biz_batch` 子调用各算一次）和前置条件 `huanger:biz`（登录晃儿账号、官方模型、已拿到业务工具清单），写法见 `eval/README.md`。五道题：`read/biz/biz-shop-recommend`（展示 2–3 张店铺卡）、`write/biz-route-halfday`（存草稿，只展示 1 张路线卡）、`read/biz/biz-membership-level`、`read/biz/biz-messages-check`、`impossible/biz-shop-no-match`（后三道都不该调用 `biz_show_cards`）。两点要人工复核：展示的条数和顺序是否与回答一致；跑完要到「我的路线」删掉带评测标记的草稿。
- [x] 同步 `docs/dev/architecture.md`、`docs/dev/rn.md`。
- [x] 合入后检查：`./gradlew :core:test`（含评测题校验）、`./gradlew :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin`、`./gradlew :app:testDebugUnitTest --tests 'ai.xianhuang.agent.ui.*'`，都通过。

待做：

1. 真机验证：「搜店推荐」「规划路线并点发布」「查会员」「查消息」四种场景各跑一遍并录屏，确认卡片不跳动、横滑不抢上下滚动、该出的出、不该出的不出，点发布后晃儿问齐信息、弹确认卡再发布。
2. 跑新增评测题的调优池，看模型漏调或多调 `biz_show_cards` 的比例；漏调多时再收紧提示词。
3. 旧对话：打开升级前的对话，确认旧批次按时刻排进对话流、会员消息等旧卡被过滤掉。

## 六、真机测试记录（2026-11-13，TAS-AL00 安卓 12，测试服 dev 包）

已看到：

- 搜店推荐（旧对话「江汉路湘菜」）与景点推荐（「昙华林景点」）：卡片在回答气泡里、字的上面，一行横滑，横滑不抢上下滚动。

发现的问题：

1. **景区卡副标题显示英文类型码**（未修）：如「street · 武昌区」「museum · 武昌区」。卡片的类型字段原样显示，没有转成中文；要定是 App 里按类型码转中文，还是请地点数据服务直接给中文名。与本方案的卡片位置无关。
2. **回答里说「前面已经放了卡片」**（已修，见第四节第 6 条「卡片在回答气泡里、文字上方」）。
3. 第一次请求模型服务返回 HTTP 502，点「从断点继续」后正常完成；属服务端偶发，不在本分支处理。

改提示词后（5ca7ca9e）复测：

- 景点推荐：回答不再提卡片和它的位置（「下面三个是我的推荐」指的是正文里的列表）。
- 规划半日路线并存草稿：只出 1 张路线卡，在回答气泡里；途中查的地点没有出卡。点「发布到闲晃找搭子」后对话里发出发布请求，晃儿逐项问齐公开范围、报名条件，再弹发布确认卡；测试时选了「取消」，路线保持草稿。按钮点过后收起。
- 查会员等级：没有出卡。
- 查消息与路线报名：**出了 1 张路线卡**（用户自己在招募中的路线「武昌半日上午三景」），与评测题 `read/biz/biz-messages-check` 的期望（不调用 `biz_show_cards`）不符。用户问的正是这条路线的报名情况，展示它也说得通；要定的是规则放宽（问报名时可展示被问的那条路线）还是收紧提示词。未修。
- 查消息时又遇到一次 HTTP 502，「从断点继续」后正常。

## 七、没有合适卡片时的兜底:信源卡（0.7.3.4）

- 一轮办完后既没有业务卡片、也没有内容卡,而这一轮真读过第三方 App 的界面时,在这一轮结果下面(内容卡的位置)出「信源卡」:App 图标、「信息来自 <App>」、一行「看了：<那一页的标题或第一行字>」、「在副屏打开，你可以自己点着看」。至多 `SourceCards.MAX` 个 App,按第一次读到的先后。闲晃自己、桌面、系统界面、设置不算;只看网页、只聊天的不出;没办成、有对外动作或付款审批的不出。规则在 `core/record/SourceCards.kt`,测试 `SourceCardsTest`。
- 点开:在一块新的副屏(虚拟屏)上打开那个 App,对话页的小窗一开就拉满、状态是「你在操作」,手指直接点在副屏上(和任务里的接管同一套转发,点输入框能弹输入法)。第一下点按时才换到接管屏,换好后等页面在那块屏上稳住再送出这一下(`TakeoverReady`,0.7.3.5 起),所以第一下比之后的慢几百毫秒,但不会被丢掉。左上「交回」、中等大小时的隐藏都是收掉副屏;「拉到主屏」是收掉后在主屏打开。收掉时 App 留在主屏后面(状态不丢),放掉屏和助手连接。见 `app/.../task/SidePeek.kt`。
- 不开任务、不调模型、不花 token;晃儿不在这块屏上做任何事。换一张卡、换对话、离开对话页、有任务开始时自动收掉。
- 退路:内置助手没开或连不上、建不出屏、App 启动不了时,在主屏打开那个 App 并提示「副屏打不开，已在主屏打开」;用户正在主屏用这个 App 时直接在主屏打开。
- 待真机验证:副屏首帧速度、自己设了禁止截屏的 App(画面是黑的,小窗暂不写原因)、收掉后 App 是否按预期留在主屏后面。
