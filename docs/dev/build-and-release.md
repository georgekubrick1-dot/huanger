# 构建、验证与发布

本说明对应 0.4.0（versionCode 66）的公司版本，0.4.0 是后续开发的基线。源码提交、APK 构建、真机验收和生产发布分别记录。

## 环境与源码

- JDK 17、Android SDK Platform 36、NDK 27.1.12297006、CMake 3.22.1；使用仓库内的 Gradle Wrapper。
- Node 22.11+ 与 pnpm 10：任何 Gradle 构建前先执行 `cd rn && pnpm install --frozen-lockfile`（业务页的 React Native 子工程，见 [RN 业务页](rn.md)）。
- 在 `local.properties` 写入 SDK 路径，或设置 ANDROID_HOME。该文件不提交。
- CLI 测试使用 Python 3.10+；远程中继测试另需 Go，版本见 `tools/relay/go.mod`。
- 原生程序与运行环境已经随源码提供；需要重建时按[沙箱构建说明](../../tools/sandbox/README.md)执行。

检出源码：

```sh
git clone <本仓库地址> huanger
cd huanger
```

主分支为 `main`，从 0.3.8 公司源码清理版建立独立的初始提交。旧工作目录中 0.3.9–0.3.10 的改动已逐个提交移植到 main，并以 0.4.0（66）发布，作为新基线；不要合并原项目的提交历史。

## 构建

```sh
./gradlew :app:assembleDebug
./gradlew :app:assemblePerf
./gradlew :app:assembleRelease
```

- `debug`：调试包。加 `-PdevInstall` 时包名为 `xianhuang.mobile.dev`，可与正式包并存。
- 真机用例的测试包（`:app:assembleDebugAndroidTest`）包名是被测包名后面加 `.test`：在真机上一律带 `-PdevInstall`，装成 `xianhuang.mobile.dev.test`；不带就是 `xianhuang.mobile.test`，会盖掉机上原有的同名测试包（0.7.3.16 在 vivo 上发生过一次）。测试包里没有用户数据，盖掉了从仓库重打即可。
- `perf`：不可调试、可性能采样，使用调试签名；不作为正式升级包。加 `-PdevInstall` 同样装成 `.dev` 包，用来真机验收 R8 后的发布包行为而不覆盖正式包。
- `release`：从本机 `signing/keystore-mobile.properties` 读取正式签名；没有签名配置时产出未签名包。
- perf/release 会生成 universal 和 arm64-v8a 两个完整 APK（另有不发布的 armeabi-v7a 包）；universal 只带 arm64-v8a 与 armeabi-v7a；沙箱仅在 arm64 上可用。0.7.1 起两份都发布，新版 App 在 arm64 设备上下 arm64 包，并可只下增量补丁，见 [APK 增量更新与 arm64 小包](apk-delta.md)。
- 每个构建类型都把业务页的 JS bundle 编成 Hermes 字节码打进 APK，`tools/ci/check-rn-bundle.py` 可检查，见 [RN 业务页](rn.md#构建与打包)。
- 版本在 `app/build.gradle.kts`；构建标识从当前 Git 提交生成。签名、会话、服务器密钥不提交。

## 自动检查

```sh
./gradlew :core:test :app:testDebugUnitTest
(cd rn && pnpm typecheck && pnpm lint && pnpm test)
./gradlew :core:cliTest
./gradlew :core:relayTest
./gradlew updateReadme
```

按改动选检查；CLI 和 relay 需要相应工具链。README 的知识和服务商清单来自源码；翻译同时更新正文及指纹。版权声明的根文件与 APK 资源必须一致，由 `LicensesTest` 检查。

## 真机验收

使用专用测试设备，记录机型、系统、包名、版本、提交与证据。至少检查改动涉及的界面和路径；涉及手机操作时再覆盖无障碍、配对、虚拟屏、接管与任务结果。不能用编译、单测或模型列表返回代替真实任务成功。评测入口见 eval；发版前的固定题库按 晃儿真机任务评测 跑，结论写进发版实测报告。


## 持续集成

`.github/workflows/ci.yml` 参照上游 Mika 的四组检查（仓库只读权限 `contents: read`，不需要任何密钥）。本地可逐项复现：

- core（JVM）：`./gradlew :core:test`
- CLI（Python 3.10+）：`./gradlew :core:cliTest -PhuangerPython=python3`
- Android：`./gradlew :app:testDebugUnitTest :app:assembleDebug`
- RN 业务页（Node、pnpm）：在 `rn/` 下 `pnpm typecheck && pnpm lint && pnpm test`
- relay（Go）：`./gradlew :core:relayTest`

`.gitattributes` 把文本文件固定为 LF（`gradlew.bat` 为 CRLF）：金样、提示词和 README 按字节比较，换行随平台变化会让测试对不上。

