/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
/**
 * @xianhuang/design-rn/v2 — Figma 闲晃 App 2.0 (DQraXcxb3jE2SSWiaMJLzy).
 *
 * Everything here is generated from the Figma file (see tools/ in the design repo):
 * - Tokens: Figma variables → `lightTheme` / `darkTheme` / `palette` / `space` / `radius` / `themeTypography` / `effects`.
 * - Icons: 「03 · Icons 图标库」 → `<XhIcon name="memory-28" />`.
 * - Medals: `<MedalSmall category="吃货" level="L3" />`, `<MedalLarge … />` (two separate components, no size prop).
 * - Components: every component set of 「02 · Components」 as a typed component with the Figma property names,
 *   e.g. `<Button 类型="主要" 尺寸="小" 文案="提交决定" onPress={…} />`. Skin comes from `SkinProvider`.
 */
import React from 'react';
import {Text as RNText, type TextStyle} from 'react-native';
import {useSkin, type Skin} from '../skin';
import {darkTheme, lightTheme, themeTypography, type ThemeColorKey} from './theme-tokens';
import {fontFor} from './fonts';
export {SkinProvider, useSkin, type Skin} from '../skin';
export {lightTheme, darkTheme, themeColors, themeTypography, palette, space, radius, effects, type ThemeColorKey, type EffectName} from './theme-tokens';
export {iconLibrary, type IconName} from './icons.generated';
export {configureV2Fonts} from './fonts';
export {XhIcon, type XhIconProps} from './icon';
export {MedalSmall, MedalLarge, type MedalCategory, type MedalLevel} from './medal';
export {XhComponent, type XhComponentProps} from './renderer';
export {componentLibrary} from './components.generated';
export * from './generated';

export type ThemeColors = {readonly [K in ThemeColorKey]: string};
export type TypographyName = keyof typeof themeTypography;
/** Theme colors of the current skin (from `SkinProvider`). */
export function useThemeColors(): ThemeColors { return useSkin() === 'dark' ? darkTheme : lightTheme; }
export function themeFor(skin: Skin): ThemeColors { return skin === 'dark' ? darkTheme : lightTheme; }

export interface XhTextProps { children: React.ReactNode; variant?: TypographyName; color?: ThemeColorKey; numberOfLines?: number }
/** Text in a Figma text style and theme color, for page-level text outside the components. */
export function XhText({children, variant = 'body13', color = 'textPrimary', numberOfLines}: XhTextProps) {
  const c = useThemeColors();
  const t = themeTypography[variant] as {fontSize: number; lineHeight: number | null; fontWeight: string; handwritten: boolean};
  const style: TextStyle = {fontSize: t.fontSize, lineHeight: t.lineHeight ?? undefined, fontWeight: t.fontWeight as TextStyle['fontWeight'], fontFamily: fontFor(t.fontWeight, t.handwritten), color: c[color]};
  return <RNText numberOfLines={numberOfLines} style={style}>{children}</RNText>;
}
