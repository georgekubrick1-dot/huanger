/**
 * 设计库 2.0(`@xianhuang/design-rn/v2`,副本在 vendor/xianhuang/design-rn/src/v2)接到业务页的薄适配层。
 * 页面直接用 v2 的组件(Button / Tab / Tag;勋章图用 App 自带的 MedalImage);这里只放设计库没有、页面又要的两样:
 * - `V2Text`:按 Figma 文字样式(themeTypography)+ 主题色画文字,比 v2 的 XhText 多收 style / testID;
 * - `useV2Skin()`:业务页深浅色(宿主给的 scheme)换成设计库皮肤。
 */
import React from 'react';
import { Text } from 'react-native';
import type { StyleProp, TextStyle } from 'react-native';
import {
  themeFor,
  themeTypography,
} from '../../vendor/xianhuang/design-rn/src/v2';
import type {
  Skin,
  ThemeColorKey,
  ThemeColors,
  TypographyName,
} from '../../vendor/xianhuang/design-rn/src/v2';
import { fontFor } from '../../vendor/xianhuang/design-rn/src/v2/fonts';
import { useBiz } from '../theme';

export {
  SkinProvider,
  Button as V2Button,
  Tab as V2Tab,
  Tag as V2Tag,
  radius as v2Radius,
  space as v2Space,
} from '../../vendor/xianhuang/design-rn/src/v2';

/** 业务页当前深浅色对应的设计库皮肤和主题色。 */
export function useV2Skin(): { skin: Skin; c: ThemeColors } {
  const skin: Skin = useBiz().isDark ? 'dark' : 'light';
  return { skin, c: themeFor(skin) };
}

type Typo = {
  fontSize: number;
  lineHeight: number | null;
  fontWeight: string;
  handwritten: boolean;
};

/** 某个 Figma 文字样式的 RN 样式(字号、行高、字重;正文用系统字体,手写体用霞鹜文楷)。 */
export function v2Type(variant: TypographyName): TextStyle {
  const t = themeTypography[variant] as Typo;
  return {
    fontSize: t.fontSize,
    lineHeight: t.lineHeight ?? undefined,
    fontWeight: t.fontWeight as TextStyle['fontWeight'],
    fontFamily: fontFor(t.fontWeight, t.handwritten),
    includeFontPadding: false,
  };
}

export function V2Text({
  children,
  variant = 'body13',
  color = 'textPrimary',
  numberOfLines,
  style,
  testID,
}: {
  children: React.ReactNode;
  variant?: TypographyName;
  color?: ThemeColorKey;
  numberOfLines?: number;
  style?: StyleProp<TextStyle>;
  testID?: string;
}) {
  const { c } = useV2Skin();
  return (
    <Text
      testID={testID}
      numberOfLines={numberOfLines}
      style={[v2Type(variant), { color: c[color] }, style]}
    >
      {children}
    </Text>
  );
}
