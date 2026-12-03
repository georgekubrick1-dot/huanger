# 胶囊展开收起的帧停兜底

> 悬浮胶囊的卡片展开、收起都有超时：浮层收不到下一帧时直接就位并补上回调，卡片不会卡在半开，窗口状态不会卡在 opening / closing。

## 行为

- 展开：卡片从胶囊那边长出来；动画走完调「已展开」。浮层拿不到后续帧时超时后把值归位并补调回调。
- 收起：缩回、淡掉，做完调「已收起」，再换内容、收窗口。帧停时同样超时收尾。
- 等待时长跟随系统动画速度；极大的慢动作倍率最多按十倍算。
- 系统关了动画（减少动态效果）时直接到位，收起时马上回调。

## 复现步骤

1. 打开悬浮胶囊，任务进行中反复点开、收起卡片；同时切到别的全屏 App 或锁屏（浮层停帧）。
2. 期望：卡片要么完全展开要么完全收起，点胶囊总有反应；回归时卡片停在缩小一半的透明状态，胶囊点不动。

## 边界条件

- 超时 = 动画时长 × 系统动画倍率（≤10）+ 宽限（`OPEN_GRACE_MS` / `CLOSE_GRACE_MS`）。
- 只动图层（缩放、透明度），不改布局，不逐帧改窗口大小。
- 刚出来那一帧最慢，先等它画完再起步（`SETTLE_FRAMES`）。
- 不在这里管胶囊卡片里的内容排版。

## 对应测试

- `app/src/test/java/ai/xianhuang/agent/capsule/OverlayMotionTest.kt#missingFramesCannotKeepTheOverlayOpeningForever` — 展开帧停有超时（#621）。
- `app/src/test/java/ai/xianhuang/agent/capsule/OverlayMotionTest.kt#missingFramesCannotKeepTheOverlayClosingForever` — 收起帧停有超时。
- `app/src/test/java/ai/xianhuang/agent/capsule/OverlayMotionTest.kt#normalAnimationFinishesBeforeOpenTimeout` — 正常动画不被超时截断。
- `app/src/test/java/ai/xianhuang/agent/capsule/OverlayMotionTest.kt#normalAnimationFinishesBeforeClose` — 同上，收起。
- `app/src/test/java/ai/xianhuang/agent/capsule/OverlayMotionTest.kt#openSystemSlowMotionGetsEnoughTimeToFinish` — 慢动作倍率给够时间。
- `app/src/test/java/ai/xianhuang/agent/capsule/OverlayMotionTest.kt#reducedMotionSkipsTheOpenAnimation` — 关动画直接到位。
- 只能真机验：超时后「值归位 + 补回调」由 Compose 调用处完成，单测只覆盖 `runOverlayOpen` / `runOverlayClose` 的计时。待补：一个 Compose UI 测试，模拟停帧后断言卡片缩放回到 1 且回调被调用。

## 相关提交与 issue

- `bc819e98c` 胶囊卡片展开、收起都设帧停超时，浮层收不到帧时就位并补回调（上游 #621；原问题 #323）。

## 改动前必读

- 改 `app/capsule/CapsuleCardContent.kt` 里的动效、`runOverlayOpen` / `runOverlayClose`、胶囊窗口状态机之前读这份。
- 知会：悬浮胶囊负责人。
