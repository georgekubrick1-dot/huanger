# 晃儿源码维护

[English](CONTRIBUTING.md) | 简体中文

源码分支为 `main`。先确认工作区和基线，只提交本次改动，不加入本机签名、密钥、诊断导出或历史安装包。

## 修改与检查

1. 对照[架构](../docs/dev/architecture.md)找到实现入口。
2. 运行受影响模块的现有检查；逻辑或协议变更补上能验证行为的检查。
3. 改界面或设备操作时，记录实际界面／真机结果；自动测试与真机验收分开说明。
4. 审核差异后提交（提交信息见下文「提交信息」），提交合并请求。APK 发布另按[构建与发布](../docs/dev/build-and-release.md)执行。

```sh
./gradlew :core:test :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

## 提交信息

格式 `类型(范围): 中文说明`。完整规则、示例见[开发规范](../docs/dev/development.md#提交信息)；常驻规则见根目录 `AGENTS.md`。

```sh
```

## 知识、模型与文档

App、网站知识在 `core/src/main/resources/knowledge/`，通用技能在 `core/src/main/resources/skills/`。格式见[知识格式](../docs/dev/knowledge-format.md)和[技能脚本](../docs/dev/skill-scripts.md)。

### 模型配置细节

官方模型由账号网关提供；自带模型的主模型需支持工具调用，看图和轻量用途可分别配置。连接与模型选择应实际测试，参见[模型与登录](../docs/models.md)。第三方预设或登录代码存在，不表示对应账号已获得调用权限。

README 的 `generated` 段落通过 `./gradlew updateReadme` 更新。英文根 README 与 `docs/readme/` 内各译文一起维护：译文指纹是去掉生成段落后正文的 SHA-256 前 12 位，结构与本地图片须对应。保留文档一致性检查。

## 问题反馈

使用应用内反馈或[帮助与支持](https://xianhuang.fun/support.html)，提供版本／构建号、机型、安卓版本、复现步骤和实际结果。诊断与截图先遮掉凭据、账号和个人内容。

## 许可证

功能、界面和日常文档统一使用公司产品信息。必要的原始归属保存在 NOTICE，APK 包含同文副本；独立中继与第三方组件保留各自声明。调整声明后重新运行许可证检查，分发运行环境时附带对应源码。
