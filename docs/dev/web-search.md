# 联网搜索（web_search）

查资料先搜、再读原文，不再一上来打开百度、必应的搜索页。

## 链路

- 工具：`web_search`（`core/general/WebSearch.kt`，说明在 `prompts/tools/web_search.md`）。参数 `query`（必填，≤200 字）、`recency`（day / week / month / year）、`site`（主机名，传网址时取主机、去掉 www）、`count`（1–10，默认 8）。只读、可并行、不动屏幕，在通用组里一直提供（不收进 `load_tools`）。
- 结果：每条 `n`、`title`、`url`、`site`、`published`、`snippet`；摘要是别人写的，用 `Untrusted` 包起来，整批记成一条不可信的读到的东西（来源 `search`）。没结果时给一句换关键词的提示。
- App：`HuangerWebSearch`（`app/search/HuangerWebSearch.kt`）调后端 `POST /v1/huanger/search`，带账号令牌；App 不直连搜索服务。错误按网关格式取 `error.code`。
- 后端（`后端仓库` 的 docs/huanger-search.md）：代查阿里云 IQS，按次扣积分、每账号每天有上限，运行时设置 `search.enabled` 代码默认关；正式服、测试服都已在 2026-11-10 打开（runtime_settings 里有行）。

## 什么时候提供

`TaskRun` 在 `HuangerAccount.webSearchOn()` 为真时给 `ToolConfig.search`：登录了、上次取到的 `/me/limits` 里 `webSearch` 为 true（`GuardLimits.webSearch`）。旧后端、开关关着、没登录时没有这个工具，提示词和技能照旧让模型打开搜索页，行为和以前一样。

`/me/limits` 在启动、登录后取一次（`HuangerApp`），抽屉和账号页也会取；开任务时这台手机还没存过限额（`HuangerAccount.limitsUnknown()`，新装或刚登录）就先补取一次，最多等 2 秒（`TaskRun.LIMITS_WAIT_MS`）。以前只有抽屉、账号页取，新装后没打开过抽屉时 `webSearch` 按默认 false，纯聊天里就没有这个工具（0.6.17）。

## 讨论判定不拦搜索

意图判断（`IntentGate` / 目标说明）判成讨论时，主模型提议的工具会被换成一轮不给工具的直接回答；`web_search`、`web_read_page` 在 `DISCUSSION_LOOKUP_VERBS` 里，不被拦（0.6.17：「iPhone 有折叠屏吗」判成讨论，搜索被拦，模型凭旧知识说没有）。`intent_gate.md`、`task_spec.md` 也写明：核实可能已变的事实、「搜一下 / 查一下」算 read。

## 失败

- search_disabled、search_daily_limit、out_of_credits：不可重试，结果让模型改用 `web_navigate` 打开搜索页（积分用完时还要告诉用户）。
- 其他（search_failed、网络错误）：可以再试一次，或打开搜索页。
- 每种失败的说明都带一句：另想办法也查不了时，如实告诉用户搜不了、没核实，不凭记忆下结论。没搜到结果时提示「没结果不等于不存在」。

## 提示词

系统提示词里有一行（`capabilities/groups.md`，带 needs 标记，只在提供 web_search 时出现）：查资料先搜、再读链接；可能已变的事实（新产品、发布、价格、人物、近期事件、日期）或「搜一下 / 查一下」先搜再答，查不到可靠信息就照说。准则（`system/principles.md`，不论有没有搜索）：不凭记忆否认某产品、发布或事件存在。工具说明写全：没确证前不说「没有 / 不存在 / 还没发布」。回归测试 `AgentLoopFactSearchTest`。系统提示词贴着 16000 字的上限，为此精简了 `capabilities/web.md` 两处措辞；细节放在工具说明和技能里：`info-research` 起步先 `web_search` 再 `web_read_page` 读原文；`web-guide` 找页面先搜。改动后用 `-PupdateSnapshots` 更新提示词金样。
