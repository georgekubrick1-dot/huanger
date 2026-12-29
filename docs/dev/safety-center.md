# 安全中心、安全时刻与一键停止

0.7.0.1「更放心」。原则：**只说真话**。每一句「已保护」都对应一条真的在执行的限制，并有测试锁住；没开的项目显示灰色并给「去开启」，不打分。

## 入口

侧栏底部「设置」右边并排的「安全中心」（`ChatDrawer.kt`，测试标签 `drawer-safety`），点开是 `SafetyCenterScreen.kt`（路由 `Route.Safety`）。0.7.2.3 起没有页头（原「N 项保护全部开启 / 已开启 M/N 项」和说明句已删），页面直接从模块开始。同账号有新手机发起「用旧手机授权」迁移同步钥匙、且本机端到端加密已处于 Ready 时，四个模块之上会出现「有新手机请求授权」卡片（也可从 `SyncHandoffNotifier` 通知直达），卡片由 `HandoffWatch` 实时刷新；点「去处理」拉起授权弹窗（`SyncKeyDialogs.kt` 里的 HandoffApproveDialog）核对 6 位配对码并验证二次验证密码后授权，见 [密码箱 · 云端同步](vault.md#云端同步)。

## 四个模块、六项保护

0.7.2.1 起页面分四个模块，顺序固定，每个模块是 `GroupLabel` + `GroupCard`（`SafetyCenter.Module`）：

1. **付款安全**：付款保护一行和「帮你下单」「推进到付款」两个开关。
2. **操作安全**：副屏隔离、删除前也先问我（`FeatureFlags.askBeforeDelete`，从设置 › 任务运行搬来）、允许晃儿发送验证码。
3. **数据安全**：本地去隐私、端到端加密、密码箱。
4. **应用安全**：只有「应用权限」一行（不计入页头），0.7.2.2 起点进去一页铺开（`AppPermissionsScreen.kt`，路由 `Route.AppPermissions`）：顶部「允许晃儿智能授权」总开关（默认开，见 [ADR 0060](../decisions/0060-允许晃儿智能授权.md)），下面是「应用授权列表」（按 App 列已授权 / 晃儿授权的 / 以后允许智能授权的）和「应用访问」（每个 App 三档：禁止访问 / 单个任务询问 / 授权访问，见 [app-access.md](app-access.md) 和 [ADR 0063](../decisions/0063-应用访问三档改名与单个任务询问.md)）两个入口，最下面是其他授权：「全部允许」总开关（原设置里的「允许更改系统设置」，`SafetyUnlocks.systemSettings`，开要长按、任务中开不了）和以前选过的「以后都允许」。设置里不再有应用访问，旧的 `SettingsPage.AppAccess` / `AskFirst` 重定向到这里。

运行记录不在安全中心（0.7.2.1 用户要求），入口只在设置主页（`RunRecordsScreen`）。页头数的是下表六项（允许发送验证码和应用权限不算）。

状态和证据都由 `SafetyCenter.kt` 算出来，读数在 `SafetyFacts.kt`，页面加载由 `SafetyCenterState.kt` 驱动（首次进入先画骨架占位，后台在 IO 线程先读本机状态与缓存的 30 天运行证据、再限时探测 `E2eSync`，再次进入直接先展示同账号缓存快照）。证据只从本机运行记录（`RunStore`）最近 30 天的事件里数，没有数据就不显示数字。

| 项目 | 真实限制在哪 | 锁住它的测试 | 何时为灰 |
| --- | --- | --- | --- |
| 付款保护（单独一栏，0.7.1.2 合并原「自主模式」） | 永远不替你付款：`PaymentAuth.kt`（App 启动时打开 `DIRECT_PAY`）停在支付密码、指纹、面容、短信码前，报 `payment_auth_required`，无开关。下面两个开关「帮你下单」「推进到付款」（`PaySwitches.kt`，默认开，存在 `ApprovalStore`）由 `ActionExecutor.kt` 的付款先问在派发前判：关着的那一层报 `pay_switch_order` / `pay_switch_pay` 交用户；收银台上普通的确认支付（`PayStep.CashierConfirm`，0.7.2.0）归「推进到付款」；提交订单后落在这一单的待付款页再点「去支付」算同一单的付款入口、只放一次（`PurchaseCommitGuard.payEntryAfterSubmit`，0.7.3.10，[ADR 0073](../decisions/0073-推进到付款开着时一路点到验密.md)）；免密 / 先用后付这类直接扣款的（`PayStep.Charge`）不论开关一律先弹付款卡（`PayCard`）。输密码、验指纹时副屏小窗放到最大交给用户（`Takeover.handPaymentOnPip`）。30 天统计按两层放：花钱前停下等同意的次数在「帮你下单」下（只数动作是下单、付款的拦下，`SafetyFacts.spend`；删除、发送、提交、取消订单这些确认不算花钱，不计入这一行，0.7.3.5 红米回归 R16），停在付款验证的次数在「推进到付款」下 | `PaySwitchesTest`、`ApprovalStoreTest`、`SafetyMomentsTest`、`PaymentAuthTest` | 一直开着（两个开关关掉是更严，不算灰） |
| 副屏隔离 | `TaskRun.kt` 为每个任务建 `AgentDisplay` 虚拟屏；与实验功能里的前台模式合并为本页开关（开启 = 副屏隔离默认，关闭 = 前台模式，底层共用 `FeatureFlags.foregroundPhone`） | `A11yOnDisplayTest`（真机） | 关闭了副屏隔离（`FeatureFlags.foregroundPhone` 为 true，即前台模式） |
| 删除前也先问我 | `ActionExecutor` 的不可逆判定认出删除、清空等找不回的一步先问（`FeatureFlags.askBeforeDelete`，默认开；卡上可选「本次任务内都允许」，本任务里同一 App、同一对象的删除不再问，ADR 0062） | `SafetyCenterTest` | 关掉了这个开关 |
| 本地去隐私 | `Redactor`、`VisibleText`：密码框内容不进模型，Key 在本机打码 | `SafetyMomentsTest` | 一直开着 |
| 端到端加密 | `E2eSync`：密钥没建好前不上传；本页支持直接开启云端同步并走 `SyncKeyDialogs.kt` 端到端加密开通流程（设二次验证密码、展示恢复码），已开通时可重新生成恢复码 | `RecordCloudE2eGateTest` | `E2eSync.State` 不是 Ready |
| 密码箱 | `Vault`：密码与证件号只在副屏填入，不经过模型；本页直接管理条目、开关指纹或清空密码箱（`VaultSettingsRow.kt`） | `VaultToolsTest` | 密码箱读不了（密钥失效或已锁） |

用命令动 App 的口径（`AskFirst.shell`，`phone_system_command` 和沙箱 `run_command` 同一张表）：

- 卸载、清数据、停用（`pm uninstall / clear / disable…`、`hide`、`suspend`）没有系统确认框，数据找不回或 App 从桌面消失，每次都先问，卡上只有「允许这一次」「不允许」，两项都不标推荐（0.7.3.20）。
- 强行停止（`am force-stop`）不问：只停本任务正在用的 App，数据都在、重开就好，和在应用详情里点「强行停止」一样；停别的 App 时 `phone_system_command` 直接拒绝（`force_stop_other_app`）。

六项的顺序与所属模块、页头计数（默认 6 项开 5 项，只差端到端加密）、灰色加「去开启」、没有数据不显示数字，这几条规则由 `SafetyCenterTest` 锁住。

## 安全时刻与安全小结

- 识别：`SafetyMoments.kt` 从运行事件中认出三类时刻：付款交给用户、拦下不可撤销的操作、拒绝副屏加速的领取按钮。最后一类是钩子，事件为 `RunEvent.State("safety_claim_refused")`，不依赖页面规则分支。
- 任务中：`TaskRun.kt` 记数并写进检查点，聊天里每个任务最多显示两行（`SafetyNotes.kt`，测试标签 `safety-moment`）。行首是线条盾牌，不用 emoji，不用红色。
- 「先停下，等你同意」那几行只在同意卡正挂着时显示（0.7.3.5，`SafetyCopy.shown`）：不可逆操作那几行（删除、花钱、取消订单、发送、提交、打电话）说的是此刻正停着等用户，这一轮还在进行、而且确认卡（电话是先问卡）正挂着时才显示；卡答过或到时作废之后收掉，任务结束后也不显示（0.7.3.4 真机 hn-D10：任务结束后回答下面还挂着「删除后找不回来，晃儿先停下，等你同意。」）。之后又出卡等同意时照常再显示。付款交给你、没点领取那两行说的是已经发生的事，一直留着。存下的记录（`Turn.safetyNotes`）没变，只是显示时按这一轮的状态筛。
- 任务结束：只有真的发生过才显示一行小结（`safety-summary`）。计数随 `Turn` 存进对话（`ConversationStore.kt`）。
- 确认卡那一路只认卡真的给用户看了（0.7.3.5，`SafetyMoments.Tally.see` / `SafetyMoments.askedOf`）：「…晃儿先停下，等你同意」那行提示和小结里的「N 次删除 / 花钱 / 取消订单 / 发送 / 提交前先问你」，都按确认卡出现的那条事件记，N 是卡的张数；执行入口拦下（运行事件里的 required / mismatch）而没出卡的不留提示、不计数，沿用上次同意、问不到人直接按不同意的也不算。此前按拦下的次数算：0.7.3.4 真机 hn-D10 / hn-D12 只出过 2 张卡，尾注写「6 次删除前先问你」；F-05 日历里点「完成」被误判拦了 3 下、一张卡没出、整轮没有删除，结果页却留着「删除后找不回来…」和「3 次删除前先问你」。付款交给你、没点领取、电话先问照旧拦一下数一次；安全中心「最近 30 天」数的仍是拦下的次数（`SafetyFacts.recentMoments`，和 `SafetyMoments.count` 同一批事件、同一数法，只是多带动作类型），没改。
- 确认卡上拒绝之后（0.7.3.5，真机 F-04）：给模型的说明是 `feedback/loop.md` 的 `confirmation_declined.by_user`，写明拒绝的是这件事本身，换一条路、出「请你处理」卡让用户代做都算同一件事，如实说没做、东西还在，然后收尾或问下一步；用户在本任务里明确拒绝过之后，模型放弃时不再给「这一步可以交给用户」的提示（`AgentLoopToolStep` 的 handoff_nudged，原来不看用户拒没拒绝过，F-04 就是被它推着出了接管卡）。接管交回的说明（`handback_note`）补了一句：接管期间 App 里的变化是用户自己做的，回答里不能说成晃儿做的。卡下面的回执改成「收到，你拒绝了这一次。这次操作不做；接下来如实说明没做，再收尾或问你下一步。」；对话里的气泡照卡上那一项的字写（「允许这一次 / 本次任务内都允许 / 拒绝」，`ChatTimeline.confirmLabel`），记下的回答没变。
- 测试：`SafetyMomentsTest`、`SafetyCopyTest`、`ConversationSafetyTest`。

## 无障碍首次说明

开无障碍那一步改为三张插图：只在副屏、付款交给你、一键停止，下面加一句结尾（`A11ySafetyGuide.kt`，由 `PhoneSetupScreen.kt` 调用）。

## 一键停止

都复用 `TaskService.cancel`：

- 通知栏「停止」：原本就有（`TaskService.kt` 的 `ACTION_CANCEL`）。
- 胶囊长按：有任务在跑时多出第四个落点「停止」，位置离胶囊最远（`CapsuleVoice.kt`、`CapsuleController.kt`），测试为 `CapsuleStopTest`、`CapsuleVoiceTargetsTest`。
- 悬浮大窗（点开胶囊后的卡片）：任务进行中的任何子状态（干活中、等你同意、等条件或暂停、问你、等你接管，任务卡片和对话卡片都算），标题栏收起键左边有一个淡红底的「停止」，点一下就停，不再确认，停错了在对话里「从断点继续」。一张卡只有这一个停止，输入栏里不再放。放大看画面时也在右上角。判定在 `CapsuleCards.stopKey`，界面是 `CapsuleCardContent.kt` 里标题栏的停止键，测试为 `CapsuleCardModelTest`、`CapsuleCardContentTest`，截图为 `CardStopShotTest`。小球上不画停止键（按住仍是说话），读屏菜单里有「停止晃儿正在做的事」（`CapsuleContent.kt`）。
- 关掉无障碍：`HuangerAccessibilityService.kt` 的 `onUnbind` 确认用户关掉了服务后，停止所有任务（`A11yOffStop`，测试为 `A11yOffStopTest`）。

文案在 `strings_safety.xml`，共十种语言。
