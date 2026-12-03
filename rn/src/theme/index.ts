/**
 * 业务页主题入口。令牌和主题对象来自 xianhuang 仓库(`packages/tokens` 的 light/dark semantic、`packages/ui-native` 的主题
 * provider),由 `scripts/sync-xianhuang.mjs` 复制到 `vendor/xianhuang/`,这里不重复定义颜色。
 *
 * 页面和组件只用 `useXhTheme()`(全站 semantic:`colors`、`spacing`、`radius`、`typography`…)和 `useBiz()`
 * (在它上面加业务页的字号档,见 ./biz.ts)。深浅色只认宿主给的 scheme(晃儿设置里的外观),见 XhThemeProvider。
 */
export {
  useXhTheme,
  useXhColorScheme,
  getXhTheme,
  isXhColorScheme,
  resolveXhColorScheme,
  xhColorSchemes,
  defaultXhColorScheme,
} from '../../vendor/xianhuang/theme';
export type {
  XhTheme,
  XhColorScheme,
  XhColorSchemePreference,
  XhSemanticColors,
} from '../../vendor/xianhuang/theme';
export { XhThemeProvider } from './XhThemeProvider';
export { useBiz, bizType, alpha, splitAlpha } from './biz';
export type { Biz, BizType } from './biz';

/** 与宿主桥一致的叫法。 */
export type { XhColorScheme as ColorScheme } from '../../vendor/xianhuang/theme';
