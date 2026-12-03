# 密码箱

0.6.8 起。用户把支付密码、账号、字母密码、证件号、银行卡号、API Key 交给闲晃加密保管在这台手机上；之后每次由用户当面输对 6 位校验码（或另开的系统指纹），晃儿才把它填进闲晃副屏上那个 App 的输入框或数字键盘。0.6.19 起收文本条目、校验码必选（[ADR 0047](../decisions/0047-密码箱收文本条目且6位校验码必选.md)）。用户文档见[功能说明](../features.md#密码箱)，取舍见 [ADR 0003](../decisions/0003-密码箱只在本机加密且无查看入口.md)、[ADR 0006](../decisions/0006-密码箱设置里列出名字并按条删除.md)；开着云端同步时随同步端到端加密上云，见 [ADR 0048](../decisions/0048-云端同步合并为一个开关并端到端加密.md) 和下文「云端同步」。

## 规则

- **本机文件不进任何备份**：密文在 `no_backup/vault/vault.bin`（`Context.getNoBackupFilesDir`），清单 `allowBackup="false"`；对话同步（`RecordCloud`）、导出对话（`ConversationArchive`）、上传给开发者、运行记录、详细 Trace 都只碰 `files/` 下的运行记录和工作区，碰不到这个目录（`VaultStoreTest.excludedFromBackup` 守着）。
- **云端只有端到端密文**（0.6.19 起）：没开云端同步时只在本机，和以前一样；开了且设好同步密码时，由 `CloudSync` 把条目封给密码箱公钥后作为 `vault` 加密包上云，服务端和开发者解不开，见下文「云端同步」。
- **没有查看、编辑入口**：App 里没有显示或解开密码的界面。安全中心 › 密码箱写存了几项，能做两件事（`VaultSettingsRow.kt`）：
  - **按条删除**（0.6.9 起）：点开列出每一项的名字和用途（`VaultStore.listed`，只读名字和用途，不碰密文、不要数据钥），每项后面「删除」，二次确认后 `VaultStore.delete` 按名字去掉那一项；其他项、验证方式、错误次数原样留着，删除不解密。
  - **清空密码箱**：连验证方式和指纹钥匙一起删，二次确认。
  - 两者门槛一样：只要二次确认，不另要密码箱验证（指纹或 6 位数字）。删除只会让晃儿少一样能填的东西，不泄露内容；忘了 6 位数字或指纹变了时本来就只能删。
  - 改了密码就用同名重新存一次（替换）。
- **晃儿不能删**：没有删除条目的工具，删只在安全中心里由用户自己做。
- **模型拿不到明文**：模型只给条目名字（`vault_save` 的 `entry`）和用途；工具结果里只有名字、是否填好和填法（`field` / `keypad`），没有密码、位数。
- **只在用户当面时提供**：`VaultAccess.allowed`：`RunOrigin.Ui`、`Attendance.Present`、非只读、非子任务。定时、条件触发、电脑交来的（MCP）、子任务一律没有这两个工具（`VaultToolsTest.offeredOnlyWhenTheUserIsHereInTheChat`）。App 侧 `TaskRun` 也只在同样条件下给端口。
- **每次都要授权**：每次 `phone_vault_fill` 都出卡片，写明 App、条目和模型写的用途；用户输对 6 位校验码（或开了指纹时验证指纹）后才填。存入、替换同样要先验证。卡片就是这一次的明确授权；没有「记住授权」。

## 条目类型

`VaultKind`（`core/src/main/kotlin/ai/xianhuang/agent/core/vault/Vault.kt`），落盘字段 `kind`，旧条目没有这个字段按数字处理：

| 类型 | 录入 | 检查（`VaultFormats`） | 能填进 |
|---|---|---|---|
| 数字 `digits` | 卡片数字键盘，输两次 | 4–16 位数字 | 密码框、数字键盘 |
| 密码 `password` | 系统密码输入框，输两次 | 不超过 128 字、不含换行 | 密码框、普通输入框 |
| API Key `api_key` | 系统密码输入框 | 不超过 256 字、无空白 | 密码框、普通输入框 |
| 账号 `account` | 系统密码输入框 | 不超过 128 字、不含换行 | 密码框、普通输入框 |
| 证件号 `id_number` | 卡片键盘（多一个 X） | 18 位含校验位 | 普通输入框 |
| 银行卡号 `card_number` | 卡片数字键盘 | 13–19 位、Luhn | 普通输入框 |

系统密码输入框（`VaultCard.kt` 里）是 `EditText` 的 `TYPE_TEXT_VARIATION_PASSWORD`，设 `IME_FLAG_NO_PERSONALIZED_LEARNING`、不参与自动填充；卡片如实写「输入法 App 可能看到按键」。卡片窗口带 `FLAG_SECURE`（0.6.19 恢复）。卡片和设置里只显示打码（卡号只露后 4 位），没有明文界面。

## 两个入口：事前拦截与事后转存

- **事前拦截**（`core/src/main/kotlin/ai/xianhuang/agent/core/general/VaultAsk.kt`）：`ask_user` 的问法像是要密码、证件号、卡号、API Key（`VaultIntake.asksFor`），或屏上拿着焦点的框是密码框、提示/标签像这几类（`VaultIntake.fieldKind`），就不在对话里问：已存同类条目时告诉模型去填；没有就出存入卡片（没建箱先设校验码），存好后结果只回名字。
- **事后转存**（`core/src/main/kotlin/ai/xianhuang/agent/core/general/VaultOffer.kt`）：用户在对话里直接打了这类值（开场和插话、`memory_save` 被敏感过滤挡下时），出「存进密码箱？」卡片，写明这条内容已经发给过模型；用户确认后走录入和校验，记忆只留引用（`VaultIntake.memoryReference`，如「用户的身份证号：见密码箱『身份证』」）。同一对话里点过「不存」的同一个值不再问，一句话最多问 3 处。只在用户当面（`RunOrigin.Ui`）的运行里出。
- `SensitiveFilter` 的正则不动，只多了分类出口（`SensitiveFilter.find`）：`password`、`id_number`、`card_number`、`api_key` 可转存；`otp`、`cvv` 直接丢弃，不提示。

## 聊天框

`VaultFillTargets.check` 判定目标框：消息类 App（`VaultFillTargets.CHAT_APPS` 包名，或提示像「发消息」的框）一律先当聊天框。

- 用户当面在这一轮里明确说了要把这一项「发给」谁（`VaultFillTargets.askedToSend`）才可以填；否则报 vault_chat_field。
- 卡片先列收件人线索请用户核对（App、聊天标题/昵称、备注、群聊或单聊、最近发言人，`VaultChatRecipient.read` 从屏上元素读），再输 6 位校验码，再填。发送照旧走发消息的确认规则。
- 闲晃自己的输入框报 vault_self_field；普通框收不了的类型（如数字密码进普通框）报 vault_no_field。
- 定时、条件触发、主动发起的运行本来就没有密码箱工具，不会填。

## 组成

| 部分 | 位置 | 做什么 |
|---|---|---|
| 核心类型 | `core/src/main/kotlin/ai/xianhuang/agent/core/vault/Vault.kt` | `SecretText`（用完 `wipe`，`toString` 不带明文）、`VaultKind`、`VaultFormats`、`VaultFillTargets`、`VaultPort`、`VaultAccess`、`VaultLockout`、`VaultKeypad`、`VaultLabels` |
| 拦截与转存 | `core/src/main/kotlin/ai/xianhuang/agent/core/vault/VaultIntake.kt` | 认问法和输入框、找出用户话里可存的值、记忆引用、聊天收件人线索 |
| 存进密码箱 | `core/src/main/kotlin/ai/xianhuang/agent/core/general/VaultSave.kt` | 工具 `vault_save`：只收名字和类型（像密码的名字不收），出录入卡片 |
| 填入 | `core/src/main/kotlin/ai/xianhuang/agent/core/cap/phone/PhoneVaultFill.kt` | 工具 `phone_vault_fill`：经 `ScreenPort.fillSecret` 先找好框再问用户，结果不含明文 |
| 副屏输入 | `app/src/main/java/ai/xianhuang/agent/cap/phone/a11y/AndroidScreen.kt` 的 `fillSecret` | 找密码框（编号、拿着焦点的、屏上唯一的）→ 文本条目可找普通输入框 → 没有就认数字键盘 → 都没有不问用户；聊天框读收件人线索；验证后核对前台 App 没变才写 |
| 存储 | `app/src/main/java/ai/xianhuang/agent/vault/VaultStore.kt`、`VaultCrypto.kt` | 加解密、错误次数、列出名字与用途、按条删、清空 |
| 安全中心管理入口 | `app/src/main/java/ai/xianhuang/agent/ui/VaultSettingsRow.kt` | 个数、名字与用途列表、按条删、清空（都二次确认），指纹开关 |
| 密钥库与指纹 | `app/src/main/java/ai/xianhuang/agent/vault/VaultKeys.kt` | 两把密钥库钥匙、平台 BiometricPrompt |
| 卡片 | `app/src/main/java/ai/xianhuang/agent/vault/Vault.kt`、`app/src/main/java/ai/xianhuang/agent/ui/VaultCard.kt` | 进程里一张卡片在等；对话页在正在跑的那一轮下面画它。步骤见 `VaultCardFlow`；设 6 位校验码的那一段（`VaultCard.kt` 里的 VaultPinSetup）供云端同步的校验码设置复用 |

## 加密

- 每个密码箱一把随机数据钥 K（AES-256）。每一项用 K 做 AES-GCM，条目名字作附加认证数据。
- K 由验证方式包一层（可同时有两份）：
  - **6 位校验码**（必有）：PBKDF2-HMAC-SHA256（120,000 次、16 字节盐）从数字派生钥匙，AES-GCM 包 K。
  - **系统指纹**（可选，安全中心 › 密码箱里另开，`VaultStore.enableBiometric`）：密钥库里的 `huanger-vault-bio`，`setUserAuthenticationRequired(true)`、Android 11+ 的 `setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)`（Android 10 用 `setUserAuthenticationValidityDurationSeconds(-1)`）和 `setInvalidatedByBiometricEnrollment(true)`：每次用都要当场验证强生物识别，手机上加减指纹后系统作废它。能力探测使用 AndroidX BiometricManager；验证仍用平台 BiometricPrompt 的 CryptoObject，不退回弱认证或可复用的设备凭据。
- 整个文件（验证方式、盐、包着的 K、错误次数、条目名字与密文）再用密钥库钥匙 `huanger-vault-file` 做一层 AES-GCM（`KeystoreKeyCipher`），名字和次数也不以明文落盘，文件被拷走也解不开。
- 第一次存任何条目都先设 6 位校验码（输两次一致），不能只用指纹建箱。0.6.18 以前只用指纹建的箱（`VaultStore.Mode.Biometric`），下次存时先补设校验码（`VaultStore.addPin`），原有条目和指纹钥匙不动。关指纹（`VaultStore.disableBiometric`）只去掉指纹那一份，不要 K。

## 云端同步

0.6.19 起（[ADR 0048](../decisions/0048-云端同步合并为一个开关并端到端加密.md)，按其中「16:04 修订」）。只在「云端同步」开着、账号建好了密钥包、本机有账号同步钥 K 时进行；接口与格式以后端仓库的端到端加密同步契约为准。

- **只有一个 6 位「二次验证密码」**：就是上面的 6 位校验码，界面统一叫「二次验证密码」。它只在本机配合密钥库用：解锁密码箱、填入、在本机解开同步钥 K 的本机包装；错误次数同下文 `VaultLockout`。没有「同步密码」，服务端也不存任何由它派生的东西。
- **两层钥匙**：账号除了同步钥 K，还有一对密码箱密钥 VSK/VPK（P-256），随 K 一起生成。服务端只存用 24 位恢复码包着的 `K‖VSK`（`SyncKeyPackage` 的 recovery 包装），`PUT /sync/keys` 不带 password 包装。每一项除了本机 K 加密的那份，另用 ECIES 封给 VPK 一份（`SyncSeal`）；存新条目只要公钥，不用先解锁。
- **上云的形状**：一类一包 `vault`（`VaultSyncPayload`）：外层用 K 加密（名字、用途服务端也看不到），每项内层是封给 VPK 的密文，加上种类（本机字段 `kind`，云端字段 `type`）、用途、更新时刻；没有明文、没有位数。后台同步只用 K 搬运，解不开条目。
- **本机包装**：同步钥 K 和 VSK 由二次验证密码解开的本机数据钥另包一份存在 `vault.bin`（`VaultStore.adoptSyncKeys`），不缓存 VSK 明文。后台同步用的 K 另由不要验证的密钥库钥匙 `huanger-sync` 缓存（`SyncKeyCache`）。所以每次填入仍要当面验证。
- **开通**：可在账号与会员页或安全中心 › 端到端加密直接开启。先确认已设二次验证密码（没设就用密码箱的设置卡片 VaultPinSetup 设一个），再生成 K、VSK/VPK 和 24 位恢复码，展示恢复码、提示截图、抄写或存到别处，用户确认已保存后才 `PUT /sync/keys` 建包（`SyncKeyDialogs`）。
- **新设备或重装**：云端已有密钥包、本机没有 K 时提示输入恢复码或「用旧手机授权」；解开后先验证（或新设）二次验证密码，用它重新包本机钥匙。不输恢复码也不授权就不同步，也不覆盖云端。从云端恢复来的条目（只有封给 VPK 的那份）在设好二次验证密码前不能用，`VaultStore.mode` 当作没设置。
- **旧手机给新手机授权**（0.7.0.2，`HandoffCodec`、`E2eSync`、`SyncKeyActions`、`SyncKeyDialogs`、`SyncHandoffNotifier`）：保留 24 位恢复码的同时，手里有已开通端到端加密（`E2eSync.State.Ready`）的旧手机时不用找恢复码：
  1. 新手机在「输入恢复码」弹窗点「用旧手机授权」，生成一次性 X25519 临时密钥对，调 `POST /v1/huanger/sync/handoff` 发起配对，屏幕显示 6 位配对码以及包含配对 id 和公钥指纹的二维码（`HandoffQr`）；配对请求存服务端 Redis，5 分钟过期，仅可使用一次。
  2. 旧手机（同账号）通过 WebSocket `sync.handoff` 收到高优通知（`SyncHandoffNotifier`），或在安全中心（`SafetyCenterScreen` 查 `GET /v1/huanger/sync/handoff/pending`）看到「有新手机请求授权」，点开核对 6 位配对码一致后点「允许」，再输入旧手机自己的 6 位二次验证密码解开本机包装的 `K‖VSK`。
  3. 旧手机用新手机临时公钥做 X25519 ECDH + HKDF-SHA256 + AES-256-GCM 加密 `K‖VSK`（AAD 绑定账号、配对 id、`kid` 与 6 位配对码），调 `POST /v1/huanger/sync/handoff/:id/approve` 上传；服务端只转发密文，无法解密。
  4. 新手机取回并解开密文（校验 `kid` 与 `vpk` 一致），再让用户设置或验证本机的 6 位二次验证密码，随后同样走 `SyncKeyActions.finishUnlock`（`VaultStore.adoptSyncKeys` + `E2eSync.acceptUnlocked`）接上同步；服务端密钥包与原有恢复码不变。
  - 0.7.0.3 补丁：安全中心的授权卡片由 `HandoffWatch` 实时刷新（`sync.handoff` 事件、WebSocket 重连补刷、5 秒兜底轮询），不用退出再进；核对框点「取消」会调 `POST /v1/huanger/sync/handoff/:id/reject`（`E2eSync.rejectHandoff`）真的拒绝，新手机轮询到 `rejected`（`HandoffPoll.Rejected`）立刻停止倒计时并写「对方已拒绝」；服务端还没有该接口（404）时当作没什么可拒的，请求 5 分钟后自己过期。登录已加密账号后由 `SyncUnlockPrompt` 主动弹出解锁弹窗（输入恢复码或用旧手机授权，每账号每次登录一次，`SyncUnlockGuide`）。
- **重新生成恢复码**：账号与会员页或安全中心 › 端到端加密里，本机有 K 时可以换一串恢复码：先验证二次验证密码，从本机包装解开 K 和 VSK，生成新的 24 位恢复码重新包 `K‖VSK`，`PUT /sync/keys`（带 `baseVersion`，kid 和 vault 不变）覆盖服务端的 recovery 包装，旧恢复码随即作废；新恢复码同开通时一样展示并请用户确认已保存。
- **合并**：按名字后写赢（`VaultStore.mergeSync`）；安全中心里按条删、清空都写墓碑，保留 180 天，别的设备下次同步也删掉。
- **重置**（忘了恢复码又没有旧手机）：删除云端全部旧密文，生成新 K 和新恢复码；本机的同步封装作废，从云端恢复来的条目解不开，一并去掉（`VaultStore.dropSync`）；本机自己录的条目还在，接上新钥时重新封。别的设备换了钥（409 `key_changed`）同样处理。
- **谁能解开**：服务器和开发者都无法解密云端内容。恢复码丢了又没有已登录的旧手机，云端数据就解不开，只能重置。由服务端托管密钥（KMS）的找回方案挂起，不在 0.6.19。

## 6 位校验码的错误次数

`VaultLockout`：前 4 次错不等；之后每错一次要等的时间从 1 分钟起翻倍；连着错到 10 次锁定，只能清空密码箱重录。次数和时刻存在加密文件里，杀进程、重开都不清零；对一次清零。卡片上写还剩几次（`VaultStore.pinRemaining`）。

## 明文在哪里出现、多久

| 环节 | 形态 | 何时清零 |
|---|---|---|
| 录入卡片 | `VaultCard` 里定长 CharArray（`Chars`），只显示圆点或打码；系统密码框里的文字取出后当场清空控件 | 卡片收起（`DisposableEffect`）、存好、两次不一致时 |
| 存 | `VaultCrypto.utf8` 得到的字节 | 加密完当场 |
| 数据钥 K | ByteArray | 存好或解开那一项后当场（`Vault.saveWith` / `openWith`） |
| 解开的一项 | `SecretText` | `PhoneVaultFill` 的 `finally` 里 `wipe`（工具返回前） |
| 交给系统 | 密码框：`ACTION_SET_TEXT` 跨进程时参数按 `toString()` 打包，只能当场生成一个 String 交出去（Java 的 String 不能清零，不存、不记，等回收）；数字键盘：逐个按键，不生成 String | `SecretText` 同上；那个 String 与系统、目标 App 收到的副本不归闲晃管 |

数字、证件号、卡号用卡片自带键盘，不弹系统输入法，输入法 App 收不到；字母类经系统输入法（关个性化学习），卡片写明输入法可能看到。窗口带 `FLAG_SECURE`，截屏、录屏是黑的。

## 不会进去的地方

- **模型请求与对话**：工具参数只有名字和用途；结果见上；卡片不是 `ask_user`，回答不进 `UserExchange`、不进对话正文、插话或问答记录（`TaskRun.noteAsked` 只记追问、确认、接管）。
- **运行记录、Trace、活动**：工具结果里本来就没有；动作清单的对象只写条目名字（`logTarget`）；`VaultToolsTest.passwordStaysOutOfEventsAndModelHistory` 核对事件和发给模型的历史。
- **路书、经验路线、记忆、技能**：工具 `routable`、`batchable`、`sandboxCallable` 都是 false，不进 `do_steps`、沙箱 `huanger phone`、经验路线；录制路书期间（`record_route`）原有的密码框规则照旧（`RecordedRoute` 遇到密码框输入不出草稿）；记忆只从用户打的字里记，卡片上的字不是用户消息；用户打出来的敏感值只记引用，见上文「事后转存」。
- **剪贴板、读回**：不经剪贴板，写完不读回（密码框本来也读不出）。

## 和付款规则的关系

付款身份验证页上 `PaymentAuth` 照旧拦下模型的点按和打字（`payment_auth_required`）；离开这一页的导航（系统返回，返回/Esc/主页键，点名字就是「返回」「关闭」「取消」一类的控件）不拦，好让晃儿退出，「返回并支付」「取消免密支付」这类带别的字的不算离开。`phone_vault_fill` 是这一步唯一的例外：动词 VaultFill 不在被拦的动词里，用户在卡片上的验证就是这一笔的授权。付款本身之前的规则不变（下单、去支付照旧，先用后付一类照旧要 `request_confirmation`）；用户不授权、没存、锁定或键盘用不了时，模型照旧 `hand_to_user`（reason=payment）。

## 威胁模型

| 威胁 | 应对 |
|---|---|
| 模型或提示词注入想拿到密码 | 模型永远拿不到明文；每次填入都要用户当面验证，卡片写明 App 与用途 |
| 后台任务、电脑、子任务偷偷用 | 这些运行没有工具，App 也不给端口 |
| 往错的 App 里填 | 应用访问边界照常检查；先定好 App 再问用户，验证完再核对前台 App 没变（错误码 vault_app_changed） |
| 拷走文件、云备份、导出 | `no_backup` 目录、不允许备份、外层密钥库加密 |
| 服务端或开发者读云端的密码箱包 | 外层用账号同步钥 K、每项封给 VPK，服务端只有恢复码包着的密钥包，没有恢复码解不开；只看得到包的大小和时间 |
| 拿到本机缓存的 K 的代码 | 只能解开外层，条目要 VSK，VSK 由二次验证密码解开的本机钥匙包着 |
| 别人拿到解锁的手机猜 6 位校验码 | 冷却与 10 次锁定；卡片写剩几次 |
| 指纹被换 | 系统作废绑定钥匙，存下的打不开，只能清空重录 |
| 别人拿到解锁的手机删条目 | 删除只要二次确认、不要验证（与清空一致）：只会少掉条目，看不到内容；用户发现后重新存 |
| 截屏、录屏、输入法记录 | `FLAG_SECURE`；只显示圆点或打码；数字类自带键盘不经输入法，字母类关个性化学习并如实告知 |
| 借聊天框把密码发给别人 | 消息类 App 默认不填；只在用户当面明确要求发送时，先核对收件人再验证 |
| root、被调试的进程、内存转储 | 不防：明文在内存里只停留到填完；`ACTION_SET_TEXT` 进入目标 App 后不归闲晃管 |

## 已知限制

- **乱序键盘**：按元素名字找键，乱序也能按；看图才认得出的键（树里没有）不支持。
- 数字密码只填密码框和数字键盘；文本条目可填普通输入框，聊天框按上文「聊天框」。
- 收件人线索靠屏上元素猜（标题、群聊、最近发言人），各聊天 App 准确度待真机核对。
- 一次只有一张卡片；两个任务同时要用时后来的等着，卡片最多等 5 分钟，到时按没授权（存的卡片报 vault_timeout，填的卡片报 vault_declined）。

## 真机检查

3. 让晃儿办一件要登录的事：它要密码时不在对话里问，直接出密码箱卡片。对话里直接打出身份证号：出「存进密码箱？」卡片、写明已发给模型；存好后记忆里只有「见密码箱」；打验证码不出卡片、记忆里也没有。
5. 安全中心 › 密码箱：显示「已存条目：N」；点「管理已存条目」只列名字和用途，没有任何能看到密码或位数的地方；截屏时卡片是黑的。
6. 存两项后在安全中心里删其中一项：先弹确认，确认后列表只剩另一项；再让晃儿填剩下那一项照常能用，验证方式不变、不要求重设。
8. 6 位校验码连错：卡片写剩几次，第 5 次起提示等多久，10 次锁定；安全中心 › 密码箱里开指纹后可用指纹，新加一个指纹后再用，提示指纹变了，校验码照样能用。
9. 定时任务、电脑交来的任务里问模型有没有密码箱工具：没有。
10. 导出对话、上传给开发者后检查上传内容不含密码和条目名字以外的密码箱数据。
11. 没设二次验证密码时开云端同步：先出设 6 位码的卡片，再出 24 位恢复码，确认已保存后才开通；抓包看 `PUT /sync/keys` 没有 password，`vault` 包只有密文。
12. 另一台手机（或清数据重装）登录同账号：提示输入恢复码；不输不同步、云端不变；输对后验证或新设二次验证密码，之前存的条目都能填。
13. 账号与会员页或安全中心 › 端到端加密 › 重新生成恢复码：输对二次验证密码后出新恢复码；另一台手机用旧恢复码解不开，用新的能解开。
