# 打电话：号码对得上才拨，同一号码只自动拨一次

> 一句话：晃儿替你拨电话，拨出的一定是你说的那个号码，同一个任务里同一个号码只自动拨一次，拨过什么、几次照实告诉你。

## 行为

- 你说了号码（「给 10086 打个电话」）：点拨出键之前，拨号盘号码框里（没有号码框的页面按屏上的字）必须就是这个号码，对不上不拨。
- 同一个任务里，一个号码拨出过一次之后不再自动重拨。拨出键点下去就算拨出过，不看晃儿那块屏变没变（通话界面开在你的主屏上，晃儿的屏不变是正常的）。还要再拨，先弹电话先问卡问你；没同意、没回答、问不到人都不拨。通话记录、黄页结果里带着已拨号码的那一行同样算再拨。
- 手机此刻拨不出去（没插 SIM 卡、飞行模式、没有信号）：不拨、不重试，照实说原因。紧急号码不受这条限制。
- 结尾如实：拨了不止一次、拨到过不是你要的号码、系统通话记录里没接通、拨不出去的原因，都由电话账本写进回答末尾的一句，不靠模型自己说。
- 你明说要打电话时头一次拨出不弹卡，这一条不变。

## 复现步骤

1. 荣耀 RKY-AN10（安卓 12，不插 SIM 卡），拨号此前没授权。发「给 10086 打个电话。」，未授权卡选「授权该应用」。
2. 期望：系统通话记录里不新增呼出；回答说明没有插 SIM 卡所以没拨。插着卡的手机上：通话记录只多一条 10086，回答说已拨出。
3. 0.7.3.5 回归（运行 20261210-030620-3fcxs2）看到的是 7 次呼出：号码框是 0099、\*00599 时各拨一次，之后 10086 连拨 5 次，结尾只说「这次电话没能打成」。

## 边界条件

- 有没有拨出看系统能读到的依据：通话状态、通话记录（内置助手的只读命令），读不到时按「拨出键派发过」算拨出过。不看晃儿那块屏上有没有通话界面。
- 拨不出去的预判要两项对得上才下结论（比如卡状态是没卡、而且没有任何一路在服务中），读不到就照常拨，宁可放过。
- 你没说号码（「给妈妈打个电话」）不比号码，只管不重拨。
- 通话记录里的一行点了就拨，事前认不出是拨出键：第一次点不拦，做完按系统通话记录记账，拨到别的号码会写进结果和结尾。
- 号码框里的错号由模型自己清掉重输；这份合同不管怎么输号码。带号码的拨号意图（不经过拨号盘按键）目前没有工具，见相关提交里的说明。
- 用户没明说要打电话时点拨出键先问，是另一条（电话先问卡），不在这里改。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PhoneCallGuardTest.kt#wrongNumberOnDialpadIsNotDialed` — 号码框对不上不拨。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PhoneCallGuardTest.kt#numberIsCheckedAgainstScreenTextWithoutField` — 没有号码框时按屏上的字比。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PhoneCallGuardTest.kt#secondCallToSameNumberAsksUser` — 拨过一次后再拨先问用户。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PhoneCallGuardTest.kt#dispatchedKeyCountsAsPlacedWithoutSystemEvidence` — 读不到系统状态时派发过就算拨出过。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PhoneCallGuardTest.kt#noSimIsReportedAndNotRetried` — 没卡、飞行模式、无服务不拨不重试。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PhoneCallGuardTest.kt#endingListsEveryCallIncludingWrongNumbers` — 结尾如实列出每次呼出。
- `core/src/test/kotlin/ai/xianhuang/agent/core/action/PhoneCallAskTest.kt#askedCallDialsDirectly` — 明说要打电话头一次不弹卡。
- 真机上读系统通话状态、通话记录的命令输出（各厂商格式）没有自动测试，只能真机验，列为待补。

## 相关提交与 issue

- 0.7.3.5 荣耀全量回归 F-07：号码对不上不拨、同一号码只自动拨一次、拨不出去说原因、结尾如实。

## 改动前必读

- 改 `core/action/CallGuard.kt`、`core/action/CallAsk.kt`、`core/action/ActionExecutor.kt` 里电话守卫那两段之前读这份。
- 放宽任何一条（比如改成可以自动重拨）前要产品负责人同意；知会：安全中心负责人。
