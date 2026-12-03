# API Key 请求头校验

> 粘贴进来的 API Key 含换行、中文、emoji 等放不进 HTTP 请求头的字符时，输入即提示、不让保存、不发请求，App 不闪退，日志里不带 Key 原文。

## 行为

- 输入（粘贴或逐字改）时：零宽字符、BOM、双向控制符这类看不见的直接去掉，剩下的照常当 Key 用（提示「已去掉看不见的字符」）。
- 换行（`\n`、`\r`）和其它放不进请求头的字符原样留下、立即标红；「测试并保存」「不测试直接保存」都不可用，也不发请求、不存。
- 已保存的服务商改 Key 时同样拒绝非法字符。
- 有清空按钮；清空后提示消失、保存不可用。
- 发请求时，头值非法抛 `ModelError.IllegalHeader`（只带头名），不让 OkHttp 抛带原文的非法参数异常。

## 复现步骤

1. 设置 › 模型 › 添加服务商，在 Key 输入框粘贴一段带换行或中文的文本。
2. 期望：输入框下立即提示，按钮灰掉；回归时点保存后 App 闪退（OkHttp 在构造请求时抛异常，网络 try/catch 罩不住）。

## 边界条件

- 合法字符 = 制表符和 U+0020..U+007E（OkHttp 4.12 `Headers.checkValue`）；查的是整段头值（含 `Bearer ` 前缀）。
- Key 中间的普通空格、制表符合法，照旧拿去问服务商；首尾空白由保存时 `trim()` 处理。
- 非法字符不替用户改掉（换行可能是粘贴错了两段），只提示。
- 列模型失败的异常信息里不出现 Key 原文。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/model/ApiKeyTextTest.kt#newlinesStayAndAreIllegal` — 换行留下且非法。
- `core/src/test/kotlin/ai/xianhuang/agent/core/model/ApiKeyTextTest.kt#stripsZeroWidthAndBomWithoutTouchingTheKey` — 去零宽 / BOM。
- `core/src/test/kotlin/ai/xianhuang/agent/core/model/ApiKeyTextTest.kt#newlineStaysIllegalEvenWhenInvisibleCharactersAreStripped` — 同时有两种时仍判非法。
- `core/src/test/kotlin/ai/xianhuang/agent/core/model/ApiKeyTextTest.kt#spacesAndTabsStayAndCanGoInAHeader` — 空格、制表符合法。
- `core/src/test/kotlin/ai/xianhuang/agent/core/model/OpenAiCompatModelTest.kt#illegalApiKeyFailsBeforeAnyRequest` — 请求前就报 `IllegalHeader`。
- `app/src/test/java/ai/xianhuang/agent/ui/ModelSetupViewModelTest.kt#newlineInTheKeyIsRejectedAndNotSaved` — 界面拒绝且不存。
- `app/src/test/java/ai/xianhuang/agent/ui/ModelSetupViewModelTest.kt#crlfInTheKeyIsRejectedAndDoesNotCrash` — `\r\n` 不崩。
- `app/src/test/java/ai/xianhuang/agent/ui/ModelSetupViewModelTest.kt#clearingTheKeyDropsHintsAndLeavesSaveDisabled` — 清空。
- `app/src/test/java/ai/xianhuang/agent/ui/ModelSetupViewModelTest.kt#changeKeyRefusesNewlinesAndIllegalCharacters` — 改 Key 同样拒绝。
- `app/src/test/java/ai/xianhuang/agent/ui/ModelSetupViewModelTest.kt#listingExceptionDoesNotCrashAndHidesTheHeaderValue` — 异常不带原文。
- 待补：Anthropic、Gemini 两个模型类没有「非法 Key 请求前失败」的对应用例（只有 OpenAI 兼容的）；语音转写（`Transcriber`）也用了 `headerOrReject`，没有用例。

## 相关提交与 issue

- `7e53ad1e8` API Key 含换行 / 中文等放不进请求头的字符时不再闪退（上游 #660）。

## 改动前必读

- 改 `core/model/ApiKeyText.kt`、各模型类拼请求头的地方（`ClientHeaders`、`AnthropicModel`、`GeminiModel`、`OpenAiCompatModel`）、`app/ui/ModelSetupViewModel.kt`、`app/voice/Transcriber.kt` 之前读这份。
- 新加一个会把用户输入放进请求头的地方，必须走 `headerOrReject`。
- 知会：模型接入负责人。
