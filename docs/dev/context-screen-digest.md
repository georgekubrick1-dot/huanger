# 旧屏只留摘要:现状、方案与评测

0.6.8 路书铺量待优化的一项:读屏结果一直留在上下文里,输入 token 随步数线性涨。本文先把现状和代价算清,给出做法比较和评测计划;实验实现放在默认关的开关后面,不改变现有行为。

## 起因

联想平板「关个性化广告」一例:主模型调用十几次,每次输入从约 1.4 万涨到 5.5 万 token,合计约 62 万;输出只有约 1.5 千;缓存命中约 89%。设置页长列表一屏就有几千 token,读过的屏全部留在历史里,后面每一步都要再读一遍。

## 现状:主循环的上下文怎么组装

代码在 `core/agent/`,入口是 `AgentLoop` → `ModelCaller.complete` → `ContextCompressor.compress`。

**请求分区**(见[架构 · 上下文与压缩](architecture.md#7-上下文与压缩)):区 0 系统提示词与工具定义(任务内只在展开一组工具时变);区 1 开局上下文(写一次不改);区 2 历史(只追加);区 3 本步的结果、画面和运行时状态(接在最后一条消息末尾)。完整历史 `history` 只追加、从不改写,发出的是它的副本。

**读屏怎么进历史**:

- `phone_observe` / `phone_list_elements` 的结果是一条工具结果,里面同时有 `elements`(扁平元素表:ref、角色、名字、中心点、边框)和 `tree`(窗口树,带文字、描述、可点等),外加 `currentApp`、`snapshotId`、`screenshotId`。
- 开了 `inlineScreen`(App 里默认开)时,点、滑、输入这类动作成功后,结果里带一个 `screen` 对象(`ScreenSession.withScreen`):第一次或基准对不上时是全量(`full:true`,同样带 `elements` 和 `tree`),否则是相对上一份的差异(`added` / `removed` / `changed` / `treeChanges`,带 `base`)。
- 发了全量时为什么发(0.7.3.7 C6,R3-4:农场里差异只占 6%):`InterfaceUpdate.withReason` 给出是哪一关退回的全量——first(没有基准)、base_not_visible(模型已看不到基准)、chain_limit(连续差异到了上限)、app_changed、window_changed(窗口签名变了)、too_many_changes、tree_too_many_changes——写进运行记录里这次工具结果的 screenFull 字段(`SCREEN_FULL_RECORD`),只进记录、不给模型。先跑一轮看分布,再决定放宽哪一关。
- 主模型能看图时,画面另作一条消息附在后面(带 `screenshotId`,可用 `view_past_screens` 回看)。
- 从录下的请求看,一份全量屏常在几千到一万多 token;一次任务里屏幕占了输入的大头。

**已有的压缩 / 截断**:

- 平时不压:发过的消息原样再发,前缀只增不变(`PrefixStabilityTest` 守着)。
- 整份请求越过触发点才压一次(`ContextLimits`、`UsageMeter`、`AdaptiveTrigger`):闲晃官方模型窗口 25.6 万,触发点在 6.4 万到 12.8 万之间按每步增长自动调,一次压到 2.8 万以下(`HuangerAccount` 的 `COMPACT_*`)。
- 压的时候(`ContextCompressor.compact`,不调模型)从轻到重试:最近 `KEEP_RECENT_STEPS` 次往返之前的旧结果缩短(`HistoryPruner.prune`:界面状态整个换成占位 `OMITTED`,只留结局字段和观察编号;线前最近一份全量屏不裁)→ 把这些往返折成一条「Earlier steps (compressed)」摘要(App 里默认是结构化的 `StepSummary`)→ 只留更少的往返。压完之后照旧只追加,直到再越过触发点。
- 单条结果太大时 `HistoryPruner.shrinkOversized` 兜底;服务商有图片上限时 `limitImages` 从最早的画面换占位。

**缓存标记在哪**:隐式缓存(DeepSeek 一类,闲晃官方主模型)不标,服务端按相同开头复用;显式缓存的兼容接口(千问)在 `OpenAiCompatModel.withCacheMarks` 标两处——系统提示词和最后一条能标的消息;`AnthropicModel` 标系统提示词、最后一个工具和最后一条用户消息。网关对千问模型也按同样两处补标(App 已标过的请求不动)。开了旧屏摘要时两家各多标一处锚点,见下「显式缓存的锚点」。

**结论**:

1. 两次压缩之间,旧屏全量留着;每多一步,之前所有屏再读一遍(命中缓存,按读价)。录下的长任务里,输入 token 呈锯齿:每步涨一屏,到触发点掉回 2 万左右再涨。
2. 压缩那一次改写前缀,之后的命中从系统提示词末尾重新算;但压缩次数少,命中率仍在八成以上。
3. 成本的大头不在「旧屏再读」:隐式缓存下读价只有原价的十分之一,而每步新来的那一屏第一次发出时一定是原价。录下的长任务里,未命中的输入约占输入成本的六到七成。旧屏摘要只能省「再读」那一块(以及压缩重写时的原价部分),省不到新屏。
4. 每份全量屏同时带 `elements` 和 `tree`,两者的文字大量重复。这是另一个更直接的省法(见文末「另一条路」)。
5. 文档与代码的出入:[架构](architecture.md) §7 写「最近 12 轮」「结构化摘要默认关」,代码里主循环用的是 `KEEP_RECENT_STEPS`(4 次往返)、App 默认打开结构化摘要。不在本文改,记在这里。

## 方案:旧屏只留摘要

发出的请求里,只有最近 N 份屏幕原样,更早的换成摘要:

```json
{"ok":true,"changed":true,"effect":{…},
 "earlierScreen":{"note":"An earlier screen, kept only as a summary…","currentApp":"com.android.settings",
           "snapshotId":"p12","screenshotId":11,"text":"隐私 | 广告与隐私 | 个性化广告推荐 | …"}}
```

- 留:在哪个 App / 站点、标题、读屏与截图编号(还能回看)、结局字段和其余短字段、屏上开头一段字(去重,默认 200 字以内)。
- 点了什么不用另记:调用本身在助手消息里,原样保留。
- 去掉:`elements`、`tree`、差异的 `added` / `removed` / `changed`、`visibleText` 这些长结构;线之前的画面换成可回看的占位。
- 留下的第一份是差异时往前补到最近一份全量,否则差异看不懂(和 `ContextCompressor` 的 `selfContained` 同一个道理)。
- 摘要放在 `earlierScreen` 下,不叫 `screen`:换掉的屏不再算「请求里看得见的屏」,下一次动作的差异不会以它为基准(`visibleReads`)。
- 用户的话、照片不动;调用与结果配对不变;完整历史不变。
- 摘要是确定的:同一份屏不论在第几步被换,换出来的字节一样,之后一直不变。

### 对缓存的影响

把第 k 份屏换成摘要,请求在那里和上一次分叉,之后的内容都要按原价重算。

- **滑动窗口(做法 A,每步原地换最旧的那一份)**:留 1 屏时,第 k 步请求 = 第 k−1 步的前缀(到第 k−1 份屏之前)+ 摘要 + 一小段 + 第 k 份屏。和不换相比,每步多出的原价部分只是一条摘要和夹在中间的几百 token,换来的是之后每一步少读一整屏。留 2 屏时,分叉点在倒数第二份屏之前,每步要把一整份全量屏按原价再发一次,反而更贵。
- **分段压缩(做法 B,攒满 M 份才一起换)**:两次换之间只追加,前缀稳定;换的那一步把这 M 份之后的内容整段原价重算。M 越大重算越少,但旧屏在上下文里多留几步。
- **显式缓存**(只有标过的地方能命中):滑动窗口留 1 屏时,分叉点恰好是上一次请求「最后一份屏之前」。只标系统提示词和最后一条消息时,这一处不是断点,命中常常退回更早的断点,省得少。在上一份屏之前多标一个断点就和隐式缓存一样(做法与上限见「显式缓存的锚点」)。回放里两种都算了(explicit、explicit+anchor)。

### 离线回放


token 按 `TokenEstimate` 的粗估,屏幕段与其他段各一个系数,对录下的真实输入最小二乘拟合;缓存按两种语义算:隐式(与任一更早请求的最长相同开头)和显式加锚点(只在系统提示词末尾、整份末尾、最后一份屏之前命中)。价目默认按网关里 `deepseek-v4.1-flash` 忙时(原价 2、命中 0.2、输出 8 元 / 百万 token),可用参数改;闲时价目同比例缩小,百分比不变。


| 运行 | 主模型调用 | 当前命中率 | A 留 1 屏 | A 留 2 屏 | B 留 1 屏、每 4 屏 | B 留 2 屏、每 4 屏 |
|---|---|---|---|---|---|---|
| 短(c8npby) | 19 | 85% | 输入 −29%,成本 −4% | 成本 +22% | 成本 +1% | 成本 +2% |
| 中(k9fvwu) | 47 | 83% | 输入 −49%,成本 −24% | 成本 +11% | 成本 −15% | 成本 −11% |
| 长(klz981) | 68 | 87% | 输入 −50%,成本 −20% | 成本 +22% | 成本 −10% | 成本 +2% |

- 摘要长度不敏感:屏上的字从 0 到 400 字,成本差在两个百分点以内。
- 换价目(闲时、或输出更贵的)不改变排序。
- 「当前」的回放值与录下的真实用量相差在几个百分点以内,口径可信。
- 显式缓存不加锚点时,A 留 1 屏三次运行分别 +5%、−19%、−9%,短任务反而贵;加上锚点后和隐式缓存的结果几乎相同(见下表)。

怎么看:

- 推荐 **A,留 1 屏**:每个长任务都省,命中率掉到七成左右,但读的总量减半,净成本降两成上下;隐式缓存(闲晃官方主模型)直接成立,显式缓存的服务商靠锚点(已实现)拿到同样的结果。
- 留 2 屏两种做法都不划算:每步把倒数第二屏原价重发,抵掉了省下的读。
- B 比 A 少改前缀,但旧屏多留几步,省得少;只在显式缓存又不能加标记时作为退路。
- 离 30% 的目标还差:旧屏摘要只动「再读」,而新屏首次发出的原价是成本的大头。

### 显式缓存的锚点

`ScreenDigest` 在发出的副本上给「线之前最后一条用户消息或工具结果」设 `Message.cacheBreak`(不存盘、完整历史不带)。线是留下的第一份屏(差异屏往前补到的那份全量屏),线之前的内容已是摘要、之后的请求里逐字不变,下一次换屏只改写线之后的部分,所以在这里断开正好能命中。只有一屏、还没换过时也标(标在第一份屏之前),第一次换屏就能命中。

- 千问(`OpenAiCompatModel.withCacheMarks`):系统提示词、锚点、最后一条能标的消息,至多 3 个标记(百炼一次最多 4 个);锚点就是最后一条时不重复标。
- Anthropic(`AnthropicModel.buildMessages`):系统提示词、最后一个工具、最后一条用户消息之外的第四处,正好用满 4 个上限;锚点与最后一条用户消息的最后一块重合时不另标。
- 隐式缓存的适配器不看 `cacheBreak`;开关关时没有锚点,发出的请求和原来逐字相同。
- **网关**:后端 `apps/api/src/modules/model/model.routing.ts` 的 `withCacheMarks` 对千问模型只在请求里还没有 `cache_control` 时补两处;App 选的是自配千问时自己标三处,网关不动,不用配套改。闲晃官方主模型是隐式缓存,网关转给千问时 App 不标、网关只补两处,锚点没有——等官方主模型路由到千问且要开旧屏摘要时,网关要跟着在「最后一条之前、带锚点的那条」上补第三处;锚点在发出的消息里没有可见标记,到时要么 App 对官方模型也按显式标(需网关透传),要么网关自己按 `earlierScreen` 找线。本任务不改网关。

回放(`--modes implicit,explicit,explicit+anchor`,锚点位置与上面的实现一致,忙时价;成本相对各自的「当前」):

| 运行 | 主模型调用 | A 留 1 屏 隐式 | A 留 1 屏 显式(只两处) | A 留 1 屏 显式 + 锚点 | 命中率 隐式 / 显式 + 锚点 |
|---|---|---|---|---|---|
| 短(c8npby) | 19 | 0.355 元,−4% | 0.393 元,+5% | 0.360 元,−3% | 75% / 75% |
| 中(k9fvwu) | 47 | 1.136 元,−24% | 1.229 元,−19% | 1.149 元,−24% | 69% / 68% |
| 长(klz981) | 68 | 1.272 元,−20% | 1.455 元,−9% | 1.278 元,−20% | 74% / 74% |

加锚点后显式缓存的成本与隐式缓存相差在 1.5% 以内,短任务不再变贵。留 2 屏、分段两种做法加锚点后同样贴近隐式缓存,排序不变。

### 实验实现(默认关)

- 开关:`SpeedFlags.screenDigest`,默认关,App 里不显示,只能经评测参数打开(`-e evalFlags screenDigest`,见真机评测)。
- 实现:`ScreenDigest`(纯函数,只改发出的副本),在 `ModelCaller` 里压缩、补回之后作用于要发出的那份消息;压缩看到的仍是完整历史,压缩的状态和锚点不受影响。默认做法是 A 留 1 屏(`ScreenDigest.DEFAULT`),`Policy` 里也能选分段。
- 摘要里给模型的说明在 `feedback/loop.md` 的 `screen_digest`。
- 单测 `ScreenDigestTest`:只留最近一屏、差异往前补全量、同一份屏的摘要不随后续步骤变、分段只在攒满时换、锚点位置与锚点之前逐字不变、开关关时发出的请求和原来逐字相同;`OpenAiCompatModelTest`、`AnthropicModelTest` 查锚点标在哪、标记总数不超上限。

## 评测计划

回放回答不了「模型看了摘要会不会走歪、多走几步」,要按真实任务比。

**对比**:同一台机器、同一模型、同一批题,`evalFlags` 分别是现在 App 的默认开关组合(`FeatureFlags` 的升级表决定,写全,`evalFlags` 不和已存的设置合并)与它加上 `screenDigest`(新装 App 的默认是 `inlineScreen,batchSteps,adaptiveVision,parallelTasks,structuredCompaction`,实验组再加 `screenDigest`);交替跑(ABAB),免得时段(峰谷价)和 App 状态偏向一边。

**题目**:

- `eval/tasks/read/system` 的调优池(`-e evalSplit tune`):设置里翻长列表的查信息,最接近起因;
- `eval/tasks/write` 的调优池:要来回点的写操作,检验看不到旧屏会不会重复操作或找不回入口;
- 路书铺量里的设置类案例(联想平板 S 组,含「关个性化广告」):真实长列表。改设置的题跑完照铺量脚本的还原步骤恢复。
- 保留池只在决定转正时跑一次。

**次数**:每题每组 3 次(模型有随机性,单次差异不说明问题)。

**指标**(`scores.jsonl`、`metrics.json` 里都有,按题号配对比):办成率、假成功、步数(模型调用次数)、输入 token、缓存命中、按价目折算的成本(`-e evalPriceIn/Out/Cached`)、用时;另看 `view_past_screens` 和重复读屏的次数,判断模型是不是因为看不到旧屏多读了。

**通过标准**:

- 办成率不降超过 5 个百分点,假成功不多于基线;
- 步数中位数涨幅不超过 10%;
- 按缓存折算后的成本中位数降 15% 以上算有效(回放的估计在 5% 到 25%;起初定的 30% 单靠这一项达不到,见上);
- 缓存命中率**不作门槛**:这项改动就是拿命中率换读的总量。发版回归(`EvalReport.regression`)已改成看按缓存折算的输入成本涨幅(每题配对算,取各题的中位数),命中率只列不判(见真机评测 · 发版回归)。

**调用量**:每次运行的主模型调用十几到几十次,加上核查、结局判定等旁路调用;回放里每次运行 0.3 到 1.6 元(忙时价,点数另按网关倍率)。总量 = 题数 × 2 组 × 3 次 × 每次成本。跑之前由用户定题数和预算。

### 真机评测怎么跑

在同一台手机上、装好 debug 包和测试包(包名 `xianhuang.mobile.dev`),先用 `LiveRunTest#configureProvider` 配好主模型(闲晃官方主模型;要评显式缓存再换千问另跑一遍)。两组开关(`evalFlags` 写全,不和已存的设置合并):

- 基线 `B`:`inlineScreen,batchSteps,adaptiveVision,parallelTasks,structuredCompaction`
- 实验 `D`:`inlineScreen,batchSteps,adaptiveVision,parallelTasks,structuredCompaction,screenDigest`

每题每组 3 遍,按 B1 D1 B2 D2 B3 D3 交替,每遍用新的运行名;每个题集一轮(下例是 `read/system`,`write` 同样跑一轮,把 `evalSet` 换成 `write`、运行名前缀换成 `sd-write`)。价目按网关忙时 `deepseek-v4.1-flash`(元 / 百万 token):

```sh
DEV=<设备序列号>; SET=read/system; NAME=sd-sys
B=inlineScreen,batchSteps,adaptiveVision,parallelTasks,structuredCompaction
D=$B,screenDigest
for i in 1 2 3; do
  for g in B D; do
    if [ $g = B ]; then F=$B; else F=$D; fi
    adb -s $DEV shell am instrument -w \
      -e class ai.xianhuang.agent.eval.EvalRunTest \
      -e evalRun $NAME-$g$i -e evalSet $SET -e evalSplit tune \
      -e evalFlags $F \
      -e evalPriceIn 2 -e evalPriceOut 8 -e evalPriceCached 0.2 \
      xianhuang.mobile.dev.test/androidx.test.runner.AndroidJUnitRunner
  done
done
```

单跑一遍(复制即用,改设备、运行名和组):

```sh
adb -s <设备序列号> shell am instrument -w -e class ai.xianhuang.agent.eval.EvalRunTest -e evalRun sd-sys-D1 -e evalSet read/system -e evalSplit tune -e evalFlags inlineScreen,batchSteps,adaptiveVision,parallelTasks,structuredCompaction,screenDigest -e evalPriceIn 2 -e evalPriceOut 8 -e evalPriceCached 0.2 xianhuang.mobile.dev.test/androidx.test.runner.AndroidJUnitRunner
```

- 写类题(`write`)要评测里接上确认关卡的自动拒绝才跑,没接上会全部记为跳过;改设置的题跑完照铺量脚本的还原步骤恢复。路书铺量的设置类案例(联想平板 S 组)按铺量脚本跑,开关同上两组。
- 结果拉回来:`adb -s $DEV pull /sdcard/Android/data/xianhuang.mobile.dev/files/eval/<运行名> <本机目录>`。
- 判定(按题号配对,每题取 3 遍的中位数,再取各题中位数):办成率不降超过 5 个百分点、假成功不比基线多、步数(`steps`)中位数涨幅不超过 10%、按缓存折算的成本中位数降 15% 以上。成本一项可直接用发版回归的门槛算,把允许的涨幅设成 −15%(即要求至少降 15%),逐遍配对跑(B1 对 D1、B2 对 D2、B3 对 D3),三遍都通过才算:

```sh
HUANGER_EVAL_BASE=<本机目录>/sd-sys-B1 HUANGER_EVAL_NEW=<本机目录>/sd-sys-D1 HUANGER_EVAL_MAX_COST_RISE=-0.15 \
  ./gradlew :core:test --tests '*EvalRegressionTest*' --rerun
```

  步数和 `view_past_screens` / 重复读屏次数不在这个门槛里,看 `summary.md` 与 `metrics.json` 人工比。
- 达标后才把 `screenDigest` 加进 `FeatureFlags` 的默认升级表;在此之前保持默认关。

## 另一条路:新屏瘦身

每份全量屏同时发 `elements` 和 `tree`。手边的记录里,屏幕段的字节约六成在 `elements`、三成在(被截断后的)`tree`,而两边的文字大部分重复。只发一份(比如树里带 ref,不再单列扁平元素表),或不可点、没有字的节点不发边框,能直接降低每一屏首次发出的原价部分——这是成本的大头,旧屏摘要碰不到。它改变模型看到的结构,影响面比旧屏摘要大,要单独设计和评测;建议排在本项之后。

### 实验实现:新屏瘦身(`screenSlim`,默认关)

- rb4(B 对 B+screenDigest,联想/小米,各 3 遍)没达标:write 成本中位 −17% 但合计 −2%,read/system −2%/−11%,假成功两边各有升降。所以 `screenDigest` 保持默认关,改试这一条。
- 做法:手机读屏有窗口树时,全量屏(`phone_observe`、动作结果里 `screen.full`)的 `elements` 每项只留 `ref` 和 `center`,附 `elementsFormat` 一句说明;角色、文字、资源 ID 只在 `tree` 里同一 `ref` 的节点上出现。差异屏(`added`/`changed`)不变——它本来就小,还要按名字比出改了什么。网页(没有窗口树)不变。
- 运行时自用的完整元素表不受影响:防卡住守卫按 `screenElements`(完整表)比画面。
- 开关:`SpeedFlags.screenSlim`,评测用 `-e evalFlags …,screenSlim` 打开。判定口径同上「通过标准」;两组是 App 默认组合 B 与 B+screenSlim,各 3 遍交替。达标才进 `FeatureFlags` 默认升级表,否则保持默认关。
