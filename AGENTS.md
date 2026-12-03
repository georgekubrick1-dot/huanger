# AGENTS.md

闲晃安卓 App（晃儿）的前端仓库：Kotlin 纯逻辑核心 `:core` + 安卓宿主 `:app`，包名 `xianhuang.mobile`（代码命名空间 `ai.xianhuang.agent`）。人和 AI 编码助手都按本文件工作；本机 `CLAUDE.md` 已在 `.gitignore` 中，需要时软链接到本文件（`ln -s AGENTS.md CLAUDE.md`）。细节在链接的文档里，本文件只放常驻规则。

## 仓库结构

```
core/              纯 Kotlin（JVM）：主循环、工具、能力的平台无关部分、上下文、记忆、知识；
                   提示词、内置知识与技能在 core/src/main/resources/
app/               安卓宿主：界面、前台服务、虚拟屏、无障碍、WebView、沙箱、账号与同步
tools/             relay（远程 CLI/MCP 网关，Go）、sandbox（原生程序重建）、huanger（电脑端 CLI/Skill）、ci（合版检查）
docs/              用户文档；docs/dev/ 工程文档；docs/decisions/ 技术决策。入口见 docs/README.md
```

协作仓库：

- **后端**未开源：账号、模型代理、语音、同步、版本、反馈都在后端。App 的服务端接口在 `/v1/huanger/*`，构建时用 `-PhuangerApi=` 指定服务地址。

## 必须遵守

- **基准分支**：拉分支、做对比、跑基线一律以 origin/main 为准。
- **环境**：JDK 17、Android SDK Platform 36、NDK 27.1，使用仓库内 Gradle Wrapper；Gradle 构建前先 `cd rn && pnpm install --frozen-lockfile`。签名文件、`local.properties`、密钥不提交。
- **业务页 RN**：RN 页面只经原生桥「XhHost」 拿登录态、调后端、做导航，不自己存令牌、不直连第三方；不做远程热更新。见 [RN 业务页](docs/dev/rn.md)。
- **模块边界**：`:core` 不依赖安卓；能力（`core/cap/<能力>/`）依赖核心，核心不引用能力，能力之间互不引用，只有装配层同时认识几种能力（`PackageDependencyTest` 检查，存量违规在白名单里只许减不许增，规则见[架构 §1](docs/dev/architecture.md#1-模块与分层)）。
- **行为合同**：反复回归过的行为在 `docs/dev/contracts/`（一份一个行为，含对应测试）；改其中列出的代码前先读对应合同，改了行为同一提交改合同。
- **服务端接口**：只调后端仓库的接口，不在 App 里直连模型、短信、地图等第三方服务；接口合同以后端仓库为准。
- **文档与代码一致**：文档里反引号包着的路径、类名、工具名必须在仓库里真的存在；不写死会变的个数（`DocsConsistencyTest` 检查）。README 生成段落用 `./gradlew updateReadme` 更新。
- **换行**：文本文件统一 LF（`.gitattributes`），金样、提示词、README 按字节比较。
- **验收**：编译、单测通过不等于功能可用；改界面或设备操作要有真机结果，与自动测试分开说明（见[构建与发布](docs/dev/build-and-release.md)）。

## 提交前

- 跑覆盖本次改动的检查：`./gradlew :core:test :app:testDebugUnitTest`，必要时 `:core:cliTest`、`:core:relayTest`、`:app:assembleDebug`；改了 `rn/` 跑 `pnpm typecheck && pnpm lint && pnpm test`。
- 提交信息 `类型(范围): 中文说明`。见[开发规范](docs/dev/development.md#提交信息)。
- 有两种以上可行方案并做了取舍、影响多个模块、或偏离常规做法时，写一篇 ADR（[docs/decisions/](docs/decisions/README.md)）。
- 改了行为就同步改受影响的文档；每个事实只有一个归属文档，其他地方只链接（[docs/README.md](docs/README.md#文档规则)）。

## 合规与防滥用（硬规则）

闲晃是「用户本人、在自己手机上、一笔一笔确认」的助手，不是群控或刷量工具。

**不对抗平台检测，下面这些一律不做：**
- 伪装触摸：随机化坐标、压力、轨迹、按压时长等，让注入的输入看起来像真人；
- 随机化或伪造设备指纹（Android ID、OAID、机型、传感器、安装列表等）；
- 向别的 App 隐藏或改名无障碍服务、隐藏开发者选项 / 无线调试状态；
- 绕过虚拟屏 / 副屏检测，或让别的 App 以为自己在主屏上。

少数 App 在虚拟屏或无障碍下用不了，就交给用户自己操作（hand_to_user），不想办法绕过去。

**不提供批量和远程操控的入口：**
- 电脑连接（MCP，局域网 / USB）只在用户本人打开「开发者模式」且是畅享会员时开放（`DeveloperModeSettings`，失去资格自动关闭）；远程网关（relay）不开放；不要放宽这些条件；
- 不做一人多号、一机多号的批量操作；
- 付款的最后一步必须由用户本人完成：晃儿按用户要求下单、去支付，停在支付密码 / 指纹 / 人脸 / 短信码这一步交给用户（`PaymentAuth`，程序拦截）；先用后付 / 免密支付 / 月付 / 分期这类不经验证就扣款的，一律先要用户本人这一次的同意（`DeferredPay`）。

## 提示词

- 模型看到的固定文字只放在 `core/src/main/resources/`（`prompts/`、`skills/`、`knowledge/`）和后端的运行环境说明（本仓库副本 `core/src/test/resources/prompt-surface/environment.md`），不写成代码里的字符串。
- 骨架用英文、内容按场景定；App 叫闲晃，Agent 自称晃儿；默认简体中文回复。规则、长度上限和术语表见 [prompts/README.md](core/src/main/resources/prompts/README.md)，知识与技能的写法见 [docs/dev/knowledge-format.md](docs/dev/knowledge-format.md)。
- 改提示词后用 `./gradlew :core:test -PupdateSnapshots` 更新金样一起提交；会影响模型行为的改动先在评测调优池（`-e evalSplit tune`）对比，不变差才合入。

**防刷在后端做：**
- 频率、并发和成本上限，以及设备与账号的绑定，都在后端；
- App 只上报动作类型和设备状态这类诊断信息（`X-Huanger-Device` 头），不上报内容。

## 数据

- 聊天和原始记录默认只留本机。个人云备份必须由用户主动开启；“上传给开发者”必须单独授权所选对话/任务，不能将个人备份视为开发者分析授权。「帮助改进晃儿」（`experience-v1`）0.6.3 起删除（App 与网关都不再收经验）；路书分享（`route-v1`）按账号单独授权，只上传结构化路线，不带对话、原话、截图和运行记录，可随时全部撤回，详见 `docs/dev/record-backup.md`。
- 新备份走独立的 `/records` 命名空间，旧客户端清理 `/sync/conversations` 不得删除新备份。
- 运行日志不等于可重放检查点；跨设备接续必须核验执行权和未知副作用，不能从日志自动重放付款或消息。
- 模型、OSS、地图等 Key 只放在后端，不进仓库，也不打进 APK。

## 签名与包名

- 官方安装包的包名是 `xianhuang.mobile`，由官方证书签名；签名文件不在仓库里，也不提交。
- 自己构建请用自己的签名并改 `applicationId`：包名相同而签名不同的包，系统不允许覆盖安装官方版。

## 合版门禁（硬规则）

合进 `main` 的每一次改动都必须保持线上可用、App 与后端接口匹配；做不到就不合。

- 推 `main` 前必须跑通 `tools/ci/merge-gate.sh`（RN 的 tsc / lint / jest、core 单测、App 单测 + debug 打包、bundle 检查）。任一失败不合版，不许跳过测试或删测试来过门禁。GitHub 上的 `.github/workflows/ci.yml` 是同一套检查。
- App 用到新接口时，后端先部署再发 App。
- 新功能在后端默认关闭（开关），App 对后端没开的功能要能降级，不能崩溃或卡死。
