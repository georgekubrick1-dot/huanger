# 应用商店精简包（-Pstore）

应用商店用的精简包。和正式包同包名（`xianhuang.mobile`）、同签名、同后端，只留手机号验证码登录、对话和「连接应用」（只限各 App 官方自己出的 MCP）。取舍见 [ADR 0051](../decisions/0051-应用商店精简包只留手机号登录与对话.md)。

## 怎么打

```bash
cd rn && pnpm install --frozen-lockfile && cd ..
./gradlew :app:assembleRelease -Pstore
```

- 签名：同正式包，读本机签名配置（见 [build-and-release.md](build-and-release.md)）。
- 产物：在 app 模块构建输出的 release 目录里，有全架构包和 arm64-v8a 小包。
- 打完用 `aapt dump permissions` 和 `aapt dump badging` 核对：权限只能有 `INTERNET`、`ACCESS_NETWORK_STATE`；没有无障碍服务、`REQUEST_INSTALL_PACKAGES`、安装用的 FileProvider；`versionCode`、`versionName` 对得上下面的规则。

## 版本号

商店版和官网版共用一条 versionCode 线，按奇偶区分（用户 2026-11-19 定）：

| versionCode | 是哪个包 | versionName | 怎么打 |
|---|---|---|---|
| 偶数 | 应用商店版 | 在 `0.7.0.x` 上走、末位偶数、带 `-mi`：`0.7.0.4-mi`、`0.7.0.6-mi`… | `-Pstore` |
| 奇数 | 官网版 | 照官网自己的版本走（`0.7.1`、`0.7.1.1`…） | 不带 `-Pstore` |

- 例：商店 `0.7.0.4-mi` = 110，官网 `0.7.1` = 111，下一个商店 `0.7.0.6-mi` = 112，再下一个官网 = 113。没发的号也占着。
- 官网版总比同一组的商店版大 1，官网包能直接覆盖商店包升级（同包名同签名，数据保留）；商店版不会把同组官网用户降级。
- 合版发布时没有明确说要商店版，就只打官网版（下一个奇数）；要商店版时同一轮先占偶数给商店包、紧接着的奇数给官网包，官网版先发或同时发。
- `app/build.gradle.kts` 构建时校验：`-Pstore` 而 versionCode 或 versionName 末位不是偶数就失败；官网包 versionCode 是偶数只打 warning（发版脚本另查）。
- 版本号只在 `app/build.gradle.kts` 一处写；`-mi` 后缀由 `-Pstore` 自动加上。商店分支（`feat/store-build-0702`）和官网 release 分支各写各的版本号。

## 怎么做到的

- `app/build.gradle.kts`：`-Pstore` 打开 `BuildConfig.STORE`；各构建类型都叠一份清单 `app/src/store/AndroidManifest.xml`，用 `tools:node="remove"` 去掉其余权限（含依赖库带进来的）、组件、`queries` 和外部分享入口（只把桌面入口和连接应用授权完「回到闲晃」的 `.connect` scheme 加回来）；不带沙箱原生库和 `assets/runtime`、`sandbox`、`selfcheck`。
- 代码按 `BuildConfig.STORE`（编译期常量，R8 会把关掉的分支连同只在那里用到的类一起去掉）关掉入口和后台：
  - 启动（`HuangerApp`）：不起胶囊、实时私聊、手机操作、电脑连接、沙箱、主动服务、定时触发、日程同步、会员轮询。
  - 任务（`TaskRun`、`TaskService`）：工具只留对话、联网搜索（`web_search`，服务端完成，不要权限）和连接应用的官方 MCP；不起前台服务通知；不拿唤醒锁（清单去掉了 `WAKE_LOCK`，拿了会抛安全异常让任务直接失败）；不做意图判断和任务规格判断。
  - 纯聊天运行（`RunAssembler`：`capabilities` 为空集且不是子任务）：手机 provider 只作屏幕占位、不给模型任何手机工具；去掉屏幕类工具和问用户/确认/交还/等待等工具；外部 MCP（`mcp:` 开头的能力）照常给工具和段落，主循环照常多步调用。提示词只用 App 自带的 `system/chat-identity.md`、`system/chat-principles.md`、`capabilities/chat.md`（`SystemPrompt.chatOnly()`），接了连接应用时再拼 `capabilities/chat-apps.md`。金样见 `core/src/test/resources/prompt-surface/system/chat-only.txt`。
  - 首次登录引导（`IntroScreen`）只有两页：隐私、晃儿能陪你聊什么。
  - 对话示例、空状态提示、首页问候都用 App 自带的精简包文案（`chat_store_*`），不用后台下发的示例和问候；关于页标语和数据说明用 `about_store_*`。
  - 界面：登录页只留验证码登录；侧栏只有记忆和设置（不放安全中心：七条里大多讲手机操作，商店包没有）；设置只有账号、语言与外观、自动归档、记忆设置、连接应用、关于；账号页只有手机号、退出登录、注销账号；关于页有检查更新、官网、隐私政策、用户协议、反馈；输入框没有语音和附件；回复里的链接只显示文字、不能点开。
  - 没有会员、点数购买和购买弹窗；额度用完就照服务端原话提示。
  - 跳系统设置：没有无障碍服务、不带认字模型（ML Kit 只参与编译；商店政策写的是零 SDK），画不了高亮框，只带原版高亮键，并用一句提示说这一页要找哪一项（`SpotHint`，见 [ADR 0065](../decisions/0065-跳设置高亮先认结构换页即撤.md) 末节补记）。
- 后端已知残留：后端给带工具的请求统一前置 `huanger-environment.md`（描述手机操作能力），精简包靠 `chat-identity.md` 里「以本节为准」压住，真机问能力时回答正确。
- 正式包（不带 `-Pstore`）行为不变。

## 连接应用（只限官方 MCP）

- 连接器目录（`GET /v1/huanger/connectors/catalog`，打包一份在 core）每条有可选布尔字段 `official`（没写为 false），表示这个 MCP 是该 App / 服务官方自己出的。目录解析忽略未知字段。
- 自定义 MCP：设置首页有「MCP 服务器」，用户可以自己填地址添加远程服务（streamable-http、旧版 SSE，可 OAuth 或令牌），任务里照常连，工具调用不再被付款保护的 non-payment 合约拦下（`McpConnection.userAdded`，用户 2026-11-19 定「全部放行」，完整包同样生效），改东西、对外的操作照常按注解走审批；没有 stdio（没有沙箱，界面不给选项、校验也拒绝）。
- 任务开头连哪些见 `connectable()`：从目录接入的要是官方条目且地址核得上官方端点，手动添加的远程服务照连，stdio 的一律不连。
- 商店包不给 `McpServerStore` 传 stdio 启动器（沙箱不进商店包）；MCP 大结果不落沙箱工作区，只给截短的预览。
- OAuth 授权照常：跳浏览器或对方 App，授权完回调本机回环地址，「回到闲晃」走 `.connect` scheme；不加任何权限。

## 检查更新

- 商店包问 `${HuangerAccount.base()}/app/latest?channel=store`（`HuangerLinks.STORE_LATEST_API`）。返回 GitHub-release 风格字段，另有 update_target（store 或 web，没有按 store）、open_url、fallback_url；没有新版时回 `{}`，当「已是最新」。只按 tag_name 的版本号判断新旧，不看 assets、published_at（`Releases.fromStore`）。
- App 打开时悄悄查一次；有新版时关于页「检查更新」一行和对话页标题下（`StoreUpdateLine.kt`）提示，点「更新」用 ACTION_VIEW 打开 open_url（商店档是 `market://details?id=xianhuang.mobile`），打不开再开 fallback_url（`StoreUpdate`）。
- 比新旧时去掉商店渠道后缀（`-mi`、`-oppo`、`-vivo`、`-honor`、`-huawei`，`AppVersion.CHANNELS`）：同一个版本号、后缀不同或一个有一个没有，互相不算新版；版本号不同照常比（0.7.3.7 起，以前只去 `-mi`，别的渠道后缀被当成预发布，同号的官网版会被当成新版）。
- **审核期（store 档）只去应用商店**：落点只认 `market://` 和不是官网的 https 商店网页，官网（xianhuang.fun、xianhuang.ai 及子域）和任何 `.apk` 一律不开，服务端给错了也不开、不再退到官网首页（`StoreUpdate.storeOnly`）。对话页标题下照旧是一行字（`StoreUpdateLine`）。
- **应用内升级开关打开后（web 档）**：按服务端给的去官网下载页，最后退到官网首页；对话页标题下换成显眼的卡片（「发现新版本 x」、更新说明前几行、「立即更新」「稍后」），点「稍后」后这个版本改回一行字（`StoreUpdate.prominent`）。仍然只交给浏览器打开，不在 App 里下载安装。
- 商店包绝不在 App 里下载或安装 APK：清单去掉了 `REQUEST_INSTALL_PACKAGES` 和安装用的 `UpdateFilesProvider`，也不弹官网包的版本更新浮层和强制升级页。


## 测试

- main 上的版本号是官网号（奇数），-Pstore 会被奇偶校验挡下；出商店包时先把 versionCode / versionName 改成偶数号。
