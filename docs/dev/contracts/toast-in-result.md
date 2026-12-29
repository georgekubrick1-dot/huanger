# App 的提示条（Toast）写进动作结果

> 点了之后页面不动、App 只弹一条提示条回话时，晃儿要看得到那句话，不能当成没点上反复点。

## 行为

- 手机上每次工具结果收尾时，把当前 App 弹过、还没给模型看过的 Toast 原文放进结果的 `toast`（数组，按先后）；同一条只给一次。
- 动作之后弹了 Toast 而界面没变：`effect.kind` 是 `small_change`，不是 `no_effect`（App 已经回话，不是没点上）。
- Toast 来得比结果晚（等网络返回）时，随下一次结果给；动作之前就弹了的不算下一个动作引出来的，下一个动作没效果照旧是 `no_effect`。

## 复现步骤

2. 点「航班查询」。
3. 期望：结果带 `toast`「很抱歉，没有为您找到符合条件的航班」。回归时：结果里只有元素增减（机场大屏在轮播），看不出 App 说了什么，模型会反复点到步数用完。航班号留空时点「航班查询」同理，提示条是「请输入航班号」。

## 边界条件

- Toast 不在任何窗口的控件树里，几秒后画面上也没了，事后读屏、截图都补不回来；只能靠弹出那一刻的无障碍事件（`ToastLog`）：系统 Toast 是 `TYPE_NOTIFICATION_STATE_CHANGED`、类名是 Toast，通知栏的通知不算；App 自己画的是 `TYPE_WINDOW_STATE_CHANGED`、类名是裸控件（`android.widget.LinearLayout` 一类）、窗口又不在窗口列表里，页面、对话框、弹出菜单不算。
- 事件不带可靠的屏号，按包名取：只给任务屏上那个 App 弹的；用户不许晃儿碰的 App 不记也不给。
- 只在内存里留最近一分钟、最多十几条，不落盘；进了结果的随运行记录走。
- 回放的一步没有模型看结果，不取走，留给下一次有模型看的结果。
- App 用自定义控件类当提示条的根、或画在页面自己的窗口里的，认不出来，照旧靠读屏。
- 只转述原文，不按文字内容做判断；「到上限了」一类另见 `LimitNotice`（只看控件树）。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/tool/ToolDispatcherEffectTest.kt#toastAfterTheActionIsReportedAndIsNotNoEffect` — 写进结果、不算没效果、只给一次。
- `core/src/test/kotlin/ai/xianhuang/agent/core/tool/ToolDispatcherEffectTest.kt#lateToastComesWithTheNextResultAndDoesNotCountForTheNextAction` — 晚到的随下一次结果给，不算下一个动作的效果。
- `core/src/test/kotlin/ai/xianhuang/agent/core/uistate/AppAccessScreenPortTest.kt#everyPortMemberExceptPassThroughIsChecked` — 取 Toast 照样先核对 App 访问名单。
- `app/src/test/java/ai/xianhuang/agent/cap/phone/a11y/ToastLogTest.kt#onlyToastsAfterTheMarkFromThatApp` — 按包名、按序号取。
- `app/src/test/java/ai/xianhuang/agent/cap/phone/a11y/ToastLogTest.kt#notificationsAreNotToasts` — 通知不算 Toast。
- `app/src/test/java/ai/xianhuang/agent/cap/phone/a11y/ToastLogTest.kt#drawnToastsAreBareWidgetsNotPagesDialogsOrPopups` — 自己画的提示条怎么认。
- `app/src/androidTest/java/ai/xianhuang/agent/cap/phone/a11y/ToastDeviceTest.kt#toastAfterTapIsInTheResult` — 真机虚拟屏上点了只弹系统 Toast。
- `app/src/androidTest/java/ai/xianhuang/agent/cap/phone/a11y/ToastDeviceTest.kt#drawnToastAfterTapIsInTheResult` — 同上，App 自己画的提示条。

## 相关提交与 issue


## 改动前必读

- 改 `ToastLog`、`ScreenAccessibility` 的事件处理、`ScreenSession` 的 `withToasts` / `withEffect` 之前读这份。
- 知会：设备操作负责人。
