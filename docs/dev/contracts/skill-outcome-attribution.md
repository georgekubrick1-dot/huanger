# 个人技能结果归属

> 一次运行的成败只记到这次真照着做了的那一份个人技能上；只是翻看过的不记；分不清是哪份时一份也不记。停用提示写明是哪份技能。

## 行为

- 「照着做了」按运行记录判断，不靠模型申报：读过之后（`skill_read`）成功做过动作（点、输入、开 App、开网页、跑命令…）。
- 技能头部写了 App 或网站时，那次成功动作还必须发生在其中一个地方（按动作结果里的 App 包名 / 网站域名，子域名和子页面算）。
- 照着做了的恰好一份时才记结果；零份或多份都不记。
- 读完就回答、放弃，或之后只有失败的动作，不算照着做。
- 技能因结果被停用时，提示写明技能名。
- 试用技能不会一次失败就停用；Token 预算用完不算技能失败。
- 不可学的运行（如实停下的：分段没办成、守卫叫停、环境用不了、等用户超时、用户自己说算了；运行中被标成不可学的，见 `LearnGate.learnable`）不记好也不记不好（unreviewed），也不起草新技能（0.7.3.7 P1）。

## 复现步骤

3. 期望：只有 A 记一次失败；B 不动。若两份都写同一个 App 且都照着做了，两份都不记。
4. 回归时：只翻看过的 B 也被记失败，累积后被停用。

## 边界条件

- 宁可少认：没认出来只是这次不记，认错会让好技能被停用。
- 打开 App 时弹了选择器、需要用户处理的不算「在这个 App 里」。
- 只换了地方（`place_changed`）的非打开类动作不用来归因。
- 起草新技能（`SkillDrafter`）也只参考照着做了的那份。
- 结果分类与学习门槛见 [architecture.md](../architecture.md)「结果判定」（`LearnGate`）。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/skills/SkillFollowTest.kt#readThenActedCountsWhenNoAppsAreDeclared` — 没写地方时读后成功动作即算。
- `core/src/test/kotlin/ai/xianhuang/agent/core/skills/SkillFollowTest.kt#readingAfterTheWorkOrOnlyFailedActionsDoNotCount` — 干完才读、只有失败动作不算。
- `core/src/test/kotlin/ai/xianhuang/agent/core/skills/SkillFollowTest.kt#actionMustMatchDeclaredAppAfterReading` — 写了 App 的要在那个 App 里动（#685）。
- `core/src/test/kotlin/ai/xianhuang/agent/core/skills/SkillFollowTest.kt#visitingSkillAppDoesNotAttributeAnActionInAnotherApp` — 去过不等于在那儿动过。
- `core/src/test/kotlin/ai/xianhuang/agent/core/skills/SkillFollowTest.kt#eachSkillIsJudgedOnItsOwn` — 每份单独判。
- `core/src/test/kotlin/ai/xianhuang/agent/core/agent/HonestStopTest.kt#unlearnableRunsAreNeverLearnedButDisplayIsSeparate` — 受阻、用户说算了、被标成不可学的运行记 unreviewed（P1）。
- `app/src/test/java/ai/xianhuang/agent/task/SedimentationWiringTest.kt#skillsOnlyBrowsedTogetherAreNotBlamed` — 一起翻看的不记（#655）。
- `app/src/test/java/ai/xianhuang/agent/task/SedimentationWiringTest.kt#skillReadButNotFollowedIsNotBlamed` — 读了没照着做不记（#666）。
- `app/src/test/java/ai/xianhuang/agent/task/SedimentationWiringTest.kt#outcomeGoesToTheSkillWhoseAppWasUsed` — 记到动作所在 App 的那份。
- `app/src/test/java/ai/xianhuang/agent/task/SedimentationWiringTest.kt#usedSkillOutcomeRecordedAndSuspensionNoted` — 停用提示带名字。

## 相关提交与 issue

- `eeb8411ea` 试用技能不再一次失败就停用，Token 预算用完不算技能失败（上游 #569）。
- `18858e83d` 一次读了多份个人技能时结果不记到任何一份上，停用提示写明是哪份（上游 #655）。
- `0cfac6356` 只翻看、没照着做的不再记失败，结果按动作所在的 App / 网站归因（上游 #666、#685）。

## 改动前必读

- 改 `core/skills/SkillFollow.kt`、`core/skills/SkillOutcomes.kt`、`app/task/RunLearning.kt` 的 `recordOutcomes`、工具结果里的 `actionApp` / `actionSite` 字段之前读这份。
- 知会：技能与学习负责人。
