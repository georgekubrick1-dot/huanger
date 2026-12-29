# 开发规范

日常开发中的分支、提交信息与检查约定。环境、构建、签名和发布见[构建与发布](build-and-release.md)；常驻规则见仓库根目录 `AGENTS.md`。

## 分支与合并

- 只有 `main` 一个长期分支，是公司交付分支。
- 当前直接在本地 `main` 上开发，每个逻辑改动整理成一个提交后推送 `main`；需要评审或较大的改动，从 `main` 拉短期分支 `feat/<主题>`、`fix/<主题>`，合回时压成一个提交。
- 发布在 `main` 上打标签 `xh-v<版本名>`（如 `xh-v0.5.3`），发版流程见[构建与发布](build-and-release.md#生产发布)。
- 不合并上游 Mika 的提交历史；需要上游改动时逐个移植成本仓库的提交。

## 提交信息

格式：

```
类型(范围): 中文说明

正文（可选）：为什么改、改了什么、影响
```

- **类型**：`feat` 新功能，`fix` 修复，`refactor` 重构，`perf` 性能，`test` 测试，`docs` 文档，`chore` 杂项，`ci` 流水线，`build` 构建与依赖，`revert` 回滚。
- **范围**：可省略，用小写模块名，如 `app`、`core`、`account`、`voice`、`gateway`、`release`、`knowledge`。不兼容的协议变更在冒号前加 `!`，如 `feat(account)!: …`。
- **说明**：中文，写清做了什么，结尾不加英文句号。第一行不超过 100 个字符。
- **正文**：与第一行空一行，每行不超过 100 个字符。
- 版本发布提交也按此格式，例如 `chore(release): 0.5.4 (71) 登录改走后端仓库接口`。

示例：

```
feat(account): 登录改走后端仓库接口 /v1/huanger/auth
fix(voice): 边说边出字断网后退回整段上传
docs(gateway): MIGRATED 补全下载域名
```


## 提交前检查

按改动选最小检查，命令与持续集成一致：

```sh
./gradlew :core:test :app:testDebugUnitTest
./gradlew :core:cliTest -PhuangerPython=python3
./gradlew :core:relayTest
./gradlew :app:assembleDebug
(cd rn && pnpm typecheck && pnpm lint && pnpm test)   # 改了 rn/ 时
```

- 改了逻辑或协议，补上能验证行为的测试。
- 改界面或设备操作，记录真机结果，与自动测试分开说明。
- 只提交本次改动；不提交签名、密钥、诊断导出和安装包。

## 文档与决策

- 改了行为，同一个提交里改受影响的文档。文档放在哪、怎么写见[文档目录](../README.md#文档规则)。
- 有取舍的技术决定写 ADR，见[技术决策记录](../decisions/README.md)。
