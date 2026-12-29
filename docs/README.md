# 晃儿使用文档

适用于源码基线 0.3.8（63）。手机端应用显示为「闲晃」。[English](README.en.md)

## 上手顺序

1. 安装认可的 APK，登录闲晃账号；官方模型和自带模型的区别见[模型与登录](models.md)。
2. 需要操作 App 时完成[手机操作设置](setup-guide.md)。只聊天、浏览网页和处理文件可跳过手机助手。
3. 了解[付款保护](modes.md)，先执行可撤回的简单任务，检查实际结果。

## 使用与排障

| 文档 | 内容 |
| --- | --- |
| [功能说明](features.md) | 手机、网页、文件、记忆、计划任务和接管 |
| [常见问题](faq.md) | 兼容性、权限、账号和任务失败的处理 |
| [数据与隐私](disclaimer.md) | 模型请求、记忆／技能同步、本机记录与第三方组件 |
| [USB 安装](install-with-agent.md) | 电脑辅助安装，保留已有数据 |

## 电脑连接

先看[连接方式](computer.md)，再选择 [CLI / Skill 安装](computer-install.md)、[命令参考](cli.md)或 [MCP](mcp.md)。给电脑 Agent 的简版步骤见[快速开始](agent-quickstart.md)。只需一种入口时无需同时配置全部方式。

## 工程维护

| 目录/文件 | 内容 |
| --- | --- |
| [dev/](dev/README.md) | 工程文档：架构、构建与发布、[开发规范](dev/development.md)（分支、提交信息、提交前检查）、专题 |
| [decisions/](decisions/README.md) | 技术决策记录（ADR） |
| 根目录 `AGENTS.md` | 人和 AI 编码助手的常驻规则 |

问题通过应用内反馈或[帮助与支持](https://xianhuang.fun/support.html)提交。

## 文档规则

与后端仓库 的文档规则一致：

- **每个事实只有一个归属文档**，其他地方只链接，不复制。常驻规则在 `AGENTS.md`，流程细节在 `docs/dev/`，取舍原因在 `docs/decisions/`。
- **用户文档**在 `docs/` 根下，中英文成对维护（`x.md` / `x.en.md`）；**工程文档**在 `docs/dev/`，以中文为主。
- **改了行为就在同一个提交里改文档**；文档描述当前代码，计划和未验证的事项写进[验证边界与待办](dev/roadmap.md)，不写成既成事实。
- **ADR 只增不改**：决定变了就新写一篇，旧篇标「已废弃，见 NNNN」。
- 文档里反引号包着的路径、类名、工具名必须真实存在，不写死会变的个数（由 `DocsConsistencyTest` 检查）。
