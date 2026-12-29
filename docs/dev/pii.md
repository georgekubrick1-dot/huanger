# 本机去隐私（Pii）

固定格式的敏感信息——号码、证件、卡号、Key、一次性码这类——在本机用正则加校验位认出来，不调模型、不联网，几乎不占体积。
实现在 `core/src/main/kotlin/ai/xianhuang/agent/core/privacy/Pii.kt`，测试在 `core/src/test/kotlin/ai/xianhuang/agent/core/privacy/PiiTest.kt`。

人名、地址、群名这类没有固定格式的内容不归它管：路书里由 `PrivacyRules` 的槽位规则和私有片段比对处理，记忆里靠提示词和用户过目；别人的号码、邮箱、住址不自动进记忆由 `ThirdPartyContact` 管（号码、邮箱经 `Pii.find` 认出，是不是别人的按关系词、称呼判断）。

## 类别与校验

| 类别 | 认法 | 校验 / 防误报 |
| --- | --- | --- |
| `PHONE_CN` | `1[3-9]` 开头 11 位；可带 `+86`/`0086`/`86 ` 前缀，可写成 3-4-4 分组 | 前后不挨数字（更长的数字串里的一段不算） |
| `ID_CN` | 18 位身份证；15 位老身份证要调用方传 `id15 = true` | ISO 7064 MOD 11-2 校验位、出生日期是 1900 年起到今天的真实日期、地区码首位 1–8 |
| `BANK_CARD` | 13–19 位数字，可用单个空格或连字符分组 | Luhn；首位 2–6 或 9（1 开头的毫秒时间戳、订单号碰巧过 Luhn 也不算）；不全是同一个数字；前后不挨数字 |
| `EMAIL` | 常见邮箱形状 | 与服务端同一条 |
| `API_KEY` | sk-、AIza、AQ.、gh[pousr]_、github_pat_、AKIA / ASIA、xox?-、glpat- 开头 | 各前缀后的最短长度 |
| `BEARER` | `Bearer <令牌>` | 只遮令牌，`Bearer` 这个词留着 |
| `JWT` | `eyJ….….…` 三段 | 每段至少 8 个字符 |
| `IPV4` | 四段点分 | 每段 0–255；前后不挨点和字母数字（`1.2.3.4.5` 不认）；紧跟在 `v`、`版本`、`Android`、`更新到` 一类词后面的当版本号 |
| `PLATE_CN` | 省份简称 + 发牌机关字母（无 I、O）+ 5 位；新能源 6 位；`学`/`挂`/`警`/`港`/`澳` 结尾的 4 位 | 至少 3 位数字；新能源按小型车（首位能源字母）和大型车（末位 D/F）的格式核对 |
| `OTP` | 4–8 位数字（可隔空格、连字符） | 前后 `Pii.CODE_WINDOW` 个字以内要有「验证」「短信」「code」一类词；金额、年份、带单位的量不算 |
| `CVV` | `CVV`/`CVC`/`安全码` 等后紧跟 3–4 位数字 | 只许很短的连接 |
| `PASSWORD` | 「密码」「口令」「password」「PIN」等关键词紧挨 4 位以上字母数字（前后两种语序） | 只许「是」「:」「 is 」这类很短的连接；`pin`/`otp` 只在后面跟数字时算 |

通用规则：

- **全角**：全角 ASCII 和全角空格按位换成半角再认，长度不变，命中区间仍对应原文。
- **发票税号豁免**：前面写着「税号」「纳税人识别号」「统一社会信用代码」一类词的 15–20 位串，不算证件号、卡号、CVV、密码（开发票要用）。一次性码不豁免。
- **重叠**：`find` 按起点排序，重叠时留先出现的（同起点留更长的），`mask` 按这些区间替换。

## API

```kotlin
Pii.find(text, categories = Pii.ALL, checksum = true, id15 = false): List<Pii.Hit>  // Hit(category, range)
Pii.mask(text, replacement = Pii.MASK, categories = Pii.ALL)                         // 每处换成一个 ▢
Pii.mask(text, categories) { hit -> ... }                                            // 按类别决定换成什么
Pii.hit(text, categories = Pii.GATE): Pii.Category?                                  // 关卡判断,按固定优先级返回第一类
Pii.serverRejects(text): Boolean                                                     // 服务端路书拒收规则
Pii.validId18 / validId15 / luhn / validCard                                         // 校验函数
```

`Pii.GATE` 是记忆关卡默认查的类别：Key、Bearer、证件、卡号、CVV、密码。手机号、邮箱是办事常用的事实，不在默认里。
`hit` 对密码、CVV 规则另对去掉空白的文字查一遍（「验证码 1 2 3 4」）。

## 调用方

| 调用方 | 用法 | 对外行为 |
| --- | --- | --- |
| `Redactor.text` | `API_KEY` + `BEARER` 换成 `***` | 不变（「Bearer ***」） |
| `Redactor.evidence` | `text` 之后再遮 `OTP` | 不变 |
| `Redactor.network` / `pageData` | `JWT` 经 `Pii`；凭据字段、又长又杂的串仍在 `Redactor` 里 | 不变 |
| `SensitiveFilter.hit` | NFKC 后 `Pii.hit`，类别换回老名字 `api_key`/`id_number`/`card_number`/`password`（CVV 归 `password`） | 见下方「行为变化」 |
| `LushuRules.SERVER_SENSITIVE` | 就是 `Pii.SERVER_RULES` | 只多认了 +86 前缀和分组手机号（更严） |
| `PrivacyRules`、`VisualRules` | 照旧用 `SERVER_SENSITIVE` | 同上 |
| `LushuDraft`（路书 v3 上传体） | 上传前所有文字过 `Pii.mask`（服务端同一套规则），其余由服务端去隐私 | 0.6.19.0 起取代本机脱敏 |
| `MemoryExtractor.mentionsProfile` | 邮箱、手机号经 `Pii.find`（只判断提到没有，不遮） | 多认了 +86 前缀和分组手机号 |
| `ThirdPartyContact`（记忆提取和 `memory_save`） | 手机号、邮箱经 `Pii.find` 认出，再看是不是别人的（只判断，不遮） | F-12 起新加：别人的联系方式用户没明说「记住」不存 |
| App `Diagnostics.sanitize` | 邮箱经 `Pii.mask(…, "<email>")` | 不变 |

没有并入的：`PrivacyRules.LOCAL_SENSITIVE`（订单号、金额、日期、车次、门牌、称呼、链接）是路书「宁缺毋滥」的槽位规则，不是固定格式的个人信息；
`UserExchange` 的 `SECRET_ASK` 判断的是提问卡问的是不是敏感输入（关键词），不是认文字里的值；`LearnText.authCode` 是多语言的登录码叫法，
只在主动学习里用；`UserUtterances` 比对的是模型转述的具体值，与去隐私无关。

## 行为变化（相对合并前）

- **身份证**：要求地区码首位 1–8、出生日期不晚于今天。
- **银行卡**：首位必须是 2–6 或 9。以前 1、7、8、0 开头碰巧过 Luhn 的长数字（毫秒时间戳、订单号）会被记忆关卡当卡号拒掉。
- **Key 前缀**：多认 github_pat_、AKIA / ASIA、Slack 的 xox?-、GitLab 的 glpat-，运行记录和记忆关卡一起生效。
- **记忆关卡多认 CVV**：「CVV 123」这类 3 位的以前不拦（规则要 4 位以上），现在拦，类别名仍是 `password`。

## 与服务端拒收规则的关系

服务端在后端仓库 的 `apps/api/src/modules/huanger/lushu/lushu-rules.ts`（`SENSITIVE` 数组：手机号、身份证、银行卡、邮箱，只看形状、没有校验位）
对路书上传和下发的标签整条拒收。App 侧的要求是 **服务端会拒的 App 一定先拒**，所以 `Pii.SERVER_RULES` 里身份证、银行卡、邮箱与服务端逐字一致，
手机号是服务端那条的超集；`PiiTest.serverRulesAreSupersetOfServer` 检查这一点。上传前的拒收仍用只看形状的规则，不用带校验位的规则——
带校验位更宽松，会让服务端拒的东西漏过去。

服务端不必同步：App 更严不会造成新的拒收。服务端以后若想加 +86/分组手机号，改 `SENSITIVE` 的第一条即可；改了之后 App 这边已经等价，不用再动。
