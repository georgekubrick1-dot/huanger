# 决策卡生命周期(0.6.17)

带 2 个及以上选项的 `ask_user` 就是一张决策卡。代码:`core/.../agent/DecisionCards.kt`(规则、账本、标记),
`AgentLoop`(接线),`UserExchange.supersedeInput`(不再干等),app `TaskRun.noteCard/voidOpenCards`、`DecisionCard.kt/DecidedCard.kt`(界面)。

## 状态

| 状态 | wire | 含义 | 界面 |
|---|---|---|---|
| 悬置 | `pending` | 已弹出,用户还没选 | 运行未结束时可点;运行已结束仍悬置按作废显示 |
| 生效 | `chosen` | 用户选了某个选项 | 已决定:显示所选 |
| 作废 | `voided` | 用户提了和选项都不一致的新需求/补条件,或运行结束时仍悬置 | 整卡变灰、不可点;提示行「已作废」,按钮保留原文案 |
| 被替换 | `superseded` | 用户对选项有疑问,原卡作废、新建一张;或新卡开出时旧卡仍悬置 | 整卡变灰、不可点;提示行「已更新」,按钮保留原文案 |

界面上决策卡只有三种样式(0.6.18,`DecidedAnswer.closedLabel`):可点(悬置且运行未结束)、已决定(`chosen`,或旧记录有回答)、作废(`voided`/`superseded`,以及运行已结束仍没作答的,含旧记录 state 为空、没有回答的卡)。不再有「没有作答 · 已结束」的中间态,已结束没作答的提示行写「已作废」。作废样式的按钮仍写原来的「提交决定」「暂停」等(`DecisionCardCopy.submitLabel`),不写「已作废」「已更新」。

状态只从 `pending` 走出去一次,之后不再变。每次变化发运行事件 `decision_card`(`id|state|choice`),app 写进 `Interaction.state` 持久化。

## 四条去向(DecisionRules.suggest)

| # | 用户接着说了什么 | 规则建议 | 模型要做的 |
|---|---|---|---|
| 1 | 和所有选项都不一致的新需求、补条件(「我要看大莲花到停车场的距离」) | `void` | 写 `<decision_card id action="void"/>`,马上办新需求 |
| 2 | 选了某个选项(点按钮、说原文、「第三个」) | `choose` | 按所选继续 |
| 3 | 对选项有疑问(「天源公馆是指哪里」「有什么区别」) | `update` | 先解释,再用 ask_user 开一张新卡(旧卡 superseded) |
| 4 | 聊别的、没理卡 | `keep` | 照常答;卡保持悬置,每 2 轮简短提醒一次(`REMIND_EVERY=2`) |

界面的分流判成「另一件事」的插话(`RunInbox.UserSteer.aside`,0.7.3.7 D1):第 1 条不适用(那句话不是给这张卡补条件),规则建议是 `keep`;选了选项、对选项有疑问照旧是 `choose`、`update`。

## 流程

1. 卡挂着时用户发新话 → 界面路由成补充 → `TaskRun.followLatest` 调 `AgentLoop.supersedeInput()`:提问立刻以 `input_superseded` 交回模型,不再等 10 分钟。
2. 新话进历史后,`noticePendingCard` 附上 `<pending_decision_card>`(id、问题、选项、时间、rule_hint、remind_this_turn)。
3. 模型回复里的 `<decision_card …/>` 生效并从可见文字中去掉;没写时按 rule_hint 兜底(`decision_card_fallback`)。
4. rule_hint 是 void/choose 而模型只回一句、没有工具调用 → 退回一次(`decision_card_act_nudge`),不许「只接一句话」。
5. 下一轮的 `prior_turns`(`Conversation.cards`)带上上一轮的卡:问题、选项、用户的回答或 `NOT answered`、去向;每轮最多 3 张,问题 ≤60 token,仍受整段 2500 token 上限约束。

## 暂停(0.7.1.2)

等你回答的卡(问用户、先问用户的确认、花钱确认)上原来的「稍后」改为「暂停」(`decision_later`,10 种语言)。
只给手机上发起、有人在场的任务(`PauseRule`:`RunOrigin.Ui`、非 `Unattended`、不是条件检查、此刻 `WaitingInput` /
`WaitingConfirmation`);定时、远程(渠道 / MCP)、子任务、无人值守不放这个按钮,卡已答或任务已结束也不显示。

- 点下去走 `TaskService.ACTION_PAUSE` → `TaskRun.pause()`:记 `pausePressed` 后走 `cancel()` 的同一条收尾,
  `center.onEnded` 放出并行名额,排着的任务马上开始;和按停止不同,同一对话排着的跟进也照常开始。
- 这一轮记成 `Turn.status = "paused"`(`Conversation.PAUSED`,结局「已暂停」),任务列表、吊顶、顶栏、胶囊都写「已暂停」,不写失败。
- 对话里留断点续跑卡(`ChatScreen.kt` 的断点继续卡 + `PausedCheckpoint`):停在第几步、等你回答的是哪一问,「从断点继续」走 `chat_resume_*`。
- 续跑:`ResumeCarry.pausedQuestion` 取出那一问,`AgentLoop` 附 `resume_paused_question`,模型须用 ask_user 重新问,
  不当成已答、不沿用旧回答;`ResumeCarry.requirements` 不带「允许这一次」之类一次性同意,花钱、先问的确认在新的一次运行里重新问
  (`ActionExecutor` 的同意本来就只在一次运行内有效)。用户原话和插话照常带上。
