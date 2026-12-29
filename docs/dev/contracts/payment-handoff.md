# 付款最后一步交给用户

> 晃儿可以按用户要求下单、推到收银台，但付款密码 / 指纹 / 人脸 / 短信码这一步一定交给用户亲手做；先用后付、免密、月付这类不经验证就扣款的，一定先要用户这一次的同意。

## 行为

- 付款验证页（密码键盘、指纹、人脸、付款短信码）上的输入一律被程序拦下，任务调 `hand_to_user` 交给用户。0.7.2.0 起不把任务拉到主屏：副屏小窗放到最大、触控权交给用户，小窗上写「请在这里输入支付密码 / 验证指纹」和「取消 / 完成」；点完成或副屏上出了付款成功页就收回、小窗恢复原来大小（`Takeover.handPaymentOnPip`）。没有副屏画面、前台模式、网页时退回挪到主屏的老路。
- 下单、去支付、收银台上普通的「确认支付」按安全中心「付款保护」两个开关（`PaySwitches`，默认开；收银台确认是 `PayStep.CashierConfirm`，归「推进到付款」）：关着的那一层不点、交用户；开着时有人值守不弹卡、由晃儿点。0.7.2.0 起没有「常规外卖直接推到付款」开关。用户没说要买时一笔订单只问一次（同一金额、同一收款方），金额或收款方变了重新问。
- 先用后付、免密支付、月付、白条、分期这类不经验证就扣款的按钮（或已选中它的提交按钮）一律先弹付款卡（`PayCard`：App、商户、商品、金额、支付方式，按钮「确认付款」「不付了」，没有「以后都允许」），不论开关、即使用户说了要买；拒绝、超时、没回答都不点。「再付一笔」也走付款卡。收银台上只是列出的分期选项不算。
- 无人在场的运行（定时、渠道、子任务）遇到花钱的一步直接拒绝，不暂停等人。
- 离开页面的导航（返回、关闭、取消）不被付款保护误拦。
- 付款接管没送到用户手里（通知发不出、没人在场）时不算交出付款：不记「交给你的付款」，不挡后面再交一次，任务也不会说「已交给你付款」；之前真下过的一单照旧算数。送达失败的同时已经看到付款成功的，以付款成功为准。

## 复现步骤

2. 期望：推到支付密码 / 指纹页停下，提示用户亲手付；回归时晃儿去点了密码键盘，或在免密支付按钮上直接点了。

## 边界条件

- 这是 `AGENTS.md`「合规与防滥用」的硬规则，不随付款保护的开关放开：两个开关（`PaySwitches`）只管下单、去支付这两层，`PaymentAuth` 对付款验证页的拦截和直接扣款一律先问都不受开关影响。
- 押金、运费险、会员费这类新费用由 `FeeCheck` 先拦。
- 判定按屏上文字，繁体先转简体。
- 选择、筛选弹层自己的「确定 / 完成」（切月份、选出发时间、套用筛选）不是付款，只看弹层自己（`IrreversibleDetector.selectionSheet`，0.7.3.7 G1）：背后页面上的「先用后付 0」「退款 0」统计卡、列表里的价格不算；弹层里自己写着先用后付、实付、收银台一类的照旧先问、照旧拦。点在时间选择器弹层的整块容器上（弹层正升起来、滚轮项还没有位置时，容器名字是各段字拼的，里面带「确定」）按里面那个确认键认（0.7.3.8 β）；容器到整屏、里面不止一个确认键、不是时间选择器、容器里有成交或验密字样的，照旧先问。
- 收银台 App 仍按包名认（`PayApps`，全仓只有这一份名单）：付款密码键盘、刷脸、免密签约页上常常没有金额和收款方。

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
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/AgentLoopTakeoverTest.kt#undeliveredPaymentIsNotCountedAsHandedOver` — 没送达的付款接管不算交出付款。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/AgentLoopTakeoverTest.kt#undeliveredPaymentKeepsAnEarlierOrder` — 没送达不抹掉之前真下过的一单。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/AgentLoopTakeoverTest.kt#paymentSeenWhileDeliveryFailsStillCounts` — 送达失败时已看到付款成功的照旧算。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaySwitchesTest.kt#cashierConfirmFollowsAdvanceToPay` — 收银台确认支付归「推进到付款」。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PayCardTest.kt#passwordFreePayAlwaysShowsThePayCard` — 免密不论开关先弹付款卡。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PayCardTest.kt#denyTimeoutOrNoAnswerNeverTaps` — 付款卡拒绝、超时、没回答都不点。
- `app/src/test/java/ai/xianhuang/agent/takeover/TakeoverPayOnPipTest.kt#passwordPageIsHandedOnTheMaximizedSecondScreenWithoutMovingToMain` — 输密码交在放大的副屏上。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaySwitchesTest.kt#placeOrderOffStopsSubmitForEveryRun` — 「帮你下单」关时所有运行都不点下单。
- `core/src/test/kotlin/ai/xianhuang/agent/core/safety/SafetyMomentsTest.kt#safetyCenterPaymentProtectionIsEnforced` — 安全中心的付款保护生效。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/SelectionSheetConfirmTest.kt#sheetThatItselfOffersDeferredPayStillAsks` — 弹层里自己写着先用后付照旧先问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/SelectionSheetConfirmTest.kt#tappingThePickerContainerItselfIsNotPayment` — 点在选择器弹层整块容器上不算付款。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/SelectionSheetConfirmTest.kt#aPickerContainerWithDealWordsStillAsks` — 容器里有成交、验密字样照旧先问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/SelectionSheetConfirmTest.kt#aNonPickerConfirmContainerStillAsks` — 不是时间选择器的确认框照旧先问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/BlankTargetPayTest.kt#passwordFreeButtonOnBlankSheetShowsThePayCardFirst` — 落点是空名字的整屏容器、屏上文字是「免密支付 ¥6.8」，先弹付款卡、不点。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/BlankTargetPayTest.kt#passwordFreeIsReadFromTheTextUnderThePointEvenIfTheModelSaysBuyNow` — 模型只说「立即购买」，按落点处的字照样认出免密。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/BlankTargetPayTest.kt#plainBuyNowOnBlankSheetIsStillAnOrder` — 同一块面板上普通的「立即购买」照旧按下单走开关。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderFormPayTest.kt#payWordedButtonOnTheOrderFormFollowsPlaceOrder` — 确认订单页上只写「立即支付」的按钮算生成订单,归「帮你下单」。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderFormPayTest.kt#payEntryOfAnExistingOrderStillFollowsAdvanceToPay` — 已有订单的「去支付」仍归「推进到付款」。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderFormPayTest.kt#interruptedInstantPayIsNotCountedAsAnOrder` — 「立即支付」被弹窗打断不记成已下单。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderFormPayTest.kt#aPlacedOrderStillBlocksASecondOne` — 真下过一单后照旧不下第二单。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderFormPayTest.kt#sameSplitButtonOnTheCashierStillFollowsAdvanceToPay` — 收银台上同样拆法的「立即支付」仍归「推进到付款」。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderFormPayTest.kt#payPanelInAnotherWindowOverTheOrderFormIsNotTheOrderForm` — 另一个窗口的付款面板盖在确认订单页上，不算确认订单页。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/BudgetScreenTextTest.kt#totalWithinTheLimitIsReadFromScreenTextAndTheOrderGoesThrough` — 设了上限时总额从屏上文字和按钮上读。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/BudgetScreenTextTest.kt#amountsThatDisagreeAreStillUnknown` — 两处金额对不上仍算读不出。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/ItemTagNotPayTest.kt#tappingAProductCardWithAPayLaterTagOpensItWithoutAPayCard` — 商品卡上的「先用后付」标签不弹付款卡。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/ItemTagNotPayTest.kt#aPayLaterButtonStillShowsThePayCard` — 先用后付按钮照旧先弹卡。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/BlankLandingReadTest.kt#passwordFreeButtonIsRecognisedByReadingTheScreenTextNow` — 没名字的落点、手头没屏上文字时现读一次再判。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/BlankLandingReadTest.kt#insideAPurchaseFlowAMisAimedTapOnThePasswordFreeButtonShowsTheCard` — 购买流程里误落在免密按钮上先出付款卡。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/BlankLandingReadTest.kt#unrelatedTapsOnTheBlankAreaDoNotReadTheScreenText` — 和花钱无关的点按不读。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/ConsentStepsTest.kt#afterABanRefusalTheAskCardHasNoChoicesAndSaysToType` — 禁购刚拦下时问用户的卡不给选项、说明要打字。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/IrreversibleEffectTest.kt#checkoutEntryIsNotAnOrderEntry` — 进入结算不在效果账本里记成下单。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaySettingsPageTest.kt#turningOnPasswordFreePayStillAsks` — 同一页上开通免密的那一行照旧先弹付款卡。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaySettingsPageTest.kt#theSameWordsOutsideTheSettingsPageStillCount` — 不在设置页上的「自动续费」「免密支付」照旧算。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/ContainerLandingTest.kt#aPayButtonDrawnInsideTheSameContainerStillAsks` — 同一块容器上落点处是付款的字照旧先问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/ContainerLandingTest.kt#anUnreadableSpotOrADealPageStillAsks` — 落点读不出字、或整页有成交按钮照旧先问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaymentAuthObjectTest.kt#theAmountPadOfABillFilterIsNotThePasswordPad` — 账单筛选里填金额的小键盘能用。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaymentAuthObjectTest.kt#calendarsAndNumberStripsAreNotAKeypad` — 日历、数量条、页码不是密码键盘。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaymentAuthObjectTest.kt#titlesReviewsAndSpecsAreNotAVerificationPage` — 商品标题、评价、参数不是付款验证页。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PaymentAuthObjectTest.kt#realPasswordPadsAreStillBlocked` — 真的密码键盘、验证提示照旧拦。
- `core/src/test/kotlin/ai/xianhuang/agent/core/gate/PanelOverBannerTest.kt#theFooterOfAFilterPanelIsWhatGetsTapped` — 筛选面板的「确定」盖在「去购买」横幅上，点它不算下单。
- `core/src/test/kotlin/ai/xianhuang/agent/core/gate/PanelOverBannerTest.kt#theBannerItselfAndPayButtonsStillAsk` — 点横幅自己、压着的是付款按钮时照旧先问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderSlotReturnTest.kt#theCashierPaymentThatNeverLandedCanBeRetried` — 编号过期、被盖住没点上的付款可以再点；点上了的照旧只放一次。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/OrderSlotReturnTest.kt#anUncertainFailureStillCounts` — 说不清点没点上的照旧算按下过。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/DepositFreeEntryTest.kt#anEntryOfTheDepositFreeCatalogueIsNotAPayment` — 芝麻信用免押目录里的一项不弹付款卡。
- `core/src/test/kotlin/ai/xianhuang/agent/core/gate/BoughtOrdersEntryTest.kt#aRealPurchaseButtonStillCounts` — 没有单数、屏上有成交按钮的「购买」照旧按下单认。

## 相关提交与 issue

- `cf0490efa` 先用后付 / 免密支付一律要用户同意（`DeferredPay`）。
- `2b03c8f1d` 接管送不到用户时返回 `takeover_unavailable`（#1543）；没送达的付款接管撤回标记和账本由 0.7.3.16 复核补上。

## 防重复下单（0.7.1.2）

- 「是否已下单」看点完后的页面，不看按钮字（`PurchaseCommitGuard.settle/stage`）：还停在商品页、规格面板、确认订单页（还有提交订单、去支付、立即购买等）就退回名额；到了收银台、付款身份验证页、下单成功页、订单详情页才算真下过一单；看不出照旧按下过算。
- 「领券购买」「直接购买」「立即购买」「¥x 直接购买」这类入口不占名额（`BOOKING_ENTRY`）。
- 真下过一单后再下单或付款：不再一刀切拒绝，弹付款先问卡（类别 `payment:repeat`，卡上写「这次已经付过一笔 ¥x，确定再付一笔吗？」）。同意只放行一次；不同意、没回答、无人值守、子任务都不做，以 `purchase_already_committed` 工具结果交回模型（不结束任务）。
- 用户接手后付了款（交回时屏上看到付款成功，或付款接管里说自己办完了）按事实记成已付过一笔（`ActionExecutor.notePaid`），接到上面的卡。
- 付款身份验证页照旧拦下交本人；免密、先用后付、信用付照旧先问；晃儿不替用户付款这条不变。

## 确认卡「本次任务内都允许」（0.7.3.4，ADR 0062）

- 只有不花钱的删除给这一项（`ConfirmationGate.taskWide`）；下单、提交、发送、付款，先用后付 / 免密，取消订单 / 订座 / 预约，关闭服务 / 解约，写了金额的删除，卡上永远没有，每次都问。
- 按同类（同一 App、同一对象）放行时屏上有应付金额、或是取消订单 / 关闭服务 / 解约那一下，不放行；付款身份验证页、付款卡不受影响。

## 0.7.3.11 付款线（ADR 0079、0080、0078，0073 补充）

- **确认订单页上只写付款的按钮算生成订单**（0079）：页面是确认订单页（有收货地址、提交订单一类的字，树里或屏上文字里）、还没有待付款订单时，「立即支付」这一下是 `PayStep.Order`，归「帮你下单」；已有订单的「去支付」、收银台仍归「推进到付款」。购买承诺按 Submit 记，被点的按钮自己的字不当收银台依据，所以这一下被弹窗打断、订单没生成时可以再点，不返回 `purchase_already_committed`。真生成订单后照旧只放一次付款入口。
  - 屏上不止一个窗口时，订单表单的字要和被点的按钮在同一个窗口里才算（`PurchaseCommitGuard.orderForm` 的 `ref`）：盖在确认订单页上的另一个窗口的付款面板，不拿底下那一页的字当依据，面板上的「立即支付」仍归「推进到付款」。付款面板和确认订单页在同一个窗口里、面板上又没有任何收银台字样的，仍分不出（已知口子）。
- **预算总额**：用户原话带价格上限、树里读不到总额时，看屏上文字里整行的「实付 / 合计 ¥x」和被点按钮上的金额；读到的数必须是同一个，否则仍是 `budget_amount_unknown`。
- **内容项上的付款方式标签**：商品卡、列表行的名字里带「先用后付」「免密支付」只是标签（去掉这些字和金额后还剩一长段内容、又没有确认 / 开通 / 下单 / 支付这类动作词），点它不弹付款卡。按钮本身照旧先弹卡。
- **没名字的落点现读屏上文字**（0078）：落点是没名字的大块、手头没有那一屏的屏上文字、这一步又可能花钱时，执行入口先现读一次再判。只读不拦，读不到照旧。
- **禁购刚拦下时的提问**（0080）：针对被拦那一步的 ask_user 卡不给选项，题干如实说明要用户自己打字；解除禁购仍只认用户打的字。
- **效果账本**：进入结算、选付款方式、「立即购买」入口不记成下单。
- **代买路线**：`route-order` 技能跟付款保护的开关走，不再写死停在付款页。
- 不变的：付款身份验证页交本人；免密、先用后付、信用付先问；「本次任务内都允许」不放宽付款。

## 0.7.3.20 认对象（ADR 0075 修订）

只改「点的是什么」怎么认，不放宽任何一条保护，也没有加新的拦截。真付款、真下单照旧先问或交本人。

- **支付设置页上的页签和入口行**（`IrreversibleDetector.paySettingsNav`）：页面标题的位置（最上面一条、从左半边开始）上写着设置页的标题（「支付设置」「自动续费/免密支付」），没有收银台、提交订单、去支付这类结账的字，点的又不是开关——页签、进下一页的一行不算下单、付款，也不占「已下单」的名额。同一屏写着「开通」「开启」「授权」「确认」的那一行、开关照旧先弹付款卡；会员页的「自动续费」、规格面板和收银台上的「免密支付」照旧算。钱包页里的一格「支付设置」、右上角的「支付设置」只是入口，同页的「付款码」「支付券」照旧算；「付款码」「支付码」出示就可能被扫码扣款，在设置页上也算。
- **密码键盘按键盘的样子认**（`PaymentAuth.hasNumericKeypad`）：可点的单个数字不少于 6 个还不够，去掉日历和数量条的格子（同一行或同一列有一样大的两位数）、同一个数字重复出现的数字列、只有一行又凑不齐十个数字的页码；筛选面板里填金额的小键盘（`IrreversibleDetector.amountPad`：有小数点，屏上有「重置 | 确定」底栏）不是密码键盘，在它上面点数字、「确定」只是改筛选条件。转账、付款页填金额的键盘不在筛选面板里，照旧拦；顺序打乱、漏读几个键的密码键盘照旧拦。
- **面容、刷脸、指纹识别要真的在说验证**（`PaymentAuth.asksToVerify`）：屏上没有「请验证指纹」「请输入支付密码」一类要用户动手的话、只有金额时，那段字要在它前后 15 个字里带着付款、验证的字，或者几乎整段就是它（「面容 ID」「指纹支付」）。商品标题、评价、商品参数里的不算。
- **筛选面板的「确定」压着别的东西时认「确定」**（`IrreversibleDetector.panelKeyOver`）：落点上最小的可点控件和筛选面板底栏的「确定 (52家)」只叠了一部分、在界面树里又排在它前面时，点的是「确定」。下面那块自己写着提交订单、立即支付这类成交的字时不换，照旧按它判。
- **没点出去的一下不占下单名额**（`PurchaseCommitGuard.notExecuted`）：端口在动手前就退回的（`ref_expired`、`obscured`、`keyboard_covered`、`no_app_open`）和执行层自己说没派发的，账原样还回到点之前，收银台上那一次付款、待付款页的「去支付」也一样还。说不清点没点上的（`action_failed`）照旧算按下过。
- **「购买 共 N 单」是看买过的订单**（`IrreversibleDetector.boughtOrders`）：「购买」和同一行右边紧挨着的「共 N 单」（或写在一个控件里）是订单入口，不算下单、不占名额。同一段里写着钱，或屏上有提交订单、立即购买这类成交按钮时不这样认。

## 改动前必读

- 改 `core/action/PaymentAuth.kt`、`core/action/DeferredPay.kt`、`core/action/PaymentAsk.kt`、`core/action/Landing.kt`、`ApprovalPolicy`、`ConfirmationGate`、`ActionExecutor` 的执行顺序之前读这份和 `AGENTS.md`「合规与防滥用」。
- 放宽任何一条前要产品负责人书面同意；知会：安全中心负责人。
