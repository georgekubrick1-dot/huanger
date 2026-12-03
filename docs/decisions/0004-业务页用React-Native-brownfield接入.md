# 0004 业务页用 React Native，brownfield 接入现有 App

- 状态：已采纳
- 日期：2026-11-09
- 决策人：用户 2026-11-09 拍板（业务页改用 RN 重写）；框架落地见 [RN 业务页](../dev/rn.md)

## 背景

业务页（发现、安排、晃友、我的及详情页，约 8200 行 Compose）要和 xianhuang 仓库的移动端（Expo 56、RN 0.85、heroui-native + uniwind、`packages/tokens`）共用设计令牌和组件，并且要跟随深浅色。对话页、设置页、任务、无障碍、虚拟屏都是 Compose 与原生代码，不在这次范围。App 原来是 AGP 8.7.3、Gradle 8.11.1，release 出 universal 和 arm64 两个包，另有旧包名过渡版。

## 决定

- 在本仓库新建 `rn/` 子工程（pnpm），RN 0.85.3 新架构 + Hermes + React 19.2.3，以 brownfield 方式接入 `:app`：`settings.gradle.kts` 从 `rn/node_modules` includeBuild RN 的 Gradle 插件并自动链接，`:app` 应用 `com.facebook.react`。
- 为满足 RN 0.85 的最低要求，AGP 升到 8.12.0、Gradle 升到 8.14.3；Kotlin 2.1.20 不变。
- 每个构建类型都把 JS bundle 编成 Hermes 字节码打进 APK，不做远程热更新。
- 原生能力只经一个 TurboModule「XhHost」（登录态与令牌、API 基址、业务 HTTP、导航、点数会员、深浅色、外链），页面不直连第三方、不自己存令牌。
- RN 页放进 Compose：`RnPage(name, props)` 包一个 ReactSurface，`ReactHost` 第一次打开时才建。
- 迁移期间用开发者开关 `rnBizPages`（默认关、正式包恒关）切新旧实现，旧 Compose 页保留作回退。路线宣发版（需求 24–29，2026-11-09）起开发包默认开，旧 Compose 页冻结。
- APK 只带 `arm64-v8a` 和 `armeabi-v7a`：universal 包不再带 x86 / x86_64。

## 放弃的方案

- **单独的 RN Activity / 整个 App 换成 RN 宿主**：业务页和对话页之间有底栏收拢动画、页面栈、返回键等共用逻辑，拆成两个 Activity 要重写导航；brownfield 嵌在 Compose 里改动最小。
- **引入 Expo Modules**：现有页面用不到 Expo 的原生模块，引入要多一套 autolinking 和几 MB 原生库；等真有需要再加。
- **旧架构（Bridge）**：RN 0.82 起不再支持关掉新架构。
- **universal 包照旧带四种架构**：RN 每个架构约 5–6 MB，四种全带比只带 arm 多约 21 MB；「别的库全带、RN 只带 arm」会让 x86 手机选中缺 RN 库的目录、一打开 RN 页就崩。x86 手机已基本没有，取只带 arm。
- **业务页直接用系统 `useColorScheme`**：用户在晃儿设置里选了一直浅色 / 深色时要以设置为准；所以深浅色由宿主经桥推送，并覆盖 RN 的 Appearance 模块。

## 影响

- 任何 Gradle 构建前都要先在 `rn/` 装依赖（Node 22.11+、pnpm）；CI、合版门禁、发版脚本都已加上。构建要 NDK 27.1 与 CMake 3.22.1。
- APK 体积增加（数字见 [RN 业务页 · 体积](../dev/rn.md#体积)），x86 / x86_64 设备不再能装 universal 包。
- 新的第三方组件（React Native、Hermes、Fresco、SoLoader 等）已写进 `licenses/THIRD_PARTY_NOTICES.md` 与许可证页。
- 后续页面子任务都走同一个桥；改桥的已有方法语义要同步所有页面。
