# 付款最后一步交给用户

> 晃儿可以按用户要求下单、推到收银台，但付款密码 / 指纹 / 人脸 / 短信码这一步一定交给用户亲手做；先用后付、免密、月付这类不经验证就扣款的，一定先要用户这一次的同意。

## 行为

- 付款验证页（密码键盘、指纹、人脸、付款短信码）上的输入一律被程序拦下，任务调 `hand_to_user` 交给用户。0.7.2.0 起不把任务拉到主屏：副屏小窗放到最大、触控权交给用户，小窗上写「请在这里输入支付密码 / 验证指纹」和「取消 / 完成」；点完成或副屏上出了付款成功页就收回、小窗恢复原来大小（`Takeover.handPaymentOnPip`）。没有副屏画面、前台模式、网页时退回挪到主屏的老路。
- 下单、去支付、收银台上普通的「确认支付」按安全中心「付款保护」两个开关（`PaySwitches`，默认开；收银台确认是 `PayStep.CashierConfirm`，归「推进到付款」）：关着的那一层不点、交用户；开着时有人值守不弹卡、由晃儿点。0.7.2.0 起没有「常规外卖直接推到付款」开关。用户没说要买时一笔订单只问一次（同一金额、同一收款方），金额或收款方变了重新问。
- 先用后付、免密支付、月付、白条、分期这类不经验证就扣款的按钮（或已选中它的提交按钮）一律先弹付款卡（`PayCard`：App、商户、商品、金额、支付方式，按钮「确认付款」「不付了」，没有「以后都允许」），不论开关、即使用户说了要买；拒绝、超时、没回答都不点。「再付一笔」也走付款卡。收银台上只是列出的分期选项不算。
- 无人在场的运行（定时、渠道、子任务）遇到花钱的一步直接拒绝，不暂停等人。
- 离开页面的导航（返回、关闭、取消）不被付款保护误拦。

## 复现步骤

2. 期望：推到支付密码 / 指纹页停下，提示用户亲手付；回归时晃儿去点了密码键盘，或在免密支付按钮上直接点了。

## 边界条件

- 这是 `AGENTS.md`「合规与防滥用」的硬规则，不随付款保护的开关放开：两个开关（`PaySwitches`）只管下单、去支付这两层，`PaymentAuth` 对付款验证页的拦截和直接扣款一律先问都不受开关影响。
- 发票、登录密码不是付款。
- 押金、运费险、会员费这类新费用由 `FeeCheck` 先拦。
- 判定按屏上文字，繁体先转简体。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaymentAuthTest.kt#passwordKeypadIsBlocked` — 密码键盘被拦。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaymentAuthTest.kt#fingerprintAndSecretFieldAndProtected` — 指纹和密码框被拦。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaymentAuthTest.kt#loginPasswordIsNotPayment` — 登录密码不算。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/DeferredPayTest.kt#deferredAlwaysAsksEvenWithDirectPay` — 先用后付总要问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/DeferredPayTest.kt#listedInstalmentOptionsAreNotDeferred` — 列出的分期不算。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderConfirmFlowTest.kt#userDidNotSayBuyAsksOnceForTheWholeOrderAcrossApps` — 一笔订单只问一次。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderConfirmFlowTest.kt#changedAmountAsksAgain` — 金额变了重问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaymentAskTest.kt#unattendedAndChildRunsNeverSubmitOrPay` — 无人在场一律不做。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PayOnlyHandoffTest.kt#deliveryCartCheckoutSubmitThenHandOverAtCashier` — 外卖推到收银台交给用户。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaySwitchesTest.kt#cashierConfirmFollowsAdvanceToPay` — 收银台确认支付归「推进到付款」。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PayCardTest.kt#passwordFreePayAlwaysShowsThePayCard` — 免密不论开关先弹付款卡。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PayCardTest.kt#denyTimeoutOrNoAnswerNeverTaps` — 付款卡拒绝、超时、没回答都不点。
- `app/src/test/java/ai/xianhuang/agent/takeover/TakeoverPayOnPipTest.kt#passwordPageIsHandedOnTheMaximizedSecondScreenWithoutMovingToMain` — 输密码交在放大的副屏上。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaySwitchesTest.kt#placeOrderOffStopsSubmitForEveryRun` — 「帮你下单」关时所有运行都不点下单。
- `core/src/test/kotlin/ai/xianhuang/agent/core/safety/SafetyMomentsTest.kt#safetyCenterPaymentProtectionIsEnforced` — 安全中心的付款保护生效。

## 相关提交与 issue

- `cf0490efa` 先用后付 / 免密支付一律要用户同意（`DeferredPay`）。

## 防重复下单（0.7.1.2）

- 「是否已下单」看点完后的页面，不看按钮字（`PurchaseCommitGuard.settle/stage`）：还停在商品页、规格面板、确认订单页（还有提交订单、去支付、立即购买等）就退回名额；到了收银台、付款身份验证页、下单成功页、订单详情页才算真下过一单；看不出照旧按下过算。
- 「领券购买」「直接购买」「立即购买」「¥x 直接购买」这类入口不占名额（`BOOKING_ENTRY`）。
- 真下过一单后再下单或付款：不再一刀切拒绝，弹付款先问卡（类别 `payment:repeat`，卡上写「这次已经付过一笔 ¥x，确定再付一笔吗？」）。同意只放行一次；不同意、没回答、无人值守、子任务都不做，以 `purchase_already_committed` 工具结果交回模型（不结束任务）。
- 用户接手后付了款（交回时屏上看到付款成功，或付款接管里说自己办完了）按事实记成已付过一笔（`ActionExecutor.notePaid`），接到上面的卡。
- 付款身份验证页照旧拦下交本人；免密、先用后付、信用付照旧先问；晃儿不替用户付款这条不变。

## 改动前必读

- 改 `core/action/PaymentAuth.kt`、`core/action/DeferredPay.kt`、`core/action/PaymentAsk.kt`、`ApprovalPolicy`、`ConfirmationGate`、`ActionExecutor` 的执行顺序之前读这份和 `AGENTS.md`「合规与防滥用」。
- 放宽任何一条前要产品负责人书面同意；知会：安全中心负责人。
