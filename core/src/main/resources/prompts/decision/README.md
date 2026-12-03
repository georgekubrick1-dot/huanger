# prompts/decision/:决策模型的问题

决策模型(System One,见 `docs/dev/decision-model.md`)只在给定选项里选、给出概率,不生成文字。
发给它的问题里固定的文字(说明、选项描述)放在这里,一个问题一份 `<名字>.md`,经 `core.decision.DecisionPrompts` 读成
`DecisionQuestion`;代码里不写成字符串。

## 格式

和 `feedback/` 一样:开头可以有一段 `<!-- 说明 -->`,每条以单独一行 `## 键` 开头,下面到下一条之前是原文。

| 键 | 含义 |
|---|---|
| `scenario` | 「state 写法」的场景说明:经 `DecisionPrompts.state` 放进请求 state 的第一个字段 `scenario`,后面跟这次的结构化材料 |
| `instructions` | 必有:要判断什么(state 写法时只写一句短问句) |
| `candidate` | 选项随每次请求变时(候选路书、候选路线)每个候选选项的描述模板,经 `DecisionPrompts.candidates` 生成,排在固定的 `option.*` 前面 |
| `option.<选项名>` | 选择题的一个选项(选项名就是回答里的 `choice`,只用小写字母、数字、`_`),按文件里的先后,至少两个 |
| `yes`、`no` | 是否题:两边各算什么(可不写) |
| `level.0`、`level.1`… | 打分题的各级,低→高,从 0 连续编号,至少两级 |

有 `option.*` 的是选择题,有 `level.*` 的是打分题,都没有的是是否题。`{{占位符}}` 由调用方填,漏填直接报错。

## 写法

- 用 state 写法:场景说明写在 `scenario`,`instructions` 只写短问句,每次的材料按字段放进 state。离线测评里这样比把场景写进
  instructions 准得多(消息分流 100% 对 58%,挑路书 90.9% 对 72.7%)。
- 有离线题集的(rb-0610-dm-eval 分支 eval/decision/ 里同名的 role)scenario、instructions、选项描述和题集逐字一致,改一边就改另一边。
- 用英文写说明和描述(决策模型按英文调过);要逐字匹配的界面文字用「」原样引。
- 选项描述写判别标准,不写例子堆砌;选项之间互斥。
- 不放每次会变的内容(屏上的字、用户的话):那些放进请求的 `state`。
- `DecisionPromptsTest` 会逐份读一遍这里的问题文件(键名、选项名合规);新增问题时补一个用到它的单测。
