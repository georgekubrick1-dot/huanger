# 安全中心、安全时刻与一键停止

0.7.0.1「更放心」。原则：**只说真话**。每一句「已保护」都对应一条真的在执行的限制，并有测试锁住；没开的项目显示灰色并给「去开启」，不打分。

## 入口

侧栏底部「设置」右边并排的「安全中心」（`ChatDrawer.kt`，测试标签 `drawer-safety`），点开是 `SafetyCenterScreen.kt`（路由 `Route.Safety`）。0.7.2.3 起没有页头（原「N 项保护全部开启 / 已开启 M/N 项」和说明句已删），页面直接从模块开始。同账号有新手机发起「用旧手机授权」迁移同步钥匙、且本机端到端加密已处于 Ready 时，四个模块之上会出现「有新手机请求授权」卡片（也可从 `SyncHandoffNotifier` 通知直达），卡片由 `HandoffWatch` 实时刷新；点「去处理」拉起授权弹窗（`SyncKeyDialogs.kt` 里的 HandoffApproveDialog）核对 6 位配对码并验证二次验证密码后授权，见 [密码箱 · 云端同步](vault.md#云端同步)。

## 四个模块、六项保护

0.7.2.1 起页面分四个模块，顺序固定，每个模块是 `GroupLabel` + `GroupCard`（`SafetyCenter.Module`）：

1. **付款安全**：付款保护一行和「帮你下单」「推进到付款」两个开关。
2. **操作安全**：副屏隔离、删除前也先问我（`FeatureFlags.askBeforeDelete`，从设置 › 任务运行搬来）、允许晃儿发送验证码。
3. **数据安全**：本地去隐私、端到端加密、密码箱。
4. **应用安全**：只有「应用权限」一行（不计入页头），0.7.2.2 起点进去一页铺开（`AppPermissionsScreen.kt`，路由 `Route.AppPermissions`）：顶部「允许晃儿智能授权」总开关（默认开，见 [ADR 0060](../decisions/0060-允许晃儿智能授权.md)），下面是「应用授权列表」（按 App 列已授权 / 晃儿授权的 / 以后允许智能授权的）和「应用访问」两个入口，最下面是其他授权：「全部允许」总开关（原设置里的「允许更改系统设置」，`SafetyUnlocks.systemSettings`，开要长按、任务中开不了）和以前选过的「以后都允许」。设置里不再有应用访问，旧的 `SettingsPage.AppAccess` / `AskFirst` 重定向到这里。

运行记录不在安全中心（0.7.2.1 用户要求），入口只在设置主页（`RunRecordsScreen`）。页头数的是下表六项（允许发送验证码和应用权限不算）。

状态和证据都由 `SafetyCenter.kt` 算出来，读数在 `SafetyFacts.kt`，页面加载由 `SafetyCenterState.kt` 驱动（首次进入先画骨架占位，后台在 IO 线程先读本机状态与缓存的 30 天运行证据、再限时探测 `E2eSync`，再次进入直接先展示同账号缓存快照）。证据只从本机运行记录（`RunStore`）最近 30 天的事件里数，没有数据就不显示数字。

| 项目 | 真实限制在哪 | 锁住它的测试 | 何时为灰 |
| --- | --- | --- | --- |
| 付款保护（单独一栏，0.7.1.2 合并原「自主模式」） | 永远不替你付款：`PaymentAuth.kt`（App 启动时打开 `DIRECT_PAY`）停在支付密码、指纹、面容、短信码前，报 `payment_auth_required`，无开关。下面两个开关「帮你下单」「推进到付款」（`PaySwitches.kt`，默认开，存在 `ApprovalStore`）由 `ActionExecutor.kt` 的付款先问在派发前判：关着的那一层报 `pay_switch_order` / `pay_switch_pay` 交用户；收银台上普通的确认支付（`PayStep.CashierConfirm`，0.7.2.0）归「推进到付款」；免密 / 先用后付这类直接扣款的（`PayStep.Charge`）不论开关一律先弹付款卡（`PayCard`）。输密码、验指纹时副屏小窗放到最大交给用户（`Takeover.handPaymentOnPip`）。30 天统计按两层放：花钱前停下等同意的次数在「帮你下单」下，停在付款验证的次数在「推进到付款」下 | `PaySwitchesTest`、`ApprovalStoreTest`、`SafetyMomentsTest`、`PaymentAuthTest` | 一直开着（两个开关关掉是更严，不算灰） |
| 副屏隔离 | `TaskRun.kt` 为每个任务建 `AgentDisplay` 虚拟屏；与实验功能里的前台模式合并为本页开关（开启 = 副屏隔离默认，关闭 = 前台模式，底层共用 `FeatureFlags.foregroundPhone`） | `A11yOnDisplayTest`（真机） | 关闭了副屏隔离（`FeatureFlags.foregroundPhone` 为 true，即前台模式） |
| 删除前也先问我 | `ActionExecutor` 的不可逆判定认出删除、清空等找不回的一步先问（`FeatureFlags.askBeforeDelete`，默认开） | `SafetyCenterTest` | 关掉了这个开关 |
| 本地去隐私 | `Redactor`、`VisibleText`：密码框内容不进模型，Key 在本机打码 | `SafetyMomentsTest` | 一直开着 |
| 端到端加密 | `E2eSync`：密钥没建好前不上传；本页支持直接开启云端同步并走 `SyncKeyDialogs.kt` 端到端加密开通流程（设二次验证密码、展示恢复码），已开通时可重新生成恢复码 | `RecordCloudE2eGateTest` | `E2eSync.State` 不是 Ready |
| 密码箱 | `Vault`：密码与证件号只在副屏填入，不经过模型；本页直接管理条目、开关指纹或清空密码箱（`VaultSettingsRow.kt`） | `VaultToolsTest` | 密码箱读不了（密钥失效或已锁） |

六项的顺序与所属模块、页头计数（默认 6 项开 5 项，只差端到端加密）、灰色加「去开启」、没有数据不显示数字，这几条规则由 `SafetyCenterTest` 锁住。

## 安全时刻与安全小结

- 识别：`SafetyMoments.kt` 从运行事件中认出三类时刻：付款交给用户、拦下不可撤销的操作、拒绝副屏加速的领取按钮。最后一类是钩子，事件为 `RunEvent.State("safety_claim_refused")`，不依赖页面规则分支。
- 任务中：`TaskRun.kt` 记数并写进检查点，聊天里每个任务最多显示两行（`SafetyNotes.kt`，测试标签 `safety-moment`）。行首是线条盾牌，不用 emoji，不用红色。
- 任务结束：只有真的发生过才显示一行小结（`safety-summary`）。计数随 `Turn` 存进对话（`ConversationStore.kt`）。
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
