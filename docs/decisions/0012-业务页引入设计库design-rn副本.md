# 0012 业务页引入设计库 design-rn 副本

- 状态：已采纳
- 日期：2026-11-09
- 决策人：用户（2026-11-09 拍板）

## 背景

业务页要按线上小程序和 Figma 定稿（DQraXcxb3jE2SSWiaMJLzy）还原，用户要求「有组件的优先用组件」。设计库 RN 版 `design-library-rn`（`@xianhuang/design-rn`）已有导航按钮、头像角标、EditRow / FormRow / MenuRow、Tag、EmptyState、Medal 等组件，以及原稿图标、勋章图和 component 令牌，与 Figma 一一对应。[ADR 0005](0005-业务页RN公共组件复制令牌并照ui-native重写.md) 当时只复制令牌、组件照 ui-native 重写，因为 ui-native 带一串 peer 依赖。design-rn 不同：只依赖 `react-native` 和 `react-native-svg`（本仓库已有）。

约束：没有远程热更新、构建要能离线、bundle 编成 Hermes 字节码（`tools/ci/check-rn-bundle.py`）、APK 体积要可控。

## 决定

- 把 design-rn 的 `src/` 和 `src/` 里 require 到的原稿图复制到 `rn/vendor/xianhuang/design-rn/`，来源提交记在 `SOURCE.json`；用 `rn/scripts/sync-design-rn.mjs <设计库路径>` 同步，`--check` 只比较，不手改副本。
- 原稿 PNG 同步时转 WebP（勋章大图缩到 288，和 `app/src/main/assets/membership/` 一致），图从 211 张、约 4.8 MB 进 bundle 资源。
- `expo-blur.tsx` 不复制（本仓库没有 Expo Modules）。副本文件头加 `// @ts-nocheck`：上游按自己的 tsconfig 编译，本仓库开了 `noUncheckedIndexedAccess`，导出类型照常推断。
- 设计库只有浅色、颜色写死、不收 style：浅色直接用组件。深色版已请设计库维护者周巧补；补上之前是**过渡做法**：页面在 `rn/src/pages/me/design.tsx` 里换成同尺寸的自写「深色替身」，颜色取 semantic。设计库出了深色版后重新同步副本、删掉替身。
- 设计库组件自带的文案（空态等）和本仓库原有文案冲突时，保留本仓库原文；做不到的（如 EmptyState 预设文案写死）记下来请设计库加参数。
- 设计库没有的定稿组件（如 ProfileLevelBadge，Figma 1903:11584）在页面目录里照节点实现，不改副本，并告知设计库负责人补进去。

## 放弃的方案

- **git / npm 依赖**：仓库不在设计库的 workspace 里，私有仓库依赖要在构建机配凭据、离线构建会断；版本也无法像副本一样逐文件审查。
- **照组件源码在 `rn/src/ui` 重写**：工作量大、和 Figma 走样后没有基准可比；设计库更新时要人工追。
- **只复制用到的几个组件**：组件之间共享 primitives、生成的素材表和令牌，拆开等于自己维护一份分叉。

## 影响

- 业务页可以 `import { ... } from '../../../vendor/xianhuang/design-rn/src'`；组件不收 testID，单测按无障碍名字找、或在外面包一层带 testID 的 View（`rn/__tests__/helpers.ts` 的 `pressable` 已兼容）。
- 浅色页可出现设计库令牌里的十六进制颜色（颜色单测已放开 `tokens.color`），深色仍只认 semantic。
- `Tag` 需要宿主加载 LXGW WenKai TC 并调用 `configureTypography`：本仓库打包 Bold 子集（约 2.1 MB），做法见 [RN 业务页 · 字体](../dev/rn.md#字体)。
- 每加一张设计库图，APK 跟着变大；同步脚本只带被 require 到的图。
