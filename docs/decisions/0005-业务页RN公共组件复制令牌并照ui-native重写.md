# 0005 业务页 RN 公共组件：复制令牌与主题 provider，组件照 ui-native 重写

- 状态：已采纳
- 日期：2026-11-09
- 决策人：T3（0.6.8 业务页 RN 重构的组件子任务），落地见 [RN 业务页](../dev/rn.md)

## 背景

业务页的 RN 公共组件要用 xianhuang 仓库的设计令牌和主题，并跟随深浅色。xianhuang 的 `packages/tokens` 1.10.0 起有全站 light/dark semantic，`packages/ui-native` 有 RN 主题 provider 和一批组件（heroui-native 1.0.8 + uniwind）。App 仓库的 `rn/` 是独立的 pnpm 工程，不在 xianhuang 的 workspace 里；ui-native 的组件读 component 片段令牌，而片段只有浅色值。

## 决定

- 令牌生成物和主题 provider 的三个文件按原样复制到 `rn/vendor/xianhuang/`（只把 import 改成相对路径），由 `rn/scripts/sync-xianhuang.mjs` 生成并记下来源提交，不手改；令牌变了重跑脚本。
- 业务页公共组件在 `rn/src/ui/` 里自己写：尺寸照 Compose 业务组件和 ui-native 对应组件，颜色一律取当前 scheme 的 semantic；不引入 heroui-native、uniwind、@gorhom/bottom-sheet。
- 弹层用 RN 自带的 Modal，渐变用已有的 react-native-svg。

## 放弃的方案

- **`file:` 引用整个 `@xianhuang/ui-native`**：要带上 heroui-native、uniwind、tailwind-variants、@gorhom/bottom-sheet、expo-blur 等 peer，uniwind 还要接 Metro 和 CSS 生成；组件本身读的是只有浅色的 component 令牌，深色下颜色不对，接进来也要改。
- **`file:` 引用 `@xianhuang/tokens` 包**：要求两个仓库在固定的相对位置，CI 和别的克隆拿不到；复制单个生成物更稳，来源提交可追。
- **heroui-native 只用不带样式的部分**：仍要 uniwind 的 className 体系，和这边全用 StyleSheet + 令牌两套并存。

## 影响

- xianhuang 那边令牌或 provider 变了，这边不会自动跟上：发版前对照 `rn/vendor/xianhuang/SOURCE.json` 的提交，需要时重跑同步脚本。
- ui-native 以后补了深色的 component 令牌、或 App 仓库能直接用 xianhuang 的 workspace 包时，可以改成直接引用，届时另写一篇。
- APK 里不多带 heroui-native、uniwind 的 JS 和原生库。
