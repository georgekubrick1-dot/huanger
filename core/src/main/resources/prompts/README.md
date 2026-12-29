# prompts/:随 App 发布的提示词

模型看到的固定文字都在这里,代码里不再写成字符串;统一经 `core.prompt.Prompts` / `core.prompt.Feedback` 读取。
文字里的 `{{名字}}` 由读取它的代码填(上限、可选值、屏上的名字等),漏填直接报错。

## 分层

| 目录 | 是什么 | 进哪里 | 谁读 |
|---|---|---|---|
| `system/identity.md` | P0 身份与姿态:替用户办事、在用户授权内、先看后做、不装、不知道就说 | 系统提示词开头 | `SystemPrompt.identity()` |
| `system/principles.md` | P1 通用准则:谁的话算数、怎么办任务、凭依据回答、遇到障碍、找东西、安全;对所有屏、所有能力都成立 | 紧接身份 | `SystemPrompt.identity()` |
| `system/models.md` | 当前用的模型:各用途的模型名和服务商(不含 Key、私有地址);只在用户用自己配的服务商时有,全用闲晃官方模型时不拼 | 身份、准则(及人格)之后 | `ModelsInUse.note()`、`SystemPrompt.withModels()` |
| `capabilities/` | P2 能力说明,每种能力一段;`general.md` 是通用工具(报失败、追问、确认)和任务怎么结束的总规则,通用工具一直都在,所以总是拼在准则之后;`groups.md` 说几组工具从哪个入口进(只列本任务给了入口的);`handover.md` 是有屏的组展开后才有的交给用户、下单发送前的核对;手机、网页、沙箱各段只在那一组展开后才拼;`app-access.md` 是应用访问的规则,只在用户禁用了 App 时接在手机一段后面 | 系统提示词 | `SystemPrompt.assemble()` |
| `persona/` | 人格层:`layer.md` 固定头尾(人格只管语气和称呼、不能授权、不能改规则)和内置风格 `preset_<id>.md`;选了非默认人格时接在 general 之后,默认人格不拼 | 系统提示词 | `PersonaPrompt`、`SystemPrompt.withPersona()` |
| `tools/` | P3 每个工具一份说明(工具定义里的 description):怎么用、参数、结果怎么处理;几个工具共用一份模板时在工具里写明 `promptFile` | 工具定义 | 工具自己 |
| `entries/` | 入口工具在它那一组收着时的短说明(一两句:做什么、调用后还会有哪些工具);展开后换回 `tools/` 的全文,参数不变 | 工具定义 | `ToolRegistry` |
| `catalog/` | 少用工具在 load_tools 目录里的专用一句话摘要(可选,≤100 字符的完整句);没有时取说明第一句、按词边界截 | load_tools 目录 | `ToolRegistry` |
| `feedback/` | 工具结果和主循环给模型的反馈:提示、错误说明(`failure.<错误码>`)、提醒、参考资料的来源标签;每条一个键 | 工具结果、上下文消息 | 工具、`AgentLoop` |
| `child/` | 子任务的系统提示:多副屏比价 `comparison.md`、同时办 `parallel.md`(F5 B3 从 feedback 挪来)、数字核算 `numeric.md` 与其工具说明 `calculate.md`;大小计入 sizes 金样 | 子任务的系统提示词 | `PhoneComparisonRequest.goal()`、`NumericAgent` |
| `checks/` | 核对时随材料一起发的问法:结果核对 `results.md`、`partial-results.md`,看屏判分近看 `closer-look.md`、读不懂再问一次时补的 `judge-again.md` | 各核对请求的用户消息 | `GoalTracker`、`RunJudge` |
| `roles/` | 内部角色的提示词:核查、描述屏幕、定位、记忆提取、路线匹配、技能草稿、App 知识补充、交出回答后的结局判定 | 各角色自己的请求 | 各角色 |

App、站点知识和技能不在这里,见 `knowledge/`、`skills/`。

## 放哪里

- 越往上越通用、越中立:system/ 不提具体工具、App 或技术;只对某种能力成立的写进那段能力说明。
- 和某个工具绑在一起的话(怎么用、参数含义、结果怎么处理)写进 `tools/<工具>.md`,不要写进 system/。
- 只在有某种能力时才成立的规则写进 `capabilities/<能力>.md`,和那组工具同一个开关。
  段落里有一行要用到别的能力的工具时,行首写 `<!-- needs: 工具名 -->`:那个工具提供了才留下这一行。
  `capabilities/general.md` 同样适用(主循环开局按本任务的工具列表筛,`ToolDispatcher.gate`);中途展开一组时补发的段落外面包一层 `feedback/loop.md` 的 `tools_opened_rules`。
- `system/` 不点任何工具名(由测试检查;tap、back 这类本身是英文词的不算)。
- 工具结果里的说明文字写进 `feedback/tools.md`,主循环自己发的写进 `feedback/loop.md`;键在两个文件里唯一,每个键都要有代码在用。
- `feedback/*.md` 只许写事实:发生了什么、没发生什么、状态、原因、数值、字段含义。行为规则放到别处:
  要强制的写成执行层门禁;做法写进技能(`skills/`);跨能力通用的写进系统提示词,而且要等量删掉别处的内容。
  `tools/` 只讲做什么、参数、结果字段、前提。
- 新增或改写的键必须过指令检查(`PromptDirectiveLintTest`):祈使句首(do not、never、always、use、call、ask…)、
  情态词(must、should、only if/when)、协议句和中文禁令(不要、必须、禁止…)一律算指令;`tools/` 只查强指令(do not、never、always、must)。
  命中的句子要逐字登记在 `core/src/test/resources/prompt-surface/directive-allowlist.tsv`(键、句子、理由、负责人 + 下线条件);
  白名单条目数和字节数记在同目录 `directive-baseline.txt`,只许减不许增,要加必须附 ADR 编号并在同一提交删掉等量旧条目;
  句子删了白名单也要删,`feedback/` 总字节数不得超过基线上限。
- 每条反馈自成一体:首尾不留空白,代码不拿它和别的字拼(`+` 或字符串模板);要组合就在模板里写好分隔,用 `{{占位符}}` 把另一条填进去。
- 一个任务内系统提示词只在展开一组工具时变(缓存因此每组至多失效一次);每轮会变的东西(步数、时间、在哪个 App)不进这里的固定文字。

## 格式

- `tools/`、`system/`、`capabilities/`、`roles/`:一个文件就是一段原文,读取时去掉首尾空白。
- `feedback/*.md`:开头可以有一段 `<!-- 说明 -->`;每条以单独一行 `## 键` 开头(键只用小写字母、数字、`_`、`.`),
  下面到下一条之前是原文,可以多行,首尾空行不算(所以分隔用的换行要写在模板中间)。

## 用哪种语言写

骨架用英文,内容按场景定。每个段落固定一种语言,一句话里不中英混写。

- **英文**:工具名、参数名、JSON schema、枚举值、frontmatter 键、`## 键`、错误码、`{{占位符}}`(已上线的名字不改,改名走 `LegacyNames`);
  system/、capabilities/、tools/、entries/、feedback/ 的全部文字;只输出结构化结果的角色(locate、describe、intent_gate、task_spec、
  outcome_judge、run_judge、goal_judge、topic_shift、message_route、app_classifier、conversation_title、stop_summary、user_screen、message_react)。
- **中文**:输出本身就是中文内容的角色(memory_extract、skill_draft、app_knowledge、playway_match、verifier,以及网关的语音整理);
  `knowledge/`、场景技能的正文;中文示例。英文段落里要举中文例子时,例子单独成段(列表或「Example reply (Chinese):」后面)。
- **给轻量模型的例句不能是一句能整句抄走的成品**:它会把例句原样写进不相干的题(0.7.3.20 真机:问「有几张券能用」,完成标准里
  多出规则例句里的「上月分数」)。要求写成规则,例句只写正面、东西用 X 代替,不带具体字段。
- **英文段落里可以出现的中文**:原样引用的界面文字(用「」括起来)、品牌名闲晃 / 晃儿、包名、需要逐字匹配的用户原话。
- **称呼**:App 叫闲晃,Agent 跟用户说话时自称晃儿。英文骨架第一次写 `晃儿 (Huanger)`、`闲晃 (Xianhuang)`,后面只写 `晃儿` / `闲晃`;
  不单独写 Xianhuang、Huanger(真实存在的名字除外:目录 `Download/Xianhuang`、包名、代码标识符)。
- **回复语言**:默认简体中文;用户最新一句明显是别的语言时跟随;没有用户原话的运行(定时、触发器)按运行时状态给出的界面语言(`FallbackLanguage`)。
- **术语统一**:tool / 工具、skill / 技能、hand over / 交给用户、闲晃's screen / 闲晃的副屏、payment identity check / 支付验证;同一概念通篇一个词。
- **技能触发词**(`terms`):以中文口语为主,每份场景技能至少 6 个(正式说法、口语、常见缩写);英文只写用户真会打的(品牌、英文 App 名)。

## 大小

各层字节数写在金样 `core/src/test/resources/prompt-surface/sizes.txt`,增长出现在提交差异里。硬上限(字符,`PromptLayoutTest.lengthLimits` 守着):

| 对象 | 上限 |
|---|---|
| 运行环境说明(副本 `core/src/test/resources/prompt-surface/environment.md`) | 1,500 |
| 环境说明 + 全部能力展开的系统提示词 | 16,000 |
| 环境说明 + 只聊天(身份、准则、通用) | 7,000 |
| 人格层(固定头尾 + 最长内置风格) / 只聊天 + 人格 | 1,000 / 7,600 |
| 单份工具说明 / 入口短说明 | 2,400 / 450 |

加内容前先看能不能删掉旧的;明显变大时在提交里说明为什么。环境说明只写事实,不列工具名、不重复能力段;
正本是后端仓库 `后端仓库/apps/api/prompts/huanger-environment.md`(旧网关 `gateway/` 在本线已退役、不再同步),
本仓库的副本只给长度测试用,两边一起改。

## 角色与网关

后端(`/v1/huanger/llm`)按请求头 `X-Huanger-Role`(值为 `Prompts.ROLES` 里的角色名,locate 的复看是 `locate_confirm`)选模型,不再靠提示词开头认场景,
所以改写角色提示词不用同步网关。新增角色时把它加进 `Prompts.ROLES`,需要专用模型的再加进后端仓库的角色表(照旧网关 `ROLE_SCENES`)。
纯数据数字子任务例外使用 `numeric`：客户端仅在系统提示恰为 `child/numeric.md` 且唯一工具为 `calculate_numbers` 时声明；后端同样核验工具边界，使用轻量模型且不追加主 Agent 运行环境。普通带工具请求仍走主 Agent，不能凭角色头获得手机或网页能力。

## 改了之后

模型看到的全部文字有金样:`core/src/test/resources/prompt-surface/`(系统提示词、工具定义、反馈、角色)和
`loop-snapshots/`(假模型回放的消息序列)。有意的改动用 `./gradlew :core:test -PupdateSnapshots` 重新生成,
在提交里一起审;改动会影响模型行为的,先跑评测对比。运行记录里的 `prompt_version` 是本任务系统提示词加工具定义的摘要,
对比评测结果时据此区分提示词版本。

## 工具名

- 手机、网页各一套屏幕工具(`phone_*`、`web_*`,动词与参数一样);同名动词共用 `tools/<动词>.md` 模板,模板里的 `{{动词}}` 换成本套的工具名;
  某块屏要自己的说明时写 `tools/<屏>_<动词>.md`。
- `capabilities/general.md` 不点名任何能力的工具(由测试检查);「选哪条渠道」写在 `channels.md`,只在有两块以上的屏时拼进去。
- 知识、技能、提示词里提到的工具名都必须是现在登记的(由测试检查)。改名前的旧名由 `LegacyNames` 按规则换成新名,
  只用于读旧东西(存下的路线、运行记录、个人技能与做法),模型调用旧名时只提示新名、不替它执行。
