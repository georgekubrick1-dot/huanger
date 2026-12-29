# 提示词 sizes 金样

> 提示词各层（system、capabilities、tools、entries、feedback、roles）的字节数和文件数写在金样 `sizes.txt` 里；改提示词必须同一个提交更新金样，增长在 diff 里看得见。

## 行为

- `PromptLayoutTest#layerSizesRendered` 按层算 `core/src/main/resources/prompts/` 下的字节数（UTF-8）和文件数，与 `core/src/test/resources/prompt-surface/sizes.txt` 逐字节比较。
- 不设硬上限；长度上限另由 `PromptLayoutTest#lengthLimits` 管（系统提示词、单份工具说明等）。
- 金样用 `./gradlew :core:test -PupdateSnapshots` 重新生成，和提示词改动一起提交。

## 复现步骤

1. 改任意一份 `core/src/main/resources/prompts/**` 下的文件（加一个字也算）。
2. 跑 `./gradlew :core:test`。
3. 期望：`layerSizesRendered` 失败，提示「提示词表面 sizes 变了」；跑 `-PupdateSnapshots` 后通过，`sizes.txt` 的 diff 显示增长。
4. 回归方式：合并两条都改了提示词的分支后没重新生成金样，门禁红（`ae8e1e21f`、`4438abf37`、`2d6513dfe` 都是合版后补金样）。

## 边界条件

- 金样按字节比较，`.gitattributes` 要求 LF；Windows 换行会让所有层都变。
- 合并、cherry-pick 提示词改动时 `sizes.txt` 不能手工合并冲突，要在合并结果上重新生成。
- 只更新金样不等于行为没变：会影响模型行为的改动先在评测调优池对比（见 `AGENTS.md`「提示词」）。
- 提示词版本号（`PromptVersion`）按每组都展开的样子算，与 sizes 是两套检查。

## 对应测试

- `core/src/test/kotlin/ai/xianhuang/agent/core/prompt/PromptLayoutTest.kt#layerSizesRendered` — sizes 金样。
- `core/src/test/kotlin/ai/xianhuang/agent/core/prompt/PromptLayoutTest.kt#lengthLimits` — 长度上限。

## 相关提交与 issue

- `ae8e1e21f` 0.6.18.4 合版后补齐提示词 sizes 金样。
- `4438abf37` 合入上下文修复后重生成 sizes 金样。
- `2d6513dfe` 移植上游 #624 / #630 后重新生成 sizes 金样。

## 改动前必读

- 改 `core/src/main/resources/prompts/` 下任何文件、合并含提示词改动的分支之前读这份。
- 提示词规则与术语见 `core/src/main/resources/prompts/README.md`；知会：提示词负责人。
