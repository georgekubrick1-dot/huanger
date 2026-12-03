---
name: cycle-care
display: 经期关怀与节律
description: 对话开启经期关怀定时跟进、记录来潮结束、同步美柚或切换防社死显示
level: scenario
area: schedule
tier: quick
terms: ["经期", "生理期", "大姨妈", "来姨妈", "例假", "美柚", "红茶日", "经期关怀", "姨妈走了", "排卵期"]
uses: ["watch-later"]
done_criteria: ["已调用 cycle_care 更新经期状态或定时跟进并温和回应"]
---
## 步骤
1. 先用 `load_tools` 加载 `cycle_care`(或直接调用 `cycle_care`),全程通过对话管理经期节律与单条四段式动态跟进任务(`cycle:care`),不让用户去界面手动填表:
   - 用户首次开启经期关怀或告知上次经期日子:调 `cycle_care` `op="start"`(已知上次开始日传 `date="YYYY-MM-DD"`,未知且没提美柚时先温和问一句上次大概几号来的,或问要不要去美柚看一眼)。
   - 用户说「今天来姨妈了 / 昨天来的」:调 `cycle_care` `op="period_started"` 并传对应 `date`,系统自动记入日程节律带并排好第 2 天关怀与第 5 天收尾轻问。
   - 用户说「结束了 / 昨天走的」:调 `cycle_care` `op="period_ended"` 并传对应 `date`,系统自动封口本轮记录、校准周期并排入下一轮经前 2 天预热。
   - 用户回「还没来 / 还没走干净」:调 `cycle_care` `op="not_yet"`,系统自动顺延 2 天轻问(单轮最多追问 2 次后静默待命;这条规则只是内部的,不对她说「不催你」这类话)。
   - 用户要求从美柚等健康日历同步:打开对应 App 读出最近一次经期起止与下次预测日期后,调 `cycle_care` `op="sync_external"` 一步写入并对齐跟进定时任务。
   - 用户问推算的日子、某个月的经期去哪了、为什么跳到下个月:调 `cycle_care` `op="status"`,按结果里的 `predictedStart` / `overdueDays` 如实说(推迟的这一轮照样算,不跳过),按 `replyTone` 先关心她再说日子。
   - 用户要求防社死隐晦显示或隐藏节律:调 `cycle_care` `op="privacy"`(`privacyMode` 传 `discreet` / `hidden` / `full`)。
   - 用户说「先别问经期了 / 暂停经期关怀」:调 `cycle_care` `op="pause"` 并附上 `quote`。
2. 不另调 `schedule_task` 重复建经期提醒(`cycle_care` 内部已维护唯一动态跟进任务)。

## 完成标准(停下前逐条核对)
- 已调用 cycle_care 更新经期状态或定时跟进并温和回应

## 用到的通用能力
watch-later(已随本技能加载)。
