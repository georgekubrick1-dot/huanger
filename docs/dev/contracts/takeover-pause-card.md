# 接管暂停卡跟着谁走

> 「你在操作，晃儿已暂停」这张卡只跟着「此刻是不是你在操作」走：开着时「继续」= 交回、「取消任务」随时能点；交回后收成一行，杀进程重开也一样。

## 行为

- 用户在小窗接管、多屏某块屏接管、或在借出的网页上亲手操作时，对话里出这张卡；卡上「继续」就是交回，「取消任务」任何时候都可点。
- 接管中晃儿正好问了一句（决策卡）时，暂停卡不变成灰掉的死卡，两张卡各管各的。
- 交回后卡收成一行「你已交回，晃儿继续」，按交回的时刻排进对话流；同一轮里每接管一次各留一行。
- 任务结束 / 取消时卡还开着，不写这行，直接不画。
- 卡的结局按任务记在 `CardLedger`，杀进程、转屏、换深色都按记下的画。

## 复现步骤

1. 发一个操作 App 的任务，在小窗点「我来处理」接管。
2. 接管期间让任务弹一张决策卡（或在多屏比价里接管一块屏）。
3. 点卡上「继续」，再杀进程重开对话。
4. 期望：交回成功，对话里在交回时刻有一行「你已交回，晃儿继续」；回归时卡变成灰的死卡，或「已交回」一直挂在最底下。

## 边界条件

- 录制路书时是「你在示范」，有自己的「录完了」，不出这张卡。
- 交回后 `TakeoverPause.REGRAB_MS` 内又成了「你在操作」认作同一次接管（状态抖动），不多出一行。
- 卡片只管显示，能不能动屏由 `TaskGate` 管（见 [任务被挪到主屏的暂停与挪回](task-moved-to-main.md)）。
- 0.6.16 留下的死卡打开时转成一行，不再显示按钮。

## 对应测试

- `app/src/test/java/ai/xianhuang/agent/ui/TakeoverPauseTest.kt#handingBackFoldsTheCardIntoOneLine` — 交回收成一行。
- `app/src/test/java/ai/xianhuang/agent/ui/TakeoverPauseTest.kt#aQuestionDuringTakeoverDoesNotKillThePauseCard` — 接管中问一句不变死卡。
- `app/src/test/java/ai/xianhuang/agent/ui/TakeoverPauseTest.kt#continueOnTheCardIsHandingBackWhileTakingOver` — 「继续」= 交回。
- `app/src/test/java/ai/xianhuang/agent/ui/TakeoverPauseTest.kt#cancellingTheTaskDropsTheCard` — 取消时不画。
- `app/src/test/java/ai/xianhuang/agent/ui/TakeoverPauseTest.kt#reopeningAfterTheProcessWasKilled` — 杀进程重开。
- `app/src/test/java/ai/xianhuang/agent/ui/TakeoverPauseTest.kt#eachTakeoverInOneTurnLeavesItsOwnLineAtItsOwnTime` — 每次接管各一行、按时刻排。
- `app/src/test/java/ai/xianhuang/agent/ui/TakeoverPauseTest.kt#aFlickerRightAfterHandingBackIsTheSameTakeover` — 抖动不多一行。

## 相关提交与 issue

- `816e6a9ee` 交回后收成一行、继续 = 交回、和决策卡并存不再变死卡（0.6.16.2 用户反馈）。
- `4ba395717` 多屏时暂停卡的继续交回正在接管的那块屏。
- `d4c200db8` 「你已交回」按交回时刻排进对话流（0.6.18.1）。

## 改动前必读

- 改 `app/ui/TakeoverPause.kt`、`app/ui/CardLedger.kt`、对话页里画暂停卡和 bodyRows 的代码之前读这份。
- 知会：对话页负责人。
