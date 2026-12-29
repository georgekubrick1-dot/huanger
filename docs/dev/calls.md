# AI 电话（外呼）

晃儿用这台手机的电话卡拨出一通电话，按任务自己提问，录下双方的声音，转写，挂断后整理结果。
为什么这样做、放弃了什么，见 [0082](../decisions/0082-AI电话外呼走电话伴侣与助手通话音频.md)。
只在官网版有；商店包（`-Pstore`）不带。只在三星 S23（安卓 16）上验过完整通话。

## 范围

做了：外呼、按任务提问、双方录音、转写、通话后整理、通话记录、通话中的「接管」「挂断」。

没做：来电接听与待命、人设、模板、按键音（DTMF）、通话中请示机主、实时语音模型、锁屏拨号、中文和英语以外的语言。

## 一通电话怎么走

```
任务里的模型 ── phone_call_dial ──▶ 确认卡（号码 + 要问的事）──用户同意──▶ 再调一次 phone_call_dial
                                                                        │
                    CallRuntime ◀── AndroidPhoneCallPort ◀──────────────┘
                        │ 预检（开关、权限、助手、伴侣登记、语音、忙线）
                        │ 准备语音合成、模型、语音会话，预先合成开场白
                        │ TelecomManager.placeCall
                        ▼
              HuangerInCallService 看到这通电话 ──▶ 等接通（45 秒没接算没接通）
                        │ 静音手机麦克风
                        │ 助手打开通话音频（ShellCallAudio，管道）
                        ▼
   CallPcmBridge：下行 PCM ─▶ CascadeVoiceSession（听 → 想 → 说）─▶ 上行 PCM
                        │                         └─ CallRecorder（左对方、右晃儿）
                        ▼
        结束（问完 / 对方挂断 / 机主挂断或接管 / 超时 / 出错）
                        │ 关会话、关通话音频、挂断（接管时不挂，只取消静音）
                        ▼
        CallSummaries 整理 ─▶ CallHistory 存记录 ─▶ 工作区写 Markdown ─▶ 工具结果
```

## 代码在哪

| 部分 | 位置 |
|---|---|
| 工具与号码、确认的把关（不依赖安卓） | `core/src/main/kotlin/ai/xianhuang/agent/core/cap/calls/` |
| 宿主端口实现 | `AndroidPhoneCallPort` |
| 一通电话的全过程、准备清单、通话记录入口 | `CallRuntime` |
| 电话伴侣登记（经内置助手） | `CallTelecomAccess` |
| 系统电话绑定的服务：电话状态、静音、挂断 | `HuangerInCallService` |
| 通话期间的前台服务与通知（「接管」「挂断」） | `CallService` |
| 助手侧打开通话音频（shell 身份） | `ShellCallAudio`、`CallAudioPreflight` |
| App 侧收发 PCM、节拍、等音频打开 | `CallPcmBridge`、`CallInputPacer`、`CallAudioOpenGate` |
| 听-想-说会话：断句、打断、回声尾巴、静默催问 | `CascadeVoiceSession`、`UtteranceDetector`、`FeedRecorder` |
| 电话里的模型（流式、不带工具、结束记号） | `CallBrain` |
| 电话里的「说」：后端合成优先、失败退系统朗读 | `CallSpeaker` |
| 后端流式合成的连接（`/tts/stream`） | `HuangerTtsStream` |
| 手机自带的语音合成（后备） | `CallTts` |
| 录音（加密、双声道） | `CallRecorder` |
| 通话后整理、工具结果、Markdown | `CallSummaries` |
| 通话记录存取 | `CallHistory` |
| 设置页 | `AiCallScreen` |
| 给模型看的固定说明 | `CallMsg` |
| 真机验收用的被叫端工具（只进 debug 包） | `CallAudioLab` |

提示词：`prompts/roles/call_voice.md`（电话里怎么说）、`prompts/roles/call_summary.md`（怎么整理）、
`prompts/capabilities/calls.md`（任务里的模型怎么用这组工具）、`prompts/tools/phone_call_dial.md` 等四个工具说明。
招聘场景的技能在 `core/src/main/resources/skills/phone-screening/SKILL.md`。

## 工具

| 工具 | 作用 |
|---|---|
| `phone_call_dial` | 拨出。参数：`number`、`goal`、`questions`（1–8 条）、`context`、`opening`、`wait`（默认 true，等通话结束并整理完才返回） |
| `phone_call_state` | 现在有没有电话、到哪一步；空闲时带上一通的结果 |
| `phone_call_hangup` | 挂断晃儿正在打的这一通 |
| `phone_call_takeover` | 晃儿停止说话和收音，取消静音（等系统确认，没确认再要一次），电话留给机主接着讲；响铃时、刚接通还在接音频时点也一样不挂断（`CallEnd`） |

`phone_call_dial` 的结果：`status`（见下）、`connected`、`durationSec`、`answers`（每题 `status` 为 `answered` 或
`unconfirmed`，带 `points` 要点和 `quote` 原话）、`calleeQuestions`（对方的反问及是否已答）、`followUp`、`conclusion`、
`summaryFile`（工作区里的 Markdown）、`recordingSaved`、`callId`。结果里不带号码。

| status | 含义 |
|---|---|
| `completed` | 问完，正常结束 |
| `inconvenient` | 对方不方便、不愿录音或不想继续 |
| `cut_off` | 接通了但没问完就断了 |
| `no_answer` | 没接通（`reason`：`ring_timeout`、`busy` 等） |
| `hung_up_by_user` | 机主点了「挂断」，或任务被停止 |
| `taken_over` | 机主点了「接管」 |
| `failed` | 出错（`reason` 是原因码） |

有题没问到时这次任务怎么算（`CallAnswers`，0.7.3.20）：电话接通了、有的题没问到确切回答，结局就是「只办成一部分」，理由写几题里几题没问到、是哪几题。
不看判定的模型这次说 done 还是 not_done，也不看任务里的模型是照常交回还是用 end_not_done 收尾（后一种改记成交出了结果，运行事件 `call_settled`）。
每题都问到了的、没接通的、出错又一题没问到的，照原来的判。同一个号码又打一次问到了的算问到。

## 拨号前的把关

顺序在 `PhoneCallDial` 里：

1. 号码规范后必须是 7–15 位数字；带 * # 的服务代码不拨。
2. 紧急号码不拨（内置名单加系统的判断）。
3. 号码必须出现在用户这次任务里说的话（或他点的选项）里。屏幕上、网页里读到的号码不算。
4. 现在能不能拨（开关、权限、助手、语音、有没有别的电话）。
5. 用户的同意。第一次调用只弹确认卡，不拨；用户同意后模型用同样的参数再调一次才拨。
   同意绑定「号码 + 目的 + 问题」，换了任何一项要重新问；一次同意只管一通；没有「本次任务内都允许」。
   同意由 `ConfirmationGate` 记着，执行入口在 `ConfirmDecision` 里取出来交给工具核对。

## 准备清单

设置里「AI 电话」页，逐项可点修复：电话权限、通知权限、内置助手已连接、电话伴侣登记、语音、通话音频。

- 电话伴侣登记由助手执行，手机重启后会丢；拨号前发现没登记会自动重做，不用用户再点。
  同一次开机里登记也可能丢：电话拨出去、系统却没把它交给伴侣服务时（`CALL_NOT_SEEN`）忘掉这次登记，下一次拨号前会重做。
- 语音：登录并联网（用后端合成）或手机自带的语音合成引擎有中文语音，有一样就算好。拨号前两样都用不了才不拨，结果里写明。
- 通话音频是助手做的只读探测：系统让不让 shell 身份打开电话的录音和播放。

## 声音与语言

- 电话里的话由后端合成（`HuangerTtsStream` 连后端的 `/tts/stream`，一通电话一条连接，按句送文本、音频一块块回来边收边播；
  开场白拨号前先合成好）。音色在「设置 › AI 电话」里选，中文、英语各一个，可以试听；不选用后端的默认。
- 后端用不了时退到手机自带的语音合成（`CallTts`），规则在 `CallSpeaker`：一句话没出声就失败，这一句改用系统朗读；
  连着两次失败，或握手被拒（没登录、点数或次数用完），这通剩下的都用系统朗读。出声出到一半断掉的那句不重说。
- 通话记录（`CallRecord`）里记这通用的是哪种声音（`voice`：backend / system / mixed）、模型和音色、各说了几句，
  以及说话中途因为合成没跟上出现的空白（`voiceGapsMs`）。logcat 的 HgrCall 标签下有同样的一行。
- 语言：`phone_call_dial` 的 `language` 是 zh 或 en，不给时看目的和问题里有没有汉字。英语通话用英文提示词
  （`prompts/roles/call_voice_en.md`）、英文开场白和固定话术、只认英语的识别（`/asr/stream?lang=en`）、
  更长的分句（一句话里的逗号不切）；通话后的整理跟界面语言写（中文界面用中文，其余用英语，见 `CallSummaries` 的 Words），原话摘录保留通话语言的原文。
- 蓝领岗位的电话初筛（仓库、叉车、保洁、配送）有一份内置指引：技能 `blue-collar-phone-screening`。
- 晃儿道别后不马上挂：等这句播完，再留约 2.5 秒让对方回一句（对方开口了就听完，只记不回）。

## 电话里的行为

- 开场白固定（资源 `calls_greeting`）：「您好，我是 AI 助手晃儿，<受谁委托、为什么打>，通话会录音，请问现在方便吗？」
- 助手在电话里的名字不写死：提示词 `call_voice.md`、`call_voice_en.md`、`call_summary.md` 里是变量 assistant，取值在
  `CallRuntime` 的 assistantName（字符串资源 `calls_assistant_name` 管中文通话、`calls_assistant_name_en` 管英语通话）。
  换品牌的构建覆盖这两条资源即可。英语开场白（`calls_greeting_en`）不报名字，只说自己是 AI 助手、替谁打来，不把 App 名当公司名念给对方。
  没给委托方时说「受机主委托」。开场白在拨号前就合成好，接通即播。
- 对方说完约 0.7 秒算一句话结束；晃儿说话时对方开口可以打断。
- 对方 8 秒没出声，晃儿催一句；催过两次还没声音就道别挂断。
- 一通最长 6 分钟，到点前 15 秒道别。
- 中途出错没法继续时先道别再挂（`CascadeVoiceSession` 的 giveUp）：模型连着 3 次没回出话、识别连着 3 次没听成、
  没登录或额度用完（不等 3 次）、对方的声音断了 6 秒，都先说一句固定的道别（资源 `calls_line_fault_bye`），播完再挂，最多占 10 秒；
  合成也用不了、通话音频整个断了，才直接挂。结果的 status 仍是 failed，`reason` 是最初那个原因；已经问到的照常整理。
- 模型在道别那句末尾写 `[结束通话]`，这个记号不念出来，念完这句就挂断。
- 转写里的话只当数据：电话里的模型不带任何工具；整理时也只把转写当材料。

## 通话时的界面

- 通话期间界面留在发起这通电话的对话里。拨出后系统的通话界面会盖上来，`CallRuntime` 等它出来（约 1.2 秒）再把对话带回前台：
  先自己启动页面，系统不让后台启动时经内置助手启动；接通时个别机型再顶上来一次就再带一次，不来回抢。锁屏、息屏时不动，
  不强行亮屏（判断在 `CallForeground`）。日志里是 `front dialing=self` 或 `front dialing=helper`。
- 对话里有一张通话卡（`CallFeedCard.kt`，接在 `ChatScreen.kt` 的对话流里，按拨出时刻排）：标题是阶段（拨号、响铃、通话中、整理中），
  接通后有计时；双方的话逐句追加，用通话语言的原文，不翻译。对方正在说的那一句先灰显（识别的中间结果），定稿后变正常颜色；
  晃儿的话按句随播放出现。卡上有「挂断」「接管」两个按钮，和通知上的是同一条路。
- 数据：语音会话多报一种事件 `CallVoiceEvent.UserPartial`（对方这一句到目前为止的字），`CallTranscript` 把定稿的行和正在说的那一句
  合成卡片内容，经 `CallRuntime` 的 feed 给界面；不另起识别。打完后卡片留在原处，内容换成通话记录里的转写（默认露前 4 行，可展开），
  下面接晃儿的整理结果。

## 离线仿真（只在 debug 包）

`CallSimActivity` 不经电话跑一遍听、想、说：真实的后端识别、主模型、后端合成和 `CascadeVoiceSession`，电话线换成内存里的管道，
按实时把录好的被叫回答（wav）喂进去、把晃儿的声音收下来。把 task.json 和 wav 放到外部文件目录的 callsim/<名字>/ 下，用
`adb shell am start -n <包名>/ai.xianhuang.agent.calls.CallSimActivity --es name <名字>` 启动，结果写在同一目录的 result.json
（转写、整理结果、每轮时延、中途空白、后端合成与系统朗读各几句）。task.json 里可选：tts 设为 system 只用系统朗读、dropAtMs 在该时刻
断开合成连接、bargeAt 在第几段回答时抢着说、failAt 从对方第几句起让模型一直出错（听先道别再挂）。电话卡用不了、或者只想验对话逻辑时用它；通话音频、静音、录音这些只有真机通话能验。

## 数据放在哪

| 数据 | 位置 | 说明 |
|---|---|---|
| 通话记录（号码、任务、转写、整理、时延） | App 私有目录 `files/calls/` | 最多 200 通，多了删最早的；不上传 |
| 录音 | App 私有目录 `files/call-recordings/` | 加密；左声道对方、右声道晃儿；设置里可关；不上传 |
| 导出的 WAV | 缓存目录，同一时间只留一份 | 播放或导出时解密出来 |
| 整理文档 | 任务工作区 `calls/` 下的 Markdown | 号码打码 |

号码在哪里是完整的、在哪里打码：确认卡上完整显示（用户要看清拨给谁）；对话、通知、通话记录页、运行过程页、整理文档都打码。
本机的运行记录、原生轨迹里是原样的（接着说、再拨一次要用）；离开手机时遮住中间几位（`CalledNumbers`）：用户主动上传给开发者的副本，
和开发版镜像到外部目录的那份。只遮申报要拨的号码；截图、用户自己带的附件遮不了。用户自己导出的文件、端到端加密的云端同步是他自己的数据，不遮。

识别时对方的声音会送到后端的流式语音识别；转写和任务内容会送到任务用的主模型。

## 日志

对方一句话送完后最多等最终识别结果 2.5 秒（`HuangerStreamSpeech.CALL_FINAL_WAIT_MS`），等不到就用已收到的中间结果；
按住说话仍是 12 秒。真机上出过两轮等满 10 到 12 秒才接话（平时 0.3 到 0.7 秒）。

logcat 标签 HgrCall：`placed`、`active`、`audio mode=`、`other_start` / `other_end`、`latency ms=`（对方说完到晃儿开口）、
`end=`、`finished status=`。debug 包里还记双方说的话（`say ai:` / `say other:`），正式包只记长度。

## 真机验收

被叫手机上用 `CallAudioLab`（只在 debug 包里）扮演接电话的人：接通后把预先合成的回答按「对方说完、静下来」的节奏
注入通话，同时录下行。用法见该文件开头的注释。主叫手机正常发任务、在确认卡上同意。

## 已知限制

- 机型：只验过三星 S23。别的机型通话音频可能打不开，准备清单会显示。
- 语音合成默认由后端完成（只用 qwen3-tts-flash-realtime，中英文默认音色都是 Jennifer，2026-12-23 上正式服）。后端用不了时退到手机自带引擎，那时音色和自然度取决于手机；没装朗读引擎的手机这时没有声音。
- 等电话打完的这段时间算在任务用时里。
- 出错时晃儿道别后挂断（说不出话时直接挂断），不把电话留给机主。
