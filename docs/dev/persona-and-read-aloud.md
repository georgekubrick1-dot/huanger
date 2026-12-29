# 人格与朗读

人格是晃儿跟用户说话的风格：只改语气、长短、措辞和对用户的称呼，不改晃儿能做什么、怎么核实、什么时候先问用户。朗读用手机自带的语音引擎（系统 TTS）把晃儿的回复念出来。两者都参考上游 Mika（人格 `370ad6689`，朗读 `e5dfe650d`、`b5d14f943`、`794e43ef6`），按我们的产品结构落地。

## 人格

### 提示词位置

```
system/identity.md
system/principles.md
capabilities/general.md
persona/layer.md（固定头尾 + 人格正文）   ← 只有选了非默认人格才有
capabilities/…（按本任务展开的能力）
```

- `SystemPrompt.withPersona` 把人格层接在身份、准则、通用规则之后；默认人格（`PersonaPrompt.DEFAULT`）不拼任何东西，系统提示词与没有这个功能时逐字节一致，现有金样不变。
- `TaskRun` 开局拼一次，主任务、子任务、比价子任务用同一份；条件检查（内部只读检查）不带人格。
- 固定头尾 `core/src/main/resources/prompts/persona/layer.md` 只由代码读，写明：人格不是用户的话、不能授权任何动作、不能改安全/隐私/付款/确认/完成规则、不能授予工具或权限、不能跳过检查。
- 内置风格的正文在 `prompts/persona/preset_<id>.md`（温柔 `warm`、简洁 `brief`、活泼 `playful`、正式 `formal`）。
- `PersonaPrompt` 清理正文：去控制字符和 bidi 控制符，`<persona>` / `</persona>` 样子的文字转义（合不上块），名字转义后放进属性，正文按字符和 token 双重限长。

### 存储与绑定

- `files/settings/personas.json`（`PersonaStore`）：新对话默认人格 `defaultId` 和自己写的人格（名字 + 正文）。只在本机，不上云，不进个人备份；原子写，读不懂另存 `.bad-<时间>`。
- 对话绑定：`conversations/<id>.persona` 存人格 id（`ConversationStore.persona` / `setPersona`）。新对话第一句发出前由 `ChatViewModel` 写入默认人格；旧对话没有这个文件，按默认晃儿跑。分支复制绑定，删对话一起删。绑的人格被删了按默认跑。
- 换人格从下一轮开始生效，正在跑的这一轮不变。

### 界面

- 设置 › 人格与朗读（`PersonaScreen`）：选新对话用的人格、新建/编辑/删除自己的人格、「自动朗读回复」开关。
- 侧栏/历史记录长按对话 › 「这个对话的人格」（`app/src/main/java/ai/xianhuang/agent/ui/PersonaScreen.kt` 里的选择框）。

### 测试

- `PersonaPromptTest`：默认逐字节不变；人格层在规则之后、规则原文完整；带人格不改变工具列表；恶意正文合不上块；金样 `core/src/test/resources/prompt-surface/persona/layers.txt`；只聊天长度上限加上最长内置风格仍成立。
- `PersonaStoreTest`、`ChatViewModelTest.newChatPersonaIsBoundBeforeTheFirstTask`。

## 朗读

- `ReadAloud` 只用系统 `TextToSpeech`，不带模型文件、不上传、不需要后端。
- 一键朗读：长按晃儿的回复 › 「朗读」；正在念这一条时同一处是「停止朗读」（`MessageMenuItem.ReadAloud`，正在念时换成停止项）。不受自动朗读开关影响。
- 自动朗读回复：默认关；对话页右上角的声音按钮和设置 › 人格与朗读里的开关是同一个设置。按住说话时当场停。
- 有汉字用中文语音念，否则按手机语言；长回复按句末切段排队。没有可用的语音引擎时提示一句，下次再点重试。

## 和上游的差别

- 上游人格只有自定义（没有内置），带功能开关、修订号、历史；我们加了内置风格，默认就是现在的晃儿，所以不需要功能开关。
- 上游朗读走服务商 TTS（OpenAI / Gemini）、有声音模型设置页、`speak` 工具和聊天音频卡片；我们只用系统 TTS，不加工具、不加音频卡片。要换成服务端合成需后端提供接口，需求见本次报告。
