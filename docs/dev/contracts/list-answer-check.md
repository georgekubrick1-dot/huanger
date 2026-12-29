# 列表类答复交出前核对条目

> 一句话：用户要一串条目时，答复列出的条数要和它写的总数、用户要的个数对得上；对不上让模型改一次，不拖住任务。

## 行为

- 用户在只读任务里要「有哪些、分别是什么」「前三名」「挑三个」时，答复交出之前数一遍条目。
- 答复列出的条数和它自己写的总数、用户要的个数不一致，模型会收到差在哪，可以补读或改写。
- 要全部的列表里，同一条编了两个号、总数也跟着多算了，模型会收到是哪两条，自己核对是重复还是真有两条。
- 一次任务最多退回一次，第二次的答复照常交给用户。
- 被退回的那段文字先不发给用户，改好的答复交出后不留下来。

## 复现步骤

1. 在有收藏的 App 里问「我收藏了哪些店」，或「按价格从低到高挑三个」。
2. 看运行记录：对得上是 `list_checked`，退回是 `list_mismatch`，后面写着哪里对不上。
3. 期望答复里的总数等于列出的条数。回归时看到的是「一共 9 家」下面只有 8 条。

## 边界条件

- 只有目标说明的 `list` 写成 `all`、`first N`、`pick N` 的只读任务才核对。单个值、只要一个的查询、闲聊、讨论不核对。
- 只问数量的（「有几张券能用」「关注了多少个」「一共发过几篇」）从 0.7.3.20 起写 `count`，算单个值、不核对：以前写 `all`，主模型会去把条目逐个列出来（48 张券抄到步数用完）。这一类要单独给一个选项，放在 `no` 的「其他」里时轻量模型仍选 `all`。问数量又要逐项说明的（「几个订单在等收货，分别是什么」）照旧是 `all`。
- `list` 每次必写。做成可选时轻量模型会漏写，核对就从不触发。
- N 只认用户原话里出现过的数，模型补的数按 `all` 算。
- 不调模型。让模型对照原文判漏项和顺序误退太多（ADR 0083），重新加之前要先量误退。
- 要动手办事的任务归办成核对（ADR 0076）管，不在这里再核对一次。
- 走结果核对（`check_results`）的任务、用户插话后还没做新动作的回复、用户拒绝过的任务不核对。
- 要前 N 个时，列完 N 个又附带后面几名的不算对不上；自己说「三台」却列了四条的才算。
- 数编了号的条目，并列名次各算一条；后半段改用顶格的「-」列、加上就够数的不算对不上。缩进在一条下面的「-」是这一条的说明，不算条目。
- 整份答复没编号时数表格：去掉表头，一行一条；第一格相同的几行合成一样、横着一样一列的对比表按列数，哪种数法对得上都算对。没编号的「-」不数，它多半是一条里的几项说明。答复自己说明只列了其中几条（「共 40 件，先列前 5 件」「只找到 2 件」）不算对不上。
- 只写了标点的一条（「9. ……」、一行全是「……」的表格）是没列出来，不算一条；写着字、数字或表情的都算。
- 重复只认整条相同，或名字相同而其中一条没有说明；同名但说明不同的（同款不同价、同名的两张券）是两条。总数没把它多算、没写总数的不查。
- 顺序错、漏项、数量刚好对得上的推荐混入不在承诺之内。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#totalThatDisagreesWithTheListedEntriesIsFound` — 总数和条数。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#sayingHowManyAreListedIsNotAMismatch` — 说明只列一部分的不算。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#linesIndentedUnderAnEntryAreItsDetails` — 缩进的说明不算条目。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#rowsOfAnUnnumberedTableAreCounted` — 没编号的表格。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#anEntryWithoutWordsIsNotAnEntry` — 只有省略号的不算一条。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#oneEntryListedTwiceIsFound` — 同一条列了两遍。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#askedNumberIsCompared` — 要几个和列几个。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#mismatchBouncesOnceThenPasses` — 最多退回一次。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#specCarriesTheKindOfList` — 目标说明的写法、N 只认原话。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/ListAnswerGuardTest.kt#otherTasksAreNotChecked` — 别的任务不核对。
- 目标说明标 `list` 准不准没有自动测试，改 `roles/task_spec.md` 后要在测试服或真机上量。

## 相关提交与 issue

- 0.7.3.20 `fix(prompts): 任务说明里只要一个数的不当成列表` — 只问数量的不再逐项列。
- 0.7.3.16 `feat(core): 列表类答复交出前核对条目` — 7 道列表题的归因见 [ADR 0083](../../decisions/0083-列表类答复交出前核对条目.md)。

- 0.7.3.20 `fix(loop): 数条数时认没编号的表格,缩进的说明不当条目` — 两天 1063 份答复上的量法和结果见 ADR 0083 的补记。
- 0.7.3.20 `fix(loop): 只有省略号的一条不算列出了一条` — 真机 f6-s23/s4-ele-15 写「一共 9 家」，第 9 条是「……」，没拦住。

## 改动前必读

- 改 `ListAnswerGuard`、`AgentLoopAnswerGuards` 的交出顺序、`TaskSpec.list` 之前读这份合同和 ADR 0076、0083。
- 改条数核对的写法后，用 `ListAnswerOffline` 在历史答复上重新量命中和误标。
