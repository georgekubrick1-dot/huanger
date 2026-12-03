# 定期整理(懂你)

0.6.17 起,记忆页多了「懂你」页签:晃儿在手机充电、空闲时每天整理一次记忆。实现在 `core/memory/MemoryDream.kt`(规则、校验、撤销)和 `app/.../memory/DreamRuntime.kt`(调度、点数),界面在 `MemoryScreen.kt` 的「懂你」段,开关在「设置 › 记忆」(`MemorySettingsScreen.kt`)。

## 开关

所有记忆相关的开关都在「设置 › 记忆」:使用记忆、自动记住我说过的事、记住做过的事、从做过的事里学、定期整理。侧栏「记忆」的三个页签(记忆、待确认、懂你)和技能页只看、改、删,不放开关。

「定期整理」默认开(`MemorySwitches.dream`)。关掉或关掉「使用记忆」时取消系统里的周期任务;再打开时重新排上。

## 时机

- 系统调度用 `JobScheduler`(仓库没有引入 WorkManager):`DreamJobService`,约束取自 `DreamSchedule.CONSTRAINTS`——充电、设备空闲、有网,周期 24 小时,重启后保留。
- 每天至多一次:跑之前查持久化的 last_run_day(本地日历日,`DreamSchedule.shouldRunAuto`),同一天再被拉起直接结束。
- 「懂你」页的「立即整理一次」不受每天一次的限制,同样扣点数、记录消耗。
- 模型用轻量模型位(`ModelRole.Light`,没有时退回主模型);请求头 `X-Huanger-Role: memory_dream`,后端走 `memory` 场景。

## 原料

只送摘要,不送屏幕、聊天全文和任务步骤(步骤里有查询词、输入内容):

- 近 30 天的任务摘要(`TaskMemory`):做了什么(目标,截短)、结果(截短)、用到的 App 包名和网站域名、几天前;最多 120 条。任务摘要只在账号开着云端同步、开着「记住做过的事」时才有(ADR 0025),没有就只用下面两样。
- 近 30 天的对话标题和几天前;最多 60 条。
- 已有记忆(生效的,最多 150 条):类别、内容、被用到的次数(`useCount`)、最后使用时间(`lastUsedAt`)、建立时间、是否置顶。次数在每个任务注入记忆块时按 `MemoryBlock.usedIds` 加一(`MemoryStore.markUsed`)。

送出前每段文字先过 `Redactor.text`(Key、令牌打码),再过 `SensitiveFilter` 和 `DreamGuard`:命中的整句换成「(已隐去)」。

## 产出

模型回一个 JSON(提示词 `prompts/roles/memory_dream.md`),本地 `DreamParser` 逐条校验:

- **合并**(最多 5 组):两条以上同类的已有记忆合成一句;合并后的条目计数相加、保留最早建立时间和置顶。
- **清理**(最多 5 条):很久没用(最后使用或建立在 60 天以前)或内容已过期的记忆。置顶的不清;模型说「很久没用」但代码按时间核对不符的也不清。

## 边界

- 提示词禁止推断健康、政治、宗教、感情和婚恋、性取向、财务困难、民族、犯罪记录。
- 输出端再过一道本地过滤(`DreamGuard`,关键词按类别)和 `SensitiveFilter`:画像、合并结果命中就丢,计入 `filtered`;画像类别不在白名单(habit、app、contact、place、schedule、preference)的也丢。
- 「懂你」页每次整理的记录里显示丢掉了几条无依据、几条敏感。

## 扣费

- 用闲晃官方模型时,整理前先刷新余额:余额不足 2 点(`DreamRuntime.MIN_POINTS`,后端开了扣点时)就跳过,不调模型,记一条「点数不够,跳过」,「懂你」页顶部提示。模型回 402 out_of_credits 同样按点数不够处理。
- 每次整理用一个新的会话号(`ModelSession.fresh()`);后端按现有链路记 model_usages 表(`scene = memory`、`role = memory_dream`、`sessionId`)并扣点,扣点流水是 `ref = memory_dream`。
- 整理完 App 按会话号调 `GET /v1/huanger/me/points?session=…` 取回这次实际扣的点数,写进整理记录(「本次用了 x 点」);取到之前显示「点数统计中…」。
- 运营后台「概览」有「按角色(24 小时)」表,能看到 memory_dream 角色的调用、用户、点数和成本。用自己的模型时不扣闲晃点数,记录里写明。
- 后端改动只有路由表和统计,没有新表和迁移(`model_usages.role` 早已存在)。

## 撤销

- 每次整理留一条 `DreamRecord`(加密存在 `files/memory/dream_log.bin`,最近 30 次):时间、触发方式、点数、每一项变更(`DreamChange`)。
- 合并、清理前把原记忆整条快照存进变更;撤销合并 = 去掉合并出的那条、按原编号放回原条目(内容、计数、时间都不变);撤销清理 = 放回原条目;撤销画像 = 把那条画像标为已替代。
- 可以撤销整次,也可以逐条撤销;撤过的不能再撤。「全部清除」记忆时整理记录一并清掉。

## 测试

`core/src/test/.../memory/MemoryDreamTest.kt`:调度约束和每天一次、原料不含原文和步骤、无依据画像被丢、敏感类别被过滤、合并和清理后能撤销、点数不足时跳过(不调模型)、网关 402 按点数不足处理。
