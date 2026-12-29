<!-- translated-from: README.md @ 66195562e3ec -->

# 晃儿（Huanger）

闲晃的 Android 智能助理，由爱连客智能科技（上海）有限公司运营。手机端应用名称为 **闲晃**，包名为 `xianhuang.mobile`（0.5.0 之前为 `ai.xianhuang.agent`；代码命名空间仍是 `ai.xianhuang.agent`）。

源码基线：**0.7.3.21 · versionCode 181**。

[English](../../README.md) · [繁體中文](README.zh-Hant.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md)

## 产品说明

晃儿把用户请求转成手机 App、内置浏览器和本机文件工作区里的操作，支持报告进度、询问、插话和人工接管。后台手机操作受系统权限、安卓版本和目标 App 限制；部分任务仍需要主屏操作或用户输入。

## 开始使用

1. 从[官方版本清单](https://xianhuang.fun/huanger)获取认可的安装包，或自行构建本仓库。
2. 登录闲晃账号。官方模型通过公司网关提供，是否可用及额度以账号实际返回为准；自带模型单独配置。
3. 需要操作手机 App 时，按[手机操作设置指南](../setup-guide.md)授权。0.3.8 对小米／红米建议先开无障碍再配对，并补充 USB 调试安全设置、自启动和电池限制说明。
4. 先用简单、可撤回的任务验证结果。只聊天、浏览网页和处理文件时，可跳过手机助手设置。

安装要求安卓 10+；安全副屏操作最低安卓 11（外部已激活本机 TCP），内置无线配对仍需安卓 12+；优先安卓 14+。自带 Linux 环境要求 arm64-v8a。TCP 不加密，连接风险与限制见[设置指南](../setup-guide.md#两条连接路径)；版本满足不等于所有机型和 App 已验证。

## 内置能力

- 手机操作：无障碍、文字识别、虚拟显示、手机助手与人工接管。
- 网页操作：读取页面、交互、标签页、上传与下载。
- 任务管理：历史对话、运行中插话、计划任务、进度与结果。
- 文件处理：在支持的设备上使用自带 Linux 工作区、Python 和 Node.js。

以下知识清单从当前源码生成。开源版只带通用做法（技能），不带具体 App 和网站的操作知识；要加自己的，放到 `core/src/main/resources/knowledge/` 下。

<!-- generated:knowledge:start -->
<!-- 这一段由 ./gradlew updateReadme 生成，不要手改 -->
| 类别 | 内置 |
|---|---|
| **App** |  |
| **网站** |  |
| **通用做法**（技能） | 账号安全检查、退换货售后、闹钟和计时、回答细则、App 安装清理、代值守自动回复、生活缴费、蓝领岗位电话初筛、租车、评论回复管理、多选项对比、改闲晃自己的设置、支付前确认、把内容整理成文字、信用卡还款提醒、跨 App 搬运信息、处理 PDF 文档、拟稿与发送、删除或修改已有条目、查清一件事、机票改期/退票、机票查询与购买、外卖催单退款、填表、群消息汇总、运动健康数据、酒店改期/取消、找房租房、发票申请、把列表看全、邮件处理、行情查询、用药提醒、约人与日程、障碍处理、持续跟进、查订单和物流、定期汇总、手机操作细则、电话确认候选人情况、系统设置、政策办事指南、用户偏好、价格计算、读详情页、发红包转账、回消息、定时任务、站内搜索与筛选、电影演出购票、写技能、办事细则、个税查询、景点门票与预约、提醒和待办、火车票改签/退票、转文字与摘要、公交地铁路线、下单后核对、到点再查、天气与穿衣、网页操作细则 |
<!-- generated:knowledge:end -->

## 模型接入

官方模型走闲晃网关。开启自带模型后，可使用下列服务商预设。预设只表示代码支持相应配置，不代表第三方账号、授权入口或服务当前一定可用。

<!-- generated:providers:start -->
<!-- 这一段由 ./gradlew updateReadme 生成，不要手改 -->
内置 DeepSeek、通义千问、阿里云百炼 Token Plan、Kimi、智谱、智谱 Coding Plan、硅基流动、火山方舟、火山方舟 Coding Plan、火山方舟 Agent Plan、MiniMax、阶跃星辰、腾讯混元、百度千帆、OpenRouter、OpenCode Go、Anthropic、Gemini、OpenAI、xAI、Mistral、Groq、Ollama、LM Studio 等服务商预设；其他服务商选「自定义」，OpenAI 兼容、Anthropic、Gemini、OpenAI Responses 接口都能接。
<!-- generated:providers:end -->

具体设置见[模型与登录](../models.md)，数据流向见[数据与隐私说明](../disclaimer.md)。记忆和已收下的个人技能可经公司服务同步；对话历史保留在手机端，本版包含服务端能力。

## 构建与验证

使用 JDK 17、Android SDK Platform 36 和仓库自带的 Gradle Wrapper。在 `local.properties` 设置 `sdk.dir`，或配置 ANDROID_HOME。

```sh
./gradlew :app:assembleDebug
./gradlew :core:test :app:testDebugUnitTest
./gradlew updateReadme
```

CLI 检查另需 Python 3.10+，执行 `./gradlew :core:cliTest`。正式签名通过本机 `signing/keystore-mobile.properties` 提供，不进入 Git；`perf` 使用调试签名，仅用于性能检查。详见[构建与发布](../dev/build-and-release.md)。Linux 运行环境的压缩包不在仓库里：构建时从 `gradle.properties` 的 `huangerRuntimeUrl` 下载并核对 SHA-256，见 [tools/sandbox](../../tools/sandbox/README.md)。

用这份源码自己构建的包不是官方安装包。后端根地址默认是占位地址（`https://api.example.com`），登录、官方模型、同步和会员在接上自己的后端之前都不可用；后端不在本仓库里，接口只能从客户端代码里看。第三方 SDK 的凭据同样不带：微信、支付宝和即时通讯的标识由后端下发，本机号码一键登录已换成空实现，地图 Key 从 `local.properties` 读取。加群二维码、活动攻略截图和几张照片换成了占位图。

```sh
./gradlew :app:assembleDebug -PhuangerApi=https://你的后端
# 可选，写在 local.properties：AMAP_ANDROID_KEY=<你的高德 Key>
```

构建和单元测试通过后，仍需在专用测试设备检查安装、权限和受影响界面，再决定是否发布。

## 仓库结构

| 路径 | 用途 |
| --- | --- |
| `app/` | Android 界面、权限、账号、同步与设备能力 |
| `core/` | 主循环、模型、工具、知识、技能与平台无关测试 |
| `tools/huanger/` | 电脑 CLI 与 Skill |
| `tools/relay/` | 可选的自托管远程访问中继 |
| `tools/sandbox/` | 原生程序、运行环境及对应源码构建方案 |
| `docs/`、`licenses/` | 文档和许可证声明 |

## 文档与维护

- [使用文档](../README.md)：设置、账号／模型、功能和排障。
- [工程文档](../dev/README.md)：架构、构建、发布与验证。
- [代码维护流程](../../.github/CONTRIBUTING.zh-CN.md)：改动与检查要求。
- [帮助与支持](https://xianhuang.fun/support.html)：提供应用版本、机型与复现步骤，附件先清理密钥和个人信息。

官方安装包由公司从这份源码的上游构建并签名，带有本仓库里换成占位的服务配置和图片；后端服务不在本仓库里。

## 许可证

见 [LICENSE](../../LICENSE)、[NOTICE](../../NOTICE) 与[第三方声明](../../licenses/THIRD_PARTY_NOTICES.md)。必要的来源归属保留在声明文件中，并随安装包作为应用资源提供。第三方组件沿用各自许可；运行环境的对应源码构建方法见 [tools/sandbox](../../tools/sandbox/README.md)。「闲晃」「晃儿」的名称、标志、吉祥物等品牌素材不随 Apache-2.0 授权，见[商标与品牌素材说明](../../TRADEMARKS.md)。
