# 沙箱重置与只读目录

> 「重置沙箱」能删掉含只读目录的整棵树，不跟着符号链接删到外面；删不掉时标成损坏并说明原因，App 不闪退。

## 行为

- 重置沙箱删除整个 rootfs 和工作区；树里有只读目录、只读文件时照样删干净。
- 删除不跟随符号链接：链接只删链接本身，链接指向的沙箱外文件不受影响；删的过程中被换成链接的目录不跟进去。
- 重置失败时状态标成「损坏」，界面显示失败原因（`sandbox_reset_failed`），可以再试；不抛到界面层闪退。
- 重置和其他写 `files/sandbox/` 的操作（技能同步、跑命令）互斥：等正在写的写完再删。

## 复现步骤

1. 在沙箱里装一个会建只读目录的包（或 `chmod -R a-w` 一个目录）。
2. 设置里点「重置沙箱」。
3. 期望：重置完成，状态为未安装；回归时报 EACCES 后 App 闪退，或卡在半删状态。

## 边界条件

- 删除前只对 lstat 确认是目录的项按名字改成 0700（`FdSys.chmodAt`），不打开、不跟链接。
- 删到一半被挪到根目录外面的子树不跟着删。
- 目录嵌套超过上限时报错，不无限递归。
- 取消（`CancellationException`）照常向上抛，不当成失败标损坏。
- 只重置工作区（`clearWorkspaces`）时 rootfs 保留。

## 对应测试

- `app/src/test/java/ai/xianhuang/agent/cap/sandbox/RootfsInstallerTest.kt#resetDeletesReadOnlyTree` — 只读树删干净、链接目标不受影响、状态回到未安装。
- `app/src/test/java/ai/xianhuang/agent/cap/sandbox/RootfsInstallerTest.kt#resetWaitsForWritersAndLateSyncSkips` — 和写入互斥。
- `app/src/test/java/ai/xianhuang/agent/cap/sandbox/RootfsInstallerTest.kt#clearWorkspacesKeepsRootfs` — 只清工作区。
- `core/src/test/kotlin/ai/xianhuang/agent/core/cap/sandbox/RootfsExtractorTest.kt#deleteTreeDoesNotFollowLinks` — 不跟链接。
- `core/src/test/kotlin/ai/xianhuang/agent/core/cap/sandbox/RootfsExtractorTest.kt#ownerAlwaysWritable` — 解出来的目录属主可写。
- `core/src/testFixtures/kotlin/ai/xianhuang/agent/core/workspace/WorkspaceFileGateContract.kt#deleteTreeRemovesLinksNotTheirTargets` — 文件闸门删树只删链接。
- 待补：「删不掉 → 标损坏并带原因、不抛出」没有单测（`RootfsInstaller.reset` 的 catch 分支）；`WorkspaceFileGate.deleteTree` 遇只读目录的用例没有（现有只读用例走 `RootfsExtractor`）。

## 相关提交与 issue

- `a0d806cd8` 删树前先把只读目录改成可写，重置失败标为损坏并报原因、不再闪退（上游 #629）。

## 改动前必读

- 改 `app/cap/sandbox/RootfsInstaller.kt`、`core/cap/sandbox/RootfsExtractor.kt`、`core/workspace/WorkspaceFileGate.kt`、`core/workspace/FdSys.kt`、`app/cap/sandbox/AndroidFdSys.kt` 之前读这份。
- 删除逻辑同时是安全边界（不跟链接），改之前知会沙箱负责人。
