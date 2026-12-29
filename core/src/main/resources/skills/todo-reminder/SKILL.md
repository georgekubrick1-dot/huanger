---
name: todo-reminder
display: 提醒和待办
description: 提醒我、到点提醒、待办和日程;以后的约定在闲晃日程页记一条并带提醒;几十分钟内的即时提醒和叫醒定闹钟
level: scenario
area: schedule
tier: quick
terms: ["提醒我", "叫我", "到点提醒", "记得提醒", "别让我忘", "待办", "日程", "闹钟", "定个", "倒计时", "记个日程", "纪念日"]
uses: ["watch-later", "edit-delete"]
confirm_points: ["新提醒只说了日子或时段(明天、下午、每天)没说几点:先自己定一个合理时间,再用选项请用户确认"]
done_criteria: ["提醒/日程/待办已建好,回读时间无误", "删、改的那一条读回已变"]
---
## 步骤
1. 一件事只建一条:「提醒我交物业费」「明天开会」用 plan_add 记到日程页(kind=TASK,at 带时区),同一次调用带上提醒,不再另调 schedule_task。要准备的事(会议、出行、预约)提前 5–30 分钟提醒(会议一般 15 分钟,remindBeforeMinutes);即时提醒(「50 分钟后提醒我拿衣服」「半小时后提醒我关火」「X点叫醒我」,要准点、人可能不在手机边)定一个一次性闹钟(phone_set_alarm,label 写要做的事),不另记日程;闹钟设不上、或用户说「记到日程」「通知我就行」才用 plan_add 到点提醒(remindBeforeMinutes=0)。记忆里用户说过「提醒……要定闹钟」的,照偏好定闹钟,日程那条不再带闲晃提醒(remindAt=null),不响两次。用户明说不用提醒才不带。用户说了每天、每周几的重复提醒、或到点要办的事(查天气、查航班)才用 schedule_task:reminder 写要提醒的话,goal 写简述,repeatAt/repeatTimes 只在说了重复时用。不去时钟 App 一格格点。
2. 「帮我记一下」「记个日程」「X点要开会」这类要记下的日程,用 plan_add 记到闲晃的日程页(kind=TASK,at 写开始时间,带时区,默认带提醒,见第 1 步):不用无障碍,也不用手机助手。用户说「闹钟」「设个闹钟」、即时提醒或记忆里有闹钟偏好时用 phone_set_alarm;倒计时用 phone_set_timer;用户明确说要写进手机日历、系统日历的才用 phone_add_calendar_event(三条及以上用 phone_calendar_bulk_insert),它接不上手机时改用 plan_add 记到日程页并说明。都是一次调用就建好,不打开时钟、日历 App 一格格点;用户说「手机自带的时钟/日历」也一样,建出来就在那里。
3. phone_add_calendar_event 打开的是填好的新日程页:提前提醒这类没填上的项在这一页补上,再点保存。保存后的页面看到这条日程才算存好;新建页只是关掉了,就说「点了保存但没看到这条」,或开一次日历核对。批量写入失败(calendar_bulk_unsupported、没权限、没有可写日历、日历不可用)不重试批量,也不去日历界面一格格点,改用 phone_add_calendar_event 一条一条加;没权限时也可请用户在系统设置里给闲晃日历权限。calendar_write_unconfirmed:先在日历里查有没有重复,再决定补哪几条。
4. 新提醒只说了日子或时段(「明天下午」「每天」)没说几点时,先自己挑一个合理的时间(避开深夜、午休,考虑办事地方的营业时间,如物业白天上班),再用 ask_user 给几个选项(推荐的放第一个)请用户确认,不开放式问几点、也不先建;用户说「你定」「几点都行」就按推荐的建,并在回答里写明定在几点、要改可以说。
5. 建好后回读一次;回答说「已经帮你记到日程，X 点提醒你」,不说「核对过了」「仍在生效」。只有 plan_add 报 duplicate 或 schedule_task 报 duplicate_schedule 时才说已存在。

## 查
- list 只查了当前对话(agenda.empty_current_conversation)时,不说整个账号都没有,用 scope=all 查整个日程页;没有新要求不新建替代的一条。
- 用户这次只要记一条日程(结果 reason=agenda_record_only):用 plan_add 记下,不建定时任务、不承诺到点通知。
- 回答以当前状态为准:日程页上已没有的一条(用户可能自己删了),不说「还在」、不提议去删。
- 「我明天有什么安排」「提醒都有哪些」:plan_add op=list_all 一次读全(日程、提醒、手机日历),按它回答;手机时钟里的闹钟要另用 phone_show_alarms 打开列表读。

## 改
- 闲晃日程里的一条:plan_add op=update 带 id,改 at、remindAt、标题;改完看结果里的新时间再回答。不要新加一条再留着旧的。
- 重复提醒(schedule_task 建的):schedule_task op=edit 或 reschedule 带 triggerId。
- 手机日历里已有的日程:在日历 App 里点开那一条进编辑页改、保存,回到日历读到新时间才算改好(做法见 edit-delete)。
- 改成闹钟:见 alarm-clock 第 5 步,闹钟设好后用 plan_add op=delete 删掉这一条。

## 删
- 闲晃日程:plan_add op=delete 带 id(几条一起删用 ids);重复提醒:schedule_task op=delete 带 triggerId。先 list 找准是哪一条,同名不止一条时问用户。
- 手机日历里的日程:在日历 App 里点开那一条,找「删除」(编辑页底部或「更多」里),过确认,回到日历核对(做法见 edit-delete)。
- 删完看结果或读屏确认已不在,再回答删的是哪一条。

## 容易出错的地方
- 有路书也先用上面的工具;只有工具在这台手机上失败(not_supported、没权限、没有默认时钟或日历)才改走 App 界面,并在回答里说明原因。

## 确认点(停下来问用户)
- 新提醒只说了日子或时段(明天、下午、每天)没说几点:先自己定一个合理时间,再用选项请用户确认

## 完成标准(停下前逐条核对)
- 提醒/日程/待办已建好,回读时间无误
- 删、改的那一条读回已变

## 用到的通用能力
watch-later、edit-delete(已随本技能加载)。
