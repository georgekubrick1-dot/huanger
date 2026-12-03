# React Native 业务页

0.6.8 起，业务页（发现、晃友、我的及各详情页）逐页从 Compose 迁到 React Native（RN）；0.7.1 起，「安排」Tab（`BizTab.Plan`）升级为原生 Jetpack Compose「超级日程」（`SuperAgendaScreen`），不再走 RN，仅在 bundle 与桥上保留 XhPlan（`RnBizPages.PLAN`）与 `RnPlans` 兼容。对话页、设置页仍是 Compose。本文写的是框架：子工程结构、原生桥、Compose 宿主、开关、构建与打包、门禁、体积，以及怎么新增一页。为什么这样接入见 [ADR 0004](../decisions/0004-业务页用React-Native-brownfield接入.md)。

## 聊天店铺卡与路线卡嵌入

聊天页保持 Compose，但店铺卡通过 `RnChatShopCard` 嵌入 RN 根 XhChatShopCard，直接调用发现页宝藏店铺的 `DiscoverShopCard()`，不是旧 Compose 店铺卡，也不是 RN 里的旧版通用店铺卡。它共享发现页的 MiniShopCard、miniShop 数据适配、局部主题与收藏逻辑，宽度沿用发现页网格列宽。卡片根只挂主题，不挂整页安全区、背景和返回键。

`chatCardEvent` 通过每实例 token 回传内容高度与点击；组合释放时删除回调并停止 surface。RN 内容自行测高，Compose 只给定宽度和测得高度，不硬编码文字区域。点击交回该实例的原生导航，不覆盖业务页栈的全局 navigator。此嵌入与业务页共用进程内 ReactHost。

聊天历史中的封面是短期签名地址。NetImage 的失败事件经 MiniShopCard、DiscoverShopCard 传回聊天卡片，后者按店铺 ID 通过既有 bizApi 获取新封面；每次挂载和输入地址版本最多尝试一次，新地址不同才重载。只更新封面，不覆盖已经核对的店铺事实。接口失败或仍给旧地址保留占位，不循环刷新；卸载后丢弃迟到的响应。

路线卡同理：`RnChatRouteCard` 嵌入 RN 根 XhChatRouteCard（`rn/src/pages/discover/ChatRouteCard.tsx`），直接画发现页「今日路线」的 `DiscoverRouteCard()`（内部为 `MiniRouteCard()`），收藏用 `useCardFavorites('ROUTE')`，宽度占满气泡内宽（`ROUTE_WIDTH`）。Compose 只传路线编号和卡片里已有的轻量字段（标题、城市、日期、封面、状态、地点数）；RN 挂载后用 `bizApi.route` 取完整路线（发起人、标签、价格、成员头像、站点）再画，取到前与取不到时用轻量字段拼出同款卡兜底，不留空白、不重试；同一进程里取到过的路线直接复用。草稿路线的「发布到闲晃找搭子」画在 RN 卡片下方，点了发 `chatCardEvent(token, 'publish', 0)`，Compose 照旧用 `CardRules.publishRequest` 在对话里发出请求，发出后以 `showPublish=false` 重建卡片收起按钮。两种卡共用 `RnChatCardSurface()`（`app/src/main/java/ai/xianhuang/agent/rn/RnChatCards.kt`）的生命周期、测高与回调注册。

## 发现页普通文字搜索

`rn/src/api/bizApi.ts` 中，店铺非空关键词且默认/Recommend 排序走独立 `GET /v1/places/shops/search`，只传城市、词、游标及页大小，不传坐标/排序。清空关键词仍是原浏览接口；Distance、Rating、Popular 保持原路径，本次不改距离排序。Agent 语义推荐不受影响。

后端须先完成 core-data 迁移、发布业务接口并开启 `PLACE_FAST_SEARCH_ENABLED`，再发 App。端点未开放或依赖失败展示现有可重试错误，不自动转为 AI 搜索、不崩溃。搜索游标原样透传，不与旧浏览游标混用。相关路由与发现页交互由 `rn/__tests__/api.test.ts`、`rn/__tests__/DiscoverPage.test.tsx` 覆盖；真机流畅度另行验收。

## 结构

```
rn/                               RN 子工程（pnpm，锁文件 rn/pnpm-lock.yaml）
  package.json                    RN 0.85.3、React 19.2.3、Hermes；codegenConfig 指向 src/native
  react-native.config.js          自动链接：安卓宿主是仓库根下的 :app，不是 rn/android
  index.js                        bundle 入口：把 registry 里的每一页注册成一个 RN 根组件
  src/native/NativeXhHost.ts      原生桥合同（TurboModule XhHost），codegen 据此生成 Java 基类
  src/bridge/host.ts              桥封装 host.*（页面一般不直接用，用 src/api 和 src/nav）
  src/bridge/hooks.ts             useHostColorScheme、useSession、usePoints
  src/theme/                      主题：T1 的 XhThemeProvider（scheme 取原生桥）、useXhTheme、useBiz（业务字号档）
  src/api/                        API 层：请求客户端、错误与文案、分页、数据模型、全部业务接口
  src/nav/                        导航 nav.*、页面地址 bizPage.*
  src/ui/                         公共组件（页面骨架、卡片、按钮、状态、分页列表、弹层……）
  src/biz/                        说法与格式化（copy.ts 对照 BizCopy）、会员展示规则（membership.ts）
  src/pages/registry.ts           RN 业务页登记处：名字 → 组件
  src/pages/me/                   「我的」Tab（XhMe）、编辑资料、我的收藏、本人路线（XhMyRoutes）；选图上传 upload.ts
  src/pages/membership/           会员中心、勋章详情、管理佩戴、贡献记录、情报站、投稿（规则 tipForms.ts 照 TipForms）
  src/pages/discover/             「发现」Tab（XhDiscover），状态照 Compose 的 DiscoverState
  src/pages/gallery/              组件画廊（开发者选项里进，深浅色截图验收）
  src/pages/plan/                「安排」Tab（XhPlan）：统一时间线，无页内双 Tab 和权限提示条；数据经桥读写本机
  src/pages/friends/              晃友 Tab（XhFriends，照小程序消息页）、晃儿通知（XhInbox，消息盒子与本机提醒合并）
  src/pages/people/               用户主页（XhUser）、关注 / 粉丝 / 晃友列表（XhFollows）
  vendor/xianhuang/               xianhuang 仓库的令牌与主题 provider 副本（脚本生成，不手改）；
                                  design-rn/ 是设计库组件副本（同上）
  scripts/sync-xianhuang.mjs      更新上面的令牌副本；sync-design-rn.mjs 更新设计库副本
  src/RnRoot.tsx                  每页的根：手势、安全区、主题
  src/testing/fakeHost.ts         jest 里顶替原生桥的假宿主
  __tests__/                      jest 单测
app/src/main/java/ai/xianhuang/agent/rn/
  RnHost.kt                       进程里唯一的 ReactHost（第一次打开 RN 页或进 App 后空闲预热时建）
  RnPage.kt                       @Composable RnPage(name, props, onBack)；RnProps
  XhHostModule.kt                 原生桥实现；RnLinks
  XhPackage.kt                    晃儿的 RN 包：XhHost + 覆盖 Appearance
  RnBridge.kt                     桥与宿主共享的深浅色、导航接口 RnNavigator；RnScheme、RnPaths
```

依赖只选 ui-native（`packages/ui-native` 的 peer）要的最小原生集合：`react-native-reanimated`、`react-native-worklets`、`react-native-gesture-handler`、`react-native-svg`、`react-native-safe-area-context`。没有引入 Expo Modules。

### 设计令牌从哪来

全站 light/dark semantic 令牌和 RN 主题 provider 在 xianhuang 仓库（`packages/tokens` 1.10.0 起 `themePolicy = light-dark`，provider 在 `packages/ui-native/src/theme`）。App 仓库不在那边的 pnpm workspace 里，整包引用 `@xianhuang/ui-native` 又要带上 heroui-native、uniwind、@gorhom/bottom-sheet、expo-blur 一串 peer，所以只复制四个文件到 `rn/vendor/xianhuang/`：生成物 `tokens.ts` 和 provider 的三个文件（import 改成相对路径，内容不动），来源提交记在 `rn/vendor/xianhuang/SOURCE.json`。令牌变了就在 rn/ 下跑 `pnpm sync:xianhuang <xianhuang 仓库路径>` 重新复制（`--check` 只比较），不要手改副本。

为什么这样见 [ADR 0005](../decisions/0005-业务页RN公共组件复制令牌并照ui-native重写.md)。ui-native 的组件（heroui-native + uniwind 实现）没有直接引用：它们读的是 component 片段令牌，只有浅色值；这边的公共组件照它们的尺寸重写，颜色全换成 semantic（深色跟着变）。

## 原生桥

TurboModule「XhHost」，合同 `rn/src/native/NativeXhHost.ts`，实现 `XhHostModule`。页面一律用 `rn/src/bridge/host.ts` 里的 `host`，不直接用合同文件。

| 方法 | 签名（TS） | 说明 |
| --- | --- | --- |
| getConfig | `(): {apiRoot, huangerApi, appVersion, buildType, packageName}` | 同步。`apiRoot` 就是构建时的 `-PhuangerApi`（默认 `https://api.example.com`） |
| getColorScheme | `(): 'light' \| 'dark'` | 同步。跟随设置里的外观（跟随系统 / 一直浅色 / 一直深色），与 `HuangerTheme` 一致 |
| getSession | `(): {signedIn, accountId, phoneMasked}` | 同步。手机号已打码 |
| getAccessToken | `(forceRefresh: boolean): Promise<string \| null>` | 业务访问令牌；快到期自动刷新，`forceRefresh` 强制刷新一次 |
| getPoints | `(refresh: boolean): Promise<{remaining, daily, usedToday, isMember, memberUntil} \| null>` | 点数与会员；`refresh` 先从后端取一次 |
| request | `(method, path, body: string \| null): Promise<{status, body}>` | 经 App 的业务 HTTP 客户端调后端：自动带令牌、401 串行刷新、带设备头。`path` 必须是接在 `apiRoot` 后面的绝对路径（`RnPaths` 检查，不能跨主机、不能 `..`）；断网时 `status` 为 0 |
| getLocation | `(): Promise<{lat, lng} \| null>` | 定一次位（系统定位，同 Compose 的 `BizPages.location()`）：没给权限时弹系统授权框；拒绝、定位总开关关着、定不到都为 null。发现页「离我最近」用；页面经 `host.location()` 调 |
| requestWithHeaders | `(method, path, body, headersJson): Promise<{status, body}>` | 同 request，另带页面自己的请求头（JSON 对象文本）。只收 `Idempotency-Key`（报名、发布、开私聊、投稿的幂等键）和 `X-Invoke-Mode`（业务工具调用方式），写了别的头整次被拒（`RnPaths`） |
| requestImage | `(path): Promise<{status, body}>` | GET 一张图片（路线静态地图 `/v1/routes/:id/map/image`），同样经业务 HTTP 带令牌。2xx 时 `body` 是 `data:image/png;base64,…`（只收 png / jpeg / webp、最大 4 MB，否则为空串，`RnPaths.imageDataUri`）；非 2xx 时 `body` 是后端的错误 JSON。页面经 `bizApi.routeMapImage(id, w, h)` 调 |
| openPage | `(page: string): void` | 打开一张业务页，参数是 `BizPage.encode` 的那一行（如 `membership`、`user\|<id>`、`route\|<id>`、`tab\|Discover`） |
| openRnPage | `(component, propsJson): void` | 在业务页栈上压一张 RN 页（`BizPage.Rn`） |
| goBack | `(): void` | 返回；已是第一页时退出业务页 |
| openHuanger | `(): void` | 回晃儿对话页 |
| askHuanger | `(text): void` | 回晃儿对话页并把这句话填进输入框（不自动发；已写了别的不覆盖），用于今日路线为空时的「让晃儿帮你排一条」 |
| sendToHuanger | `(text): void` | 回晃儿对话页并替用户直接发出这句话（与对话路线卡「发布到闲晃找搭子」同走 `ChatViewModel.send`）；没准备好等发不出时退回填进输入框。用于本人草稿路线详情的「发布路线」，话术为 `routePublishRequest`（与 `CardRules.publishText` 逐字一致），由晃儿用 `biz_route_publish` 发布 |
| openConversation | `(id): void` | 回对话页并打开这个对话 |
| openSettings | `(): void` | 打开 Compose 设置页 |
| openExternal | `(url): void` | 系统浏览器或对应 App 打开链接；`file`、`content`、`intent`、`javascript` 等不开（`RnLinks`） |
| toast | `(message): void` | 系统 toast |
| refreshUnread | `(): void` | 让宿主重拉未读数（`ChatRepository.refreshAllUnread`：私聊 + 晃儿通知），底栏晃友 Tab 的点跟着变；晃儿通知标已读后、进出晃友页时调，经 `host.refreshUnread()` |
| pickImage | `(): Promise<string \| null>` | 系统照片选择器选一张（不要权限），压成 JPEG（长边 ≤1600、质量 85，同 Compose `rememberImagePicker`）存进 App 缓存，返回 `file://` 地址；取消为 null，读不出 reject「读不出这张图片」（`RnMember`） |
| takePhoto | `(): Promise<string \| null>` | 系统相机优先前置自拍（不要相机权限；发送前置镜头兼容提示，厂商可忽略，仍可在相机内切换镜头；不改变对话附件拍照），压法与存放同 pickImage，返回 `file://` 地址；取消为 null，没有相机 reject「没有可用的相机」，读不出 reject「读不出这张图片」（`RnMember`）。创建AI形象页「拍照」用 |
| uploadImage | `(uri, purpose): Promise<{status, body}>` | 把 pickImage 给的图传到后端（申请凭证、直传、确认，core `BizApi.media.uploadImage`）；成功 `{"mediaId"}`，后端拒绝时是它的状态码与错误 JSON。`purpose` 只收 `AVATAR`、`PROFILE_COVER`、`SHOP_TIP_IMAGE`、`PERSONA_FACE`，`uri` 只认 App 缓存里 pickImage / takePhoto 生成的文件（`RnMember.fileOf`）。页面经 `pages/me/upload.ts` 调 |
| getTipSpot | `(): Promise<{lat, lng, address} \| null>` | 投稿位置：WGS-84 换成 GCJ-02 带地址（同 Compose `BizPages.tipSpot()`）；没权限、定不到为 null |
| pickVideo | `(): Promise<{handle, fileName, mimeType, sizeBytes, durationMs, thumbnail} \| null>` | 干饭雷达投稿选视频（系统 Photo Picker，只给视频）；返回不透明句柄 `video:<uuid>`（原生 `RnVideos` 记着 content Uri），整段视频不进 JS。取消为 null |
| uploadVideoPart | `(handle, partNumber, partSize, url): Promise<{status, body}>` | 按句柄读第 `partNumber` 片原文件，PUT 到后端签好的 OSS 地址（只认 https）；本机读不出来 status 为 -1，网络断开为 0。页面经 `pages/membership/tipVideoUpload.ts` 调（建会话、签名、续传、complete，见后端 docs/tips.md 4.2） |
| memberAction | `(action): void` | 会员中心「推荐行动」交给宿主，参数是 `MemberAction` 的名字：`MemberAction.SubmitTip` 进情报站、`MemberAction.ShareRoutebook` 进路书页、`MemberAction.AskHuanger` 回晃儿（同 Compose 会员中心）；另有 `Account` 打开「账号与会员」（活动页看邀请码、绑手机号，`BizHost` 的 `onAccount`） |
| getDeliveredReminders | `(): Promise<string>` | 本机晃儿定时提醒已送达的记录，JSON 数组 `[{triggerId, threadId, text, atMs}]`，筛法同 Compose 的 `ReminderFeed.local`（`RnReminders`）。RN 版「晃儿通知」页（XhInbox）把它和消息盒子合在一起显示，晃友页置顶行取最新一条；页面经 `host.deliveredReminders()` 调，取不到为空列表 |
| readCache | `(key: string): Promise<string \| null>` | 本机列表缓存（`RnCache`，`cache/rn-cache/<账号哈希>/<key>.json`）：按当前登录账号分，没登录、没有、读不出为 null；key 只收小写字母、数字、`-`（≤40）。页面经 `host.readCache()` 调 |
| writeCache | `(key: string, json: string): Promise<boolean>` | 写本机列表缓存（≤256KB，先写临时文件再改名）；key 不合规、没登录、太大为 false。退出登录时整个目录删掉，`AccountData.CLEARED` 里也有 |
| getPlans | `(): Promise<string>` | 整份本机安排（JSON 文本，形状见 `rn/src/pages/plan/types.ts`）：准时闹钟权限、定时任务、晃儿记下的事、界面文字。见下文「安排（本机）」 |
| setScheduleEnabled | `(id, enabled): Promise<string>` | 暂停 / 恢复一条定时任务（`TriggerRuntime.setEnabled`），返回改完后的整份 |
| runScheduleNow | `(id): Promise<string>` | 立即执行一次（`TriggerRuntime.runNow`，不改下次时间）；还在执行、已删时 reject |
| removeSchedule | `(id): Promise<string>` | 删除定时任务（`TriggerRuntime.remove`） |
| previewScheduleTime | `(id, value): Promise<string>` | 改时间的预览 `{valid, times}`：`value` 是以后的有效本地时间（`yyyy-MM-dd HH:mm`）时给接下来 3 次，和保存共用 `rescheduledTo` |
| rescheduleSchedule | `(id, value): Promise<string>` | 改下次时间（`TriggerRuntime.reschedule`）；不是以后的有效时间 reject，code `bad_time` |
| markAgendaDone | `(id): Promise<string>` | 晃儿记下的事标记完成（`HuangerApp.agenda`） |
| removeAgenda | `(id): Promise<string>` | 删除记下的事 |
| openExactAlarmSettings | `(): void` | 打开系统「闹钟和提醒」授权页（`TriggerRuntime.exactAlarmSettings`） |
| setPlanView | `(view): void` | 兼容旧宿主 `Timeline` / `Repeating` 协议；RN 统一显示时间线，收到 `Repeating` 时回报 `Timeline`，不再显示视图切换 Tab |

RN 安排页不显示闹钟权限提示条，不以 `getPlans.exact` 拦截页面访问，也不自动打开系统设置。对话中的权限引导和进入安排的逻辑由对话侧负责，不属于本次安排页修改范围；Compose 回退页保持不变。

事件（`host.onColorScheme` / `onSession` / `onPoints` 订阅，返回 `{remove()}`）：

| 事件 | 载荷 | 何时 |
| --- | --- | --- |
| onColorSchemeChange | `'light' \| 'dark'` | 设置里改了外观，或跟随系统时系统深浅色变了 |
| onSessionChange | Session | 登录、退出、被挤下线 |
| onPointsChange | Points | 点数或会员状态刷新 |
| onConversationsChange | 会话 id（整体刷新时为空串） | 私聊会话有变化：新消息、已读、重连补齐（`ChatRepository.conversationChanges`）；晃友页据此重拉会话列表，`host.onConversations` 订阅 |
| onPlansChange | 空串 | 晃儿在对话里记下、改了安排里的事（`FileAgendaStore.changes`）；安排页第一次 getPlans 后才订阅，`hostPlans.onChange` |

另外 `XhPackage` 覆盖了 RN 自带的 Appearance 模块，所以 RN 里的 `useColorScheme()` 也跟随晃儿设置，而不只看系统。

改合同的规矩：同时改 `rn/src/native/NativeXhHost.ts` 和 `XhHostModule`，重新构建（codegen 在 `preBuild` 前跑）。JS bundle 与原生代码同版本打进 APK，没有远程热更新，不存在新 JS 配旧原生的情况；但已经存在的方法不要改语义，后续页面子任务都依赖这一套。

### 图片缓存键去掉签名（0.6.18.3）

头像、图片地址多是 15 分钟到 1 小时有效的 OSS 签名地址，每次取资料、会话列表都换签名。Fresco 默认按完整地址做内存/磁盘缓存键，换了签名就认不出，于是「我的」等页面每次都重新下载头像：先露默认插画和占位底色，再冒出真图，看起来像渐显。`RnHost` 建 ReactHost 时给 RN 主包传入 `RnFrescoConfig`（和 RN 默认配置逐项相同，只换缓存键工厂 `RnImageCacheKeys`），缓存键去掉 Expires、OSSAccessKeyId、Signature、`security-token`、`x-oss-signature*`/`x-oss-credential`/`x-oss-date`/`x-oss-expires`、`X-Amz-*` 等签名参数，`x-oss-process` 这类改变内容的参数保留。前提同个人封面：对象内容换了就换新路径。升级 RN 时对照 `FrescoModule.getDefaultConfigBuilder` 核对 `RnFrescoConfig`。

「我的」/主页头像（rn/src/pages/me/design.tsx 的 ProfileAvatar 组件）有地址时只画图片（不先铺默认插画、不铺 NetImage 浅橙底），取图失败才退回默认头像。Compose 侧 `rememberNetBitmap` 对长边 ≤256 的小图（头像）另存缩好的 PNG 到 `cache/net-avatars/`，组合第一帧同步读内存或这份磁盘缓存，有就直接画真图；退出登录时 `NetImages.clear` 删掉。

### 个人封面本地缓存

RN 组件 ProfileCover（`rn/src/pages/me/design.tsx`）有自定义地址时不再铺内置封面，图片 `fadeDuration={0}`，不做淡入。首次加载在图片可用前保留页面底色；仅未设置封面或原图加载失败时显示内置封面。

宿主桥 `cacheProfileCover(url): Promise<string | null>` 经 `RnProfileCoverCache` 返回本账号的本地文件 URI；首次从 HTTPS 地址下载，之后优先读盘。缓存键使用去掉 query/fragment 的完整对象地址，签名刷新不重复下载，换对象自动换缓存。对象内容应使用新的对象路径发布，不能在同一路径覆盖图片。每账号最多保留 4 张、单张上限 12 MiB；目录在 `RnCache` 内，退出登录及清理数据沿用已有删除流程。缓存失败退回远端加载，本地文件加载失败也退回远端，不阻断页面。系统清缓存后首次访问需要重新下载。

### 安排（本机）

「安排」里的定时任务（`TriggerRuntime` 的账本）和晃儿记下的事（`HuangerApp.agenda`）都在手机上，不走后端。RN 页只经上表那组方法读写，页面里用 `rn/src/bridge/host.ts` 的 `hostPlans`；Kotlin 一侧是 `RnPlans`（`app/src/main/java/ai/xianhuang/agent/ui/biz/RnPlans.kt`）：

- 调度、开关、立即执行、改时间全用现有的 `TriggerRuntime`（和 Compose 安排页、对话里的 `LocalScheduleAdmin` 同一套），JS 里不重写调度、不碰存储文件；
- 卡片上的文字（重复规则与下次、上次结果、循环小标签、记下的事的时间与类型）和界面文字由 `RnPlans` 用 Compose 同一份 `ScheduleCopy` / `PlanTimeline` 算好，跟着 App 语言；JS 只负责摆（时间线的合并分组在 `rn/src/pages/plan/timeline.ts`，照 `PlanTimeline.build`，按手机时区分日）；
- 每个改动 resolve 改完后的整份，页面拿它重画；失败 reject 的 message 就是 Compose 页显示的那句（「这条任务仍在执行」「请输入未来的有效时间」……）；
- 读写在 IO 线程（账本是文件，立即执行会起前台服务）。

RN 安排页跟随宿主深浅色（深色参数见 [安排深色稿对照](plan-dark-design.md)），不渲染「已过去」标题或内容；历史安排与对话不删除，只有历史时显示空态。概览的「下一件」仍取已加载时间线中首日首项（时间升序；同一时刻定时任务/组、记下的事、路线依次，最后按 key 排序），不含待定和历史；启用但刚过触发时间的任务、尚未结束的事仍可入选。点击直接经 `nav.conversation` 打开关联的晃儿对话记录，不滚动安排列表、不执行任务。单条、组、记下的事分别用其真实 `threadId`；路线模型没有晃儿对话关联，缺关联仅提示。宿主用 `ChatViewModel.openSavedConversation` 验证本账号的记录确实存在，缺失或当前不能切换时保留页面并提示。现有桥只支持对话级定位，不支持消息锚点：定时任务没有来源 message/run 字段，记下的事虽存可选 `runId`，当前桥未导出；不推测消息或伪造 ID。


## Compose 宿主

```kotlin
RnPage(name = "XhMe", props = mapOf("id" to "r1"), onBack = back)
```

- `name` 是 `rn/src/pages/registry.ts` 里登记的名字，`props` 是 JSON 能表达的值（字符串、数字、布尔、null、列表、对象），换 `name` 或 `props` 会重建这张 RN 页。
- 深浅色读 `HuangerTheme.colors.isDark` 写进 `RnBridge`，页面当场换，不重建。
- 首帧过渡底：`BizHost` 与 `RnPage` 的 ReactSurface 原生视图共用 `RnPageColors.background(name, dark)`，不能用对话页 `HuangerTheme.colors.bg`（深色纯黑）。业务底与 `rn/vendor/xianhuang/tokens.ts` 的 `semantic.color.background.page` 一致：浅色 `#FAF8F5`（native 复用 `XhColors.Page`），深色 `#292929`。安排页浅色是定稿专用 `#FAF6F0` 加窗影图，深色仍为 semantic 页面底；`rn/src/theme/pageBackground.ts` 集中保存专用浅底并供安排页背景（`rn/src/pages/plan/PlanTimelineParts.tsx`）与 root 复用，不改最终颜色或图片。`rn/src/RnRoot.tsx` 接收登记名，在主题 provider 内给手势根与安全区 provider 设置对应实底，覆盖安全区尚未测量、children 尚未挂载的阶段。原生创建及运行中更新均对齐同一语义，不借用窗口级初始安全区，不因主题变化重建 surface。`rn/__tests__/rnRoot.test.tsx` 对 native 映射与 RN 正本做契约比较，令牌更新必须同步（见 [ADR 0013](../decisions/0015-RN业务页首帧用主题过渡底.md)）。
- 返回键先给 RN（页面里用了 `BackHandler` 的由它处理），RN 不拦再调 `onBack`。
- 跟随所在界面的生命周期通知 RN 前台、后台；离开组合时停掉这张页面。
- `RnHost` 在第一次显示 RN 页时，或已登录、开关开着时进 App 空闲后预热（`RnHost.prewarm`，预渲染「我的」，见 [ADR 0041](../decisions/0041-业务页进App后空闲预热RN并预渲染我的.md)）才加载 RN 的 so、起 Hermes；开关关着时进程里不加载 RN。

`BizHost()` 显示期间把 `BizRnNavigator` 登记成 `RnBridge.navigator`，桥上的导航都落到业务页自己的页面栈 `BizNavigator`。别的 RN 页用 `host.openRnPage(name, props)` 打开时压入 `BizPage.Rn`，同样能存进页面栈、进程重建后恢复。

## 开关

开发者选项（设置 › 高级 › 开发者选项，仅 debug、perf 包可见）里的「业务页用 React Native」，`FeatureFlags.rnBizPages`，默认开（`RN_BIZ_PAGES_DEFAULT`，路线宣发版用 RN 新版页面，旧 Compose 页冻结只作回退）；正式包读到的永远是关。

- 开着：`RnBizPages.forTab` 列出的 Tab 根页面用 RN（「我的」→ XhMe、「发现」→ XhDiscover、「晃友」→ XhFriends，以 `RnBizPages.forTab` 为准；0.7.1 起 `BizTab.Plan` 返回 `null`，始终走原生 Compose `SuperAgendaScreen`），切换当场生效；
- 开着时详情页也按 `BizHost()` 里的分支换成 RN：用户主页、关注列表、消息盒子（`RnBizPages` 的 USER、FOLLOWS、INBOX）；店铺、景区 / 酒店、景区与酒店列表、精选榜单、路线详情、发布、报名管理、成员（`RnDetailPages`，见下文「业务详情页」）；编辑资料、我的收藏、会员中心、勋章详情、管理佩戴、贡献记录、情报站、我的投稿、写投稿（`RnMePages`）。私聊页（`BizPage.Conversation`）、开私聊（`BizPage.DirectWith`）仍是 Compose：实时消息在原生侧，RN 只经 `nav.open` 打开它们；
- 关着：完全走旧 Compose 页，不加载 RN。旧页面在迁移期间保留，作为回退。

同一页开发者选项里另有「业务页组件画廊」（见下文），不受这个开关管。

## 构建与打包

- 先装 RN 依赖：`cd rn && pnpm install --frozen-lockfile`（Node 22.11+，pnpm 10）。`settings.gradle.kts` 从 `rn/node_modules` 引入 RN 的 Gradle 插件（`includeBuild`）并跑自动链接，没装时直接报错提示。
- 工具链：AGP 8.12.0、Gradle 8.14.3（RN 0.85 的最低要求），Kotlin 仍是 2.1.20；NDK 27.1.12297006、CMake 3.22.1 编 RN 的 C++ 入口 `libappmodules.so`（codegen 的 TurboModule 和自动链接的原生库）。
- 每个构建类型（debug、perf、release，含 `-PlegacyPackage`）都在打包时把 bundle 编成 Hermes 字节码，放进 `assets/index.android.bundle`（任务 `createBundle<类型>JsAndAssets`）。调试包不连 Metro 也能直接跑。
- 调试包开着开发支持：电脑上 `cd rn && pnpm start`，再 `adb reverse tcp:8081 tcp:8081`，打开 RN 页时优先用 Metro 的 bundle（可热重载），连不上就用内置的。只想连 Metro、省掉打包时间时构建加 `-PrnMetroOnly`。
- 不从网络下载 bundle，没有远程热更新。

## 门禁

- `tools/ci/merge-gate.sh`：第 4 步在 `rn/` 跑 `pnpm install --frozen-lockfile`、`pnpm typecheck`（tsc）、`pnpm lint`（eslint + prettier）、`pnpm test`（jest）；第 7 步用 `tools/ci/check-rn-bundle.py` 检查 debug 包。`.github/workflows/ci.yml` 另有 `rn` 一组，Gradle 的几组先装 RN 依赖。
- `tools/ci/check-rn-bundle.py <apk>…`：`assets/index.android.bundle` 存在且以 Hermes 字节码魔数开头（不是明文 JS），并且 `lib/` 下每个架构目录都有 `libreactnative.so`、`libhermesvm.so`、`libappmodules.so`。
- pre-push 钩子动到 `rn/` 时也跑门禁。

## 体积

对比同一提交 `f615bf3b` 接入前后的 perf 包（与 release 同配置，只差签名）：

| 包 | 接入前 | 接入后 | 增量 |
| --- | --- | --- | --- |
| arm64（`app-arm64-v8a`） | 89.35 MB | 101.80 MB | +12.45 MB（+13.9%） |
| universal（`app-universal`），只带 arm64-v8a、armeabi-v7a | 102.30 MB | 110.29 MB | +7.99 MB（+7.8%） |
| universal，照旧四种架构全带（对照，未采用） | 102.30 MB | 131.22 MB | +28.92 MB |

arm64 包的增量构成：dex 约 +4.8 MB（RN、Fresco 等 Java/Kotlin 代码）、Hermes 字节码 bundle 约 +2.1 MB（目前只有框架和一页，迁完业务页还会长）、`lib/arm64-v8a` 约 +5.5 MB（libreactnative 2.3、libhermesvm 1.0、reanimated + worklets 0.7、其余）。

universal 包的增量小于 arm64 包，是因为同时去掉了原来 x86 / x86_64 目录里的 ML Kit 等库（约 9.3 MB）。

架构的取舍：RN 的原生库每个架构约 5–6 MB（压缩后）。universal 包原来四种架构都带，照旧全带要多约 29 MB；而 APK 里只要某个架构目录有别的库（ML Kit、号码认证 SDK）却缺 RN 的库，那种手机打开 RN 页就会崩，所以「其余库全带、RN 只带 arm」不可行。0.6.8 起 universal 包只带 `arm64-v8a` 和 `armeabi-v7a`（`gradle.properties` 的 `reactNativeArchitectures`，其他架构目录整体去掉），x86 / x86_64 手机已基本没有、模拟器调试时临时加上即可。arm64 包不变，只带 `arm64-v8a`。旧包名过渡版（`-PlegacyPackage`）同样两包、同样带 bundle。

冷启动：`RnHost` 只在第一次打开 RN 页时创建，`HuangerApp.onCreate` 不碰 RN，开关关着的进程不加载 RN 的 so，冷启动的变化只来自 APK 与 dex 变大。本机 arm64 模拟器（Android 16）上 `am start -W` 各测两轮、每轮 8 次（perf 包、热身后）：接入前中位数 588 / 615 ms，接入后 551 / 479 ms，差异在模拟器的波动之内，没看出变慢。首次打开 RN 页时创建 ReactHost 用了 186 ms（logcat `RnHost` 的 `ReactHost ready in … ms`）；真机数字由验收补记。

## 主题

发现页按 Figma 09/10 使用页面局部语义令牌 `rn/src/pages/discover/appearance.ts`，通过 `rn/src/ui/miniapp.ts` 导出的局部外观 Context 只覆盖发现子树；全局主题与 vendor 副本不变。找晃友使用 `rn/src/pages/discover/CompactBuddyCard.tsx` 的紧凑行，保留真实资料、等级和关注状态，不引入无接口支持的排序。设计来源与差异见 09/10 核对记录。

- 根组件（`rn/src/RnRoot.tsx`）包一层 `rn/src/theme/XhThemeProvider.tsx`：内部就是 T1 的 provider，scheme 取原生桥（晃儿设置里的外观，`onColorSchemeChange` 推过来当场换，页面不重建）；不看系统的 `useColorScheme()`。
- 组件和页面里只用 `useXhTheme()`（T1 的主题对象：`colors`、`spacing`、`radius`、`typography`、`interaction`…，深浅两套键名一样）或 `useBiz()`（再加业务页的字号档 `type.*`，对照 Compose 的 `XhType`，颜色跟着 scheme）。
- 颜色只从令牌取，不写十六进制。要半透明就从令牌派生：`alpha(c.surface.chrome, 0.78)`。单测「颜色只从令牌取」会把组件画廊里出现的所有颜色和当前 scheme 的 semantic 颜色对一遍。
- 常用对照（Compose `XhColors` → semantic）：Page → `background.page`，Surface → `surface.default`，Line → `border.subtle`，Text / Text2 / Text3 → `text.primary` / `text.secondary` / `text.muted`，AccentSoft → `background.accentSoft`，BrandOnSoft → `brand.onSoft`，Brand → `brand.primary`（大块白字底用 `brand.strong`），Danger → `status.danger.onLight`，Success → `status.success.onLight`，Placeholder → `surface.neutral`。
- 单测、截图里要固定一种：`<XhThemeProvider scheme="dark">`。

### 设计库组件

Figma 定稿的组件来自设计库 `@xianhuang/design-rn`，副本在 `rn/vendor/xianhuang/design-rn/`（`src/` 加转成 WebP 的原稿图，来源提交在 `SOURCE.json`）。设计库更新后在 rn/ 下跑 `node scripts/sync-design-rn.mjs <design-library-rn 仓库路径>`（`--check` 只比较），不要手改副本。设计库只有浅色、不收 style：浅色直接用，深色由页面换成颜色取 semantic 的替身（例子 `rn/src/pages/me/design.tsx`），这是设计库补出深色版之前的过渡做法。设计库文案和本仓库原有文案冲突时，保留本仓库原文。为什么这样见 [ADR 0012](../decisions/0012-业务页引入设计库design-rn副本.md)。

设计库 2.0（Figma「闲晃 App 2.0」）是同一个副本里的单独入口 `rn/vendor/xianhuang/design-rn/src/v2/`：组件按 Figma 属性名调用（如 `<Button 类型="主要" 尺寸="大" 文案="…" />`），自带浅深两套皮肤，颜色用 2.0 主题色 `lightTheme` / `darkTheme`，文字用 Figma 文字样式 `themeTypography`。页面经 `rn/src/ui/designV2.tsx` 引入：`useV2Skin()` 把业务页深浅色换成设计库皮肤，页面自己的文字按 Figma 文字样式画。已按 2.0 画的页：勋章详情（`rn/src/pages/membership/BadgePage.tsx`）。2.0 没有的块（进度条、等级格子等）用同一套 2.0 令牌画，不混用 semantic 颜色；旧入口的组件仍照上面的过渡做法。勋章图一律用 App 自带的 L1～L10（`MedalImage`），不用设计库 MedalLarge；打包时 `rn/metro.config.js` 把副本 `src/v2/medals.generated` 换成空表，设计库勋章 webp 不进 APK。为什么这样见 [ADR 0058](../decisions/0058-业务页按设计库2.0迁移且本版不打包字体.md)。

### 字体

个性标签（设计库 `Tag`）和等级徽章用霞鹜文楷 LXGW WenKai TC Bold 的子集，打包在 `app/src/main/assets/fonts/LXGWWenKaiTC_bold.ttf`（约 2.1 MB）。字符集是 ASCII、GB2312 一级常用字和常用中文标点；用户写的标签里子集没有的字，安卓按系统字体逐字回退。

- 来源：设计库 design-library-rn 的 `assets/fonts/LXGWWenKaiTC-Bold.ttf`（Google Fonts `ofl/lxgwwenkaitc`），许可 OFL-1.1，登记在 `licenses/THIRD_PARTY_NOTICES.md`，全文随包放在 `app/src/main/assets/licenses/OFL-1.1-LXGWWenKai.txt`。
- 重新生成：`python3 tools/fonts/subset-lxgw.py <LXGWWenKaiTC-Bold.ttf>`（要 fonttools），脚本核对原字体的 SHA-256；换字体版本时同时改脚本里的校验值和这里。
- 用法：`rn/src/fonts.ts` 导出家族名 `DECORATIVE_FONT` 并调用设计库的 `configureTypography`（RnRoot 和 jest.setup 都会加载）。RN 按「家族名 + `_bold`」在 `assets/fonts/` 里找文件，所以样式里要配 `fontWeight: '700'`。
- 正文不打包字体，用系统字体（含按设计库 2.0 画的页，字重经 `fontWeight` 传给系统字体，见 ADR 0058）；`tools/fonts/subset-noto.py` 留着备用。
- 封面标语（Long Cang）已经栅格化成 `app/src/main/assets/profile/slogan-v1.png`。

## 公共组件清单与用法

全部从 `rn/src/ui` 一处 import（`import { XhScreen, XhCard, ... } from '../../ui'`）。尺寸照 Compose，颜色照上面的对照换成 semantic。

| RN 组件 | 对照 Compose | 文件 | 用法要点 |
| --- | --- | --- | --- |
| `<XhScreen>` | `XhPage()` + `XhTopBar()` | `rn/src/ui/screen.tsx` | 页面骨架：页面底色、顶栏（含状态栏安全区）、可滚内容（`onRefresh` 给了就能下拉刷新）、`bottom` 贴底栏；列表页 `scroll={false}` 里放 `<XhPagedList>` |
| `<XhTopBar>` | `XhTopBar()` | `rn/src/ui/screen.tsx` | `onBack` 不给默认 `nav.back`，给 null 不显示（Tab 根页面）；`right` 放按钮 |
| `<XhBottomBar>` | 详情页底部 `ActionBar()` | `rn/src/ui/screen.tsx` | 卡片底 + 上细线 + 导航栏安全区 |
| `<XhSectionTitle>` | 各页的分区标题 | `rn/src/ui/screen.tsx` | 右边可放「查看全部」 |
| `<XhCard>` | `XhCard()` | `rn/src/ui/cards.tsx` | 给 `onPress` 才可点；里面放 `<ListRow>` 时 `padding={0}` |
| `<ListRow>` | `EntryRow()` | `rn/src/ui/cards.tsx` | 图标 / `leading`、标题、`subtitle`、右边 `value` 和箭头；`divider` 画下分隔线，`danger` 危险色 |
| `<UserRow>` | `UserRow()` | `rn/src/ui/cards.tsx` | 关注按钮字取 `followLabel()`，自己那行不给 `onFollow` |
| `<TreasureShopCard>` | Compose 旧卡 `ShopCard()`（不跟着改） | `rn/src/ui/TreasureShopCard.tsx` | 宝藏店铺卡，照设计稿「发现-宝藏店铺」（闲晃 App 2.0 · 发现与安排）浅深两套；发现页、精选榜单、组件画廊共用。字段类型 TreasureShop（同文件导出），店铺数据用 `miniShop()` 换算；推荐官/体验官人数后端没有，用 `decorativeSocial(id)` 按店铺 id 固定出 15–95 的装饰数（仿小程序），头像在 `rn/assets/shop/` |
| `<SpotCard>` | `SpotCard()` | `rn/src/ui/bizCards.tsx` | 双列卡，`style={{ flex: 1 }}` 放进两列 |
| `<RouteCard>` | `RouteCard()` | `rn/src/ui/bizCards.tsx` | `draft` 时日期写「未定日期」、名额换地点数；`badge` 覆盖招募状态 |
| `<ResultCard>`、`<RouteResultCard>` | `ResultCard()`（BizCards.kt，对话里固定宽度、一行横滑）；对话里的路线卡已改嵌 RN 的 `DiscoverRouteCard()` | `rn/src/ui/bizCards.tsx` | 对话卡片样式，路线管理、行程也可用 |
| `<Price>`、`<FavoriteHeart>`、`<Gradient>` | `Price()`、`FavoriteHeart()`、卡片上的 Brush | `rn/src/ui/bizCards.tsx` | 渐变用 react-native-svg |
| `<XhTag>`、`<LevelBadge>`、`<XhChip>` | `XhTag()`、`LevelBadge()`、`XhChip()` | `rn/src/ui/tags.tsx` | 标签 `tone`：accent / neutral / success / warning / danger，`large` 是状态徽标那一档 |
| `<XhButton>` | `XhButton()` | `rn/src/ui/buttons.tsx` | `variant`：primary（`brand.strong` 实底白字）/ secondary（浅橙底）/ text / dangerText / danger；`busy` 转圈不响应，`small` 行内 |
| `<XhIconButton>`、`<XhIcon>` | 顶栏圆按钮、`HuangerIcons` | `rn/src/ui/buttons.tsx`、`rn/src/ui/icons.tsx` | 图标路径和 Compose 同一套，`label` 必填（读屏） |
| `<XhTabs>`、`<XhSegmented>` | `XhTabs()`；ui-native 的 RouteSegmentedTabs | `rn/src/ui/tabs.tsx` | 页签条（下划短线）/ 分段切换（浅底槽） |
| `<NetImage>`、`<Avatar>`、`<MedalImage>` | `NetImage()`、`Avatar()`、`MedalArt` | `rn/src/ui/media.tsx` | 占位底 + 失败留占位（`fallback` 一句话）；头像无图写名字第一个字；勋章图走 APK 的 assets |
| `<LoadingState>`、`<EmptyState>`、`<ErrorState>`、`<Spinner>` | `CenterState()`、`EmptyState()`、`ErrorState()`、`Spinner()` | `rn/src/ui/states.tsx` | 错误文案用 `errorText()`，和 Compose 一字不差 |
| `<LoadableView>`、`pageStatus()` | `LoadableContent()`、`PageStatus()` | `rn/src/ui/states.tsx` | 一次性加载三态 / 整页加载中、出错、空 |
| `<XhPagedList>`、`<PagerFooter>` | `PagerEffects()` + `PageStatus()` + `PagerFooter()` | `rn/src/ui/paged.tsx`、`rn/src/ui/states.tsx` | 首屏三态、距底 6 项预取、末尾转圈 / 点击重试 / 没有更多了、下拉刷新；`columns={2}` 双列；`background` 换列表底色；`empty` 换空态 |
| `<XhBottomSheet>`、`<XhActionSheet>` | `ModalBottomSheet`、`DropdownMenu` / 操作面板 | `rn/src/ui/overlays.tsx` | 底部弹层（标题、关闭、内容可滚）/ 操作菜单（点了先关再执行，`danger` 项） |
| `<XhDialog>` | `AlertDialog`、`ReasonDialog()`、`ApplyDialog()` | `rn/src/ui/overlays.tsx` | `danger` 确认用危险色；`input` 带输入框，确认回调拿到去两头空白的字，`onInputChange` 跟着输入变；`children` 放在输入框下面（改时间的预览） |
| `toast()` | `NoticeToast()` | `rn/src/ui/overlays.tsx` | 经桥用系统 Toast |
| `useMini()`、`messageTime()`、`favoriteTime()` | 线上小程序的组件令牌 | `rn/src/ui/miniapp.ts` | 复刻小程序的页面取这里的尺寸、字号、颜色（浅色是小程序原值，深色按同一语义映射到 semantic）；素材在 `rn/assets/miniapp/`，来源见那里的 SOURCE.md |
| `<MiniSectionHeader>`、`<MiniRouteCard>`、`<MiniBuddyCard>` | 小程序搭子广场 `pages/route-square` 的路线卡（`home-route-card`）、设计库找晃友卡的同几何替身；分区标题是首页的，发现页不用 | `rn/src/ui/miniCards.tsx` | 发现页对照店铺页和搭子广场，不对照小程序首页。店铺卡用 `<TreasureShopCard>`；路线卡浅色有价格时用设计库路线卡，否则用 `<MiniRouteCard>`；找晃友浅色用设计库找晃友卡（`rn/src/pages/discover/libCards.tsx`）。空态保留 huanger 原句；字段换算见 `rn/src/pages/discover/miniModels.ts` |
| `libMedia()`、`libText()`、`libList()`、`libCount()` | — | `rn/src/ui/designLib.ts` | 把 huanger 数据整理成设计库组件要的形状（组件强校验 props）；签名图片地址是 https，原样通过 |

说法与格式化（距离、价格、路线状态、集合时间、关注按钮字、资料限制……）在 `rn/src/biz/copy.ts`，逐条照 `BizCopy`；会员中心的展示规则在 `rn/src/biz/membership.ts`，照 `MembershipLook`。时间一律按北京时间算，和 Compose 一样。

**组件画廊**：开发者选项（debug、perf 包）›「业务页组件画廊」，登记名 XhGallery（`RnBizPages` 的 GALLERY），不看「业务页用 React Native」开关，要登录。顶上「跟随设置 | 浅色 | 深色」当场切；验收时浅色、深色各截一屏（整页可滚动截长图）。

## API 客户端

`rn/src/api` 一处 import。所有请求经原生桥（App 的业务 HTTP：带访问令牌、401 串行刷新后重发一次、带设备头），页面不拿令牌、不拼主机名；路径与参数照 core 的 `BizApi`。

```ts
import { bizApi, api, errorText, usePager, useLoadable, newIdempotencyKey } from '../../api';

// 现成的接口:返回页面模型(照 Compose 的 BizModels.kt),失败抛 BizError
const { value, reload } = useLoadable(() => bizApi.route(id), [id], { key: `route:${id}` });
const { pager, state } = usePager((cursor, limit) => bizApi.shops({ city, query, sort, cursor, limit }), [city, query, sort]);

// 要幂等键的写操作:一次点击生成一个,网络重试用同一个
const key = useRef(newIdempotencyKey()).current;
await bizApi.applyRoute(id, message, key);

// 还没封装的接口:直接用 api
const data = await api.get<Wire>('/v1/xxx', { cursor, limit: 20 });
await api.call('POST', '/v1/xxx', body, { idempotencyKey: key });

// 出错时给用户看的话(和 Compose 一字不差)
catch (e) { toast(errorText(e)); }
```

- **错误**：非 2xx 按后端统一格式 `{error:{code,message,requestId}}` 解析成 `BizError`（`status`、`code`、`message`、`requestId`、`retryable`）；不是标准格式时按状态码给码和文案；断网 status 0、code `NETWORK`；2xx 但解析不了是 `BAD_RESPONSE`。规则照 core 的 `BizApiError` 和 App 的 `BizCopy`，两边要一起改。
- **分页**：`Pager` 的语义照 Compose 的 `Pager`：`loadMore` 取下一页（加载中、到底、出错、刷新中不重复发）、`retry` 清错再取、`refresh` 从头取并丢掉在途的那次、`update` / `remove` 本地改几条；后端没给 `nextCursor` 就是到底；团购首页带回的 total、note 翻页不丢。`usePager` 依赖变了就建新的从第一页重来。`revalidate` 是「先显示上次的、后台取新的」：已有条目时不进刷新态，第一页取回来整页替换，失败留着旧的；还没有条目就照常取首页。`prime(items)` 在还没有条目时先摆上本机缓存的第一页，第一页回来整页换掉，摆着缓存时不往下翻；后端已回过一页后再到的缓存不摆。晃儿通知的消息盒子和本机提醒放在页面外按账号共用一份（`rn/src/pages/friends/noticesStore.ts`），消息盒子第一页还经 `writeCache('inbox-v1')` 存到本机、App 重开后先 `prime` 出来；晃友页置顶行和 XhInbox 挂上时先显示这份再 `revalidate`；消息盒子第一页还没回来时本机提醒先显示。
- **进页面不闪占位**：`useLoadable` / `usePager` 的最后一个参数给缓存键（`{ key, persist }`，依赖变了键跟着变，如 `route:<id>`）后，进页面先摆上次取到的、后台静默重取，回来整份换掉，重取失败留着摆着的；没有缓存才是加载中。缓存在 `rn/src/api/loadCache.ts`：进程内存（首帧同步可用）按当前账号，换号整份清掉；`persist: true` 再经 `writeCache` 存本机（键只收小写字母、数字、`-`），App 重开后也有，退出登录随 `RnCache` 目录删掉。会员数据共用 `MEMBERSHIP_CACHE`，佩戴保存后就地更新。状态随时在变、页面只认第一份的（如人脸资料的生成状态）不加缓存。第一次加载给 LoadableView 传 placeholder（或直接用 GhostState）：拿 `rn/src/biz/placeholders.ts` 的空数据按真内容画但看不见，占位和真内容一样高，数据到了不跳。Compose 业务页同理：`BizMemo`（内存、按账号，退出登录清空）+ LoadableContent 的 placeholder（`BizPlaceholders`）；路书页用 `AccountSnapshot`、路书广场用 `PlazaMemo`。
- **数据模型**：`rn/src/api/models.ts` 照 `BizModels.kt`（同名同字段，枚举写成字符串联合）；线上原始形状在 `rn/src/api/wire.ts`（照 core 的 `BizModels.kt`），只在 `rn/src/api/bizApi.ts` 里转换，页面不用。
- **桥上还没有的**（页面要用时先扩桥）：私聊实时消息与对话里的工具卡片。选图上传（`host.pickImage` / `uploadImage`）、投稿位置（`host.tipSpot`）、投稿视频分片上传（`host.pickVideo` / `uploadVideoPart`）已有。

## 业务详情页

店铺、地点、精选和路线的详情与管理页（T8），对照 Compose 的 `DetailScreens.kt`、`RouteDetailScreen.kt`、`RouteManageScreens.kt`、`RouteManageStates.kt`。不要和 App 自己的晃儿路书（`RoutebookScreen.kt`）混淆。

| BizPage（编码） | RN 登记名 | props | 页面目录 |
| --- | --- | --- | --- |
| `Shop`（`shop\|<id>`） | XhShopDetail | `{id}` | `rn/src/pages/details/` |
| `Spot`（`spot\|<Scenic/Hotel>\|<id>`） | XhSpotDetail | `{type, id}` | 同上 |
| `Spots`（`spots\|<type>`） | XhSpots | `{type}` | 同上 |
| `Curations`（`curations\|<city>`） | XhCurations | `{city}`（没选为默认城市） | 同上 |
| `Curation`（`curation\|<listId>\|<title>`） | XhCuration | `{listId, title}` | 同上 |
| `Route`（`route\|<id>`） | XhRouteDetail | `{id}` | `rn/src/pages/route/` |
| `RoutePublish`（`rpublish\|<id>`） | XhRoutePublish | `{id}` | `rn/src/pages/routeManage/` |
| `RouteApplications`（`rapps\|<id>`） | XhRouteApplications | `{id}` | 同上 |
| `RouteMembers`（`rmembers\|<id>`） | XhRouteMembers | `{id}` | 同上 |

- 换成 RN 的地方只有一处：`BizHost()` 收到这些 `BizPage` 时按开关查 `RnDetailPages.of(page)`。所以从哪进来都一样：别的 RN 页（`nav.open(bizPage.route(id))`）、旧 Compose 页、对话里的卡片（`TurnCardBatch()` → `openBiz`）、消息盒子与收藏（`inboxTarget` / `favoriteTarget`）、系统通知和 `BizLinks`（`MainActivity` 的 `open_biz` 附加数据）都先变成 `BizPage`。
- 规则（按钮、提示条、参与要求、发布校验、店铺画像清理）是纯函数，逐条照 Compose：`rn/src/pages/route/rules.ts`、`rn/src/pages/routeManage/publishRules.ts`、`rn/src/pages/details/shopProfile.ts`，单测 `rn/__tests__/routeRules.test.ts` 与 Kotlin 那边用同样的输入。
- 路线地图：卡片按自身像素尺寸经 `bizApi.routeMapImage` 要图（同一尺寸不重取、失败可重试），全屏页双指缩放 1–5 倍、双击 2.5 倍、放大后拖动。
- Compose 里写死的场景色（白卡、暖色描边、蓝色标签……）一律换成 semantic，深色下跟着变；尺寸照 `XhRouteDetail`。

## 大赛活动页

XhCampaign（`rn/src/pages/campaign/`）：AI Phone Use 大赛活动页，侧栏大赛入口（`app/src/main/java/ai/xianhuang/agent/ui/DrawerCards.kt` 里的大赛横幅，`CampaignEntryStore` 问 `GET /v1/huanger/campaigns/current`，有活动才显示）用 `BizPage.Rn("XhCampaign")` 打开。接口与阶段、按钮、排名条文案的纯计算在 `rn/src/pages/campaign/campaignModel.ts`，单测 `rn/__tests__/campaign.test.tsx`；后端合同见 后端仓库 仓库的 docs/huanger-campaign.md。底图在 `rn/assets/campaign/`（1080 宽），文字和数据按底图坐标画在上面；倒计时用服务器时间，每分钟刷新，回前台重拉；四张榜各自加载、各自重试；报名浮层是 `EnrollSheet.tsx`（姓名、自填大陆 11 位手机号 + 短信验证码、学校搜索、路书自动分享开关）。报过名后底部按钮换成「保姆攻略」，点进 RN 页 XhCampaignGuide（`rn/src/pages/campaign/CampaignGuidePage.tsx`，配图在 `rn/assets/campaign/guide/`）。头图「详细规则」和报名浮层「赛事公告」打开 RN 页 XhCampaignRules（`CampaignRulesPage.tsx`，参赛公告精简版全文逐字录入，公告改了这里跟着改；不再用后端 `rulesUrl`）。两张图文页共用排版组件 `docKit.tsx`。

## 导航

```ts
import { nav, bizPage } from '../../nav';

nav.open(bizPage.route(id));          // 打开一张业务页(BizPage 编码);宿主决定画 Compose 还是已迁的 RN 页
nav.openRn('XhRouteManage', { id });  // 压一张 RN 页(登记名),props 只能是 JSON 能表达的值
nav.back();                           // 返回;已是第一页时退出业务页
nav.tab('Discover');                  // 换底部 Tab(详情页都丢掉)
nav.huanger(); nav.conversation(id); nav.settings();
nav.external(deal.webUrl, deal.appUrl); // 团购外链:先 App 链接后网页
```

- 页面栈只有一个，在 Compose 宿主（`BizNavigator`）里，RN 页不另建栈；进程重建后照样恢复。
- `bizPage.*` 和 `BizPage` 的编码一一对应（`rn/src/nav/pages.ts`），改一边要改另一边；消息盒子、收藏点开去哪用 `inboxTarget()`、`favoriteTarget()`。
- 页面子任务迁完一张后，别的页继续用 `nav.open(bizPage.xxx())` 就行：宿主在 `BizHost()` 里按开关把那个 `BizPage` 换成 `RnPage(...)`，调用方不用改。
- 单测里看 `fakeState.calls`（如 `['openPage', 'route|r1']`）。

## 怎么新增页面

1. 在 `rn/src/pages/<页面>/` 写组件：骨架用 `<XhScreen>`，列表用 `usePager` + `<XhPagedList>`，详情用 `useLoadable` + `<LoadableView>`，颜色只从 `useBiz()` / `useXhTheme()` 取，数据只用 `bizApi` / `api`，导航只用 `nav`，文案和格式化先找 `rn/src/biz/copy.ts`。
2. 在 `rn/src/pages/registry.ts` 登记一个名字（如 XhDiscover），名字发布后不改。
3. 接到宿主：
   - 整个 Tab 根页面：在 `RnBizPages` 的 `forTab` 加一行，开关打开时替换旧 Compose 页；
   - 详情页：在 `BizHost()` 的分支里按开关把对应的 `BizPage` 换成 `RnPage(...)`，props 从 `BizPage` 的字段来；别的 RN 页照样 `nav.open(bizPage.xxx())`。只在 RN 里用、Compose 没有对应页的，用 `nav.openRn('XhXxx', props)`。
4. 缺接口：先在 `rn/src/api/bizApi.ts` 加（路径照 core 的 `BizApi`，线上形状写进 `rn/src/api/wire.ts`、页面模型写进 `rn/src/api/models.ts`）；缺原生能力：先改合同 `rn/src/native/NativeXhHost.ts`，再改 `XhHostModule`，最后在 `rn/src/testing/fakeHost.ts` 补假实现。
5. 公共组件不够用时：先看能不能给现有组件加一个参数；确实是新组件就放进 `rn/src/ui/`、在 `rn/src/ui/index.ts` 导出、加进组件画廊和本文的清单。页面目录里只放这一页自己的东西。
6. 写 jest 单测（`rn/__tests__/`，假宿主 `fakeState.responses` / `handlers` 预设响应、`fakeEvents` 推深浅色和登录态），本地跑 `pnpm typecheck && pnpm lint && pnpm test`。
7. 深浅两套都要真机截图验收（开发者选项打开开关，设置里的外观切到浅色、深色），与自动测试分开记录。
