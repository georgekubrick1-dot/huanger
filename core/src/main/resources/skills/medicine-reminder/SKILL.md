---
name: medicine-reminder
display: 用药提醒
description: 按用法设重复提醒
level: scenario
area: home
tier: quick
terms: ["吃药", "用药", "提醒吃药", "按时吃药", "药快吃完", "服药", "每天吃药"]
uses: ["watch-later"]
confirm_points: ["用户没说的服药时间和次数"]
done_criteria: ["提醒已建好,时间和重复规则回读无误"]
---
## 步骤
1. 用 schedule_task 建提醒,reminder 写药名和剂量;用户要闹钟、或记忆里说过吃药要定闹钟才用 phone_set_alarm(重复的按星期);药名、剂量、时间按用户说的。
2. 用户说了每天、每周几、以后都要吃,才用 repeatAt/repeatTimes 建重复的;只说了某一天(「明天早上8点和晚上9点」)就按 at 建这一天的一次性提醒,几个时刻各建一条,不自己改成每天。
3. 建好后回答说「已经帮你建好，X 点提醒你」,写明是只这一次还是每天;不要说成「核对过了」「仍在生效」。

## 确认点(停下来问用户)
- 用户没说的服药时间和次数

## 完成标准(停下前逐条核对)
- 提醒已建好,时间和重复规则回读无误

## 用到的通用能力
watch-later(已随本技能加载)。
