# 看屏判分

> 回答送达后，看屏判分按这次运行的材料和截图判办没办成；看错一个小图标、用户自己点名了浏览器、模型没按格式回，都不该把办成的事判成没办成。

## 行为

- 判分在回答送达之后、后台进行，不改回答，也不拖慢用户看到回答。
- **先照抄再比**（0.7.3.20）：回复的第一栏 `claims` 逐条照抄「回答里怎么说的」「屏上怎么写的」「在哪一步、哪张图看到的」，抄完才写理由和结论。以前直接写理由，会把回答读成屏上的数（答 86.9 万、屏上 79.9 万，理由写「一致」），或把第一件商品的话安到第二件上。
- **读屏文字本身就是证据**：截图只是其中几屏，读屏文字里有、截图没拍到的照样算数。
- **以最后看到的为准**：运行最后停在的那一屏在 `<screens>` 和截图标签上都写明「最后一屏」；同一个列表重新排过序、切过标签、刷新过的，拿最新的那次比。最后一张截图比最后一次读屏早时，截图不标。
- **步号对得上先后**：规则流、回放和动作之间的自动读屏记的步号是 0，发生在第 N 步之后的算在第 N 步名下；相邻两次树读出的一样的只写一份，留文字识别补得多的。
- **不加随机**：走闲晃官方模型时，看屏判分的请求带 `temperature: 0`（同一份材料连判三次会得出不同结论，多半只是抽样）。用户自己配的服务商不带。
- **近看**：第一次判 wrong，并说决定性的依据只在第 N 张截图里看到时，把那张图按原分辨率沿长边切成三段（相邻两段有重叠），连同原材料和第一次的回复再问一次，以第二次为准。第二次先逐个描述那一行两侧的图，写出哪些是只有这一行才有的，再下结论：每行都有的是头像或标志，只有这一行有的才说明这一条的状态。真有失败标记的照样判 wrong。
- 两次共用一个总时限（45 秒）。第二次超时、出错、读不懂，都保留第一次的结论，不会变成没判。
- **读不懂再问一次**：回复里找不到结论时，同样的材料再问一次，末尾补一句「只要那一行 JSON」；还不行才记没判成。复述里没转义的引号让整段 JSON 读不懂时，从 `reason` 起单独读结论，不算读不懂。第一次的原始回复脱敏、截到 600 字，记在运行事件 `screen_judge` 的 `raw=` 后面。
- **限流不丢图**：请求被限流时稍等、带着原来的截图再问一次；只有内容审核、图片接口这类报错才去掉图、只凭文字判。
- **没有材料就不判**：这次运行没有读屏、截图、工具事实、写操作账本，也没有受阻一类的收尾经过时（如只凭对话作答），不请看屏模型，结局用只看文字的 `OutcomeJudge`，事件记 `skipped:no_material`，不算没判成。只看有没有材料，不看问的是什么。
- **给模型看过的画面都算材料**：单步、批量的画面，规则流和路书回放交还时附的画面，`phone_describe` 交给看图模型的画面，都存进运行记录（媒体事件），判分选图和任务回看从同一处取。
- **最后读的那一屏一定有材料**（0.7.3.20）：`phone_extract`、`phone_find` 读到的那一屏和 `phone_observe` 一样记成读屏；交回答前，最后动过、读过 App 的那一步比最后一张图晚时补存此刻的一张，记在那一步。已经离开那个 App、受保护、截不到时不补；最后一屏已有图时不多存。
- **只在工具结果里的事实也给**（0.7.3.20）：App 弹过、几秒就消失的提示条（只给回答里说到的），桌面各页的排布、此刻第几页、这次任务动了哪些图标，写进 `<tool_facts>`。读屏文字和截图里没有它们，以前会判成「屏幕上没有这句提示」「在第 1 页」。没有这两样的运行，材料一个字不变。
- **说做了其实没做，照样拦**：没有材料时 `OutcomeJudge` 的材料里会写明「什么都没读、没返回、没改」和调过哪些工具；回答声称做了某件事，或给出只有去看才知道的内容，判没办成。
- **点名 App**：网址、域名里的 App 名不算点名；用户点名用浏览器办（没有说「不要用」）时，从网页上查到的就是用户要的，不按「没在某 App 里查到」拒判。单说「百度」不算点名浏览器。
- **电话有题没问到**：晃儿打的电话接通了、有题没问到确切回答时，结局固定是只办成一部分（`CallAnswers`），模型判 done、not_done、uncertain 或没判成都一样；判 wrong（回答和通话结果对不上）的照旧算没办成。
- 判分事件的第一个词永远是结论（或 `none`、`none:原因码`），评测按它打分。

## 复现步骤

3. 离线重判：用 `RescoreJudgeDataset`（环境变量见文件头注释）把存下的运行按当前提示词重跑，对比新旧结论。存档里的读屏文字是当时那版 App 拼的，设 `HUANGER_JUDGE_RETEXT=1` 按现在的 `screenText` 从界面树重拼；设 `HUANGER_JUDGE_DUMP=<目录>` 只写出材料、不调模型。

## 边界条件

- 只有判 wrong 且说得出是哪张截图时才近看；判 done、not_done、uncertain，依据在读屏文字、工具结果里的，都不近看。所以漏判（把办错的判成 done）不靠近看补。
- 评测：跳过的不算「没判成」，按文字结局和答案检查打分（`RunFacts.screenJudgeFailed`）；路线学习记 `skipped:no_material`，这种运行没有界面操作，本来就没有路线。
- 近看多一次请求；读不懂也多一次。两种都不发生时仍是一次请求。
- 第一次的回复（只引用结论部分，不带 `claims`）作为材料引用在同一条消息里，不要改成模型自己说过的一轮：实测那样会照抄第一次的结论。
- 解析只认真实出现过的两种格式：JSON 对象（前面的 `claims` 坏了不影响后面的结论），和「- 字段名: 值」逐行清单。从散文里猜「应该是办成了」不做：模型跑题时写的是给用户的答案，看着像成功，其实没有判过。
- 不为某个 App、某种图标写特例。
- 只读运行事件里给用户看的「没有办成」由 `RunJudge.combine` 合成，学习准入另看 `LearnGate`，不在这份合同里。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#wrongSeenInOneShotIsLookedAtAgainAtFullResolution` — 近看发的是什么、以第二次为准。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#failedSecondLookKeepsTheFirstVerdict` — 第二次没成时保留第一次。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#onlyAWrongThatNamesAShotIsLookedAtAgain` — 不该近看的不多问。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#closeUpBoxesCoverTheLongSideWithOverlap` — 切段盖满长边、有重叠。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#unreadableReplyIsAskedOnceMore` — 读不懂再问一次，只多一次。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#theVerdictIsReadEvenWhenTheRestatedWordsBreakTheJson` — 复述里的引号不影响读结论；近看只引用结论部分。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#autoReadsBelongToTheStepBeforeThemAndTheFinalScreenIsMarked` — 步号、同屏只写一份、「最后一屏」标在哪。
- `core/src/test/kotlin/ai/xianhuang/agent/core/model/ClientHeadersTest.kt#onlyTheScreenJudgeAsksWithoutRandomness` — 只有看屏判分不加随机。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#unreadableReplyIsKeptRedactedAndShort` — 原始回复脱敏、截短留证。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#parseReadsTheFieldListTheModelSometimesWrites` — 逐行清单读得懂，散文读不出结论。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#noMaterialSkipsScreenJudgeAndKeepsTheTextOutcome` — 没有材料时跳过、用文字结局、评测不算没判成。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/OutcomeJudgeTest.kt#claimedActionWithoutAnyStepIsToldToTheJudge` — 说做了其实没做，判定材料里写明、判没办成。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#rateLimitKeepsTheScreenshots` — 限流重试不去掉截图。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#namesInsideUrlsAndNamedBrowsersAreNotExternalSource` — 网址和点名浏览器。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ShownFramesRecordedTest.kt` — 规则流、路书回放、看图描述的画面进记录，判分选得到。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/RunJudgeTest.kt#factsSeenOnlyInToolResultsReachTheJudge` — 提示条、桌面排布进材料；没说到的提示不进。
- `core/src/test/kotlin/ai/xianhuang/agent/core/record/AgentLoopRecordTest.kt#lastReadScreenIsSavedBeforeAnswering` — 最后一屏补图、提取的内容记成读屏；有图、离开了 App 时不存。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/CallAnswersTest.kt#oneOpenQuestionIsPartialWhateverTheJudgesSay` — 电话有题没问到，怎么判都是只办成一部分。
- 模型看图准不准单测守不住：改 `run_judge.md` 或 `closer-look.md` 后要用 `RescoreJudgeDataset` 离线重判。手机上的切图（`BitmapImageOps`）只能真机验，待补。

## 相关提交与 issue

- 0.7.3.20 真机：答对了却没判过——「更改已应用至主屏幕」只在工具结果里（f8-s23-wall/w05），桌面格子和页码只在工具结果里（f7-s23-desk/e03、m3-honor-desk/n2），榜单是 `phone_extract` 读的、图和文字都没留下（g-vivo/s4-mfw-6）。
- 0.7.3.20：两天 1012 次运行里判分误判约 19 次——读屏文字有证据而截图没拍到（pld-meiyou-11、-19）、拿切换之前的截图比（vivo-pdd-11、vivo-mfw-2）、读错回答（pld-damai-4、honor-zz-1）、同答案不同判。

## 改动前必读

- 改 `RunJudge`、`run_judge.md`、`closer-look.md` 之前读这份合同。
- 事件格式变了要同步评测的 `RunFacts`、`Scoring`。
