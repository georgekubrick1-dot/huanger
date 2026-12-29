import React from 'react';
import Svg, { Path } from 'react-native-svg';

/**
 * 业务页用到的线条图标,路径照 Compose 的 `HuangerIcons`(app/.../ui/theme/Icons.kt,24×24 视框、圆头圆角描边),
 * 两边画出来一样。颜色由调用方从令牌取。
 */
const PATHS = {
  back: { d: ['M15 5 l-7 7 l7 7'] },
  forward: { d: ['M9 5 l7 7 l-7 7'] },
  chevron: { d: ['M9 6 l6 6 l-6 6'], width: 2 },
  close: { d: ['M6 6 l12 12 M18 6 L6 18'], width: 2 },
  check: { d: ['M5 12.5 l4.5 4.5 L19 7.5'], width: 2.2 },
  plus: { d: ['M12 5 v14 M5 12 h14'] },
  search: { d: ['M4 11 a7 7 0 1 0 14 0 a7 7 0 1 0 -14 0', 'M20 20 l-4 -4'] },
  refresh: { d: ['M19.5 12 a7.5 7.5 0 1 1 -2.2 -5.3', 'M19.5 4.5 v4 h-4'] },
  trash: { d: ['M4 7 h16 M9 7 V4.5 h6 V7', 'M6.5 7 l1 13 h9 l1 -13'] },
  leaf: { d: ['M5 19 c0 -8 5 -13 14 -14 c0 9 -5 14 -13 14', 'M5 19 l7 -7'] },
  clock: { d: ['M3 12 a9 9 0 1 0 18 0 a9 9 0 1 0 -18 0', 'M12 7 v5 l3 2'] },
  alarm: {
    d: [
      'M5 13 a7 7 0 1 0 14 0 a7 7 0 1 0 -14 0',
      'M12 10 v3 l2 1.5 M5 4 L2.5 6.5 M19 4 l2.5 2.5',
    ],
  },
  pin: {
    d: ['M9 3.5 h6 M10 3.5 v5.5 l-3 3.5 h10 l-3 -3.5 V3.5', 'M12 12.5 V20.5'],
  },
  heart: {
    d: [
      'M12 20.5 s-8 -4.6 -8 -10.4 A4.6 4.6 0 0 1 12 7 a4.6 4.6 0 0 1 8 3.1 c0 5.8 -8 10.4 -8 10.4 z',
    ],
  },
  bell: {
    d: ['M18 16 V11 a6 6 0 1 0 -12 0 v5 l-2 2 h16 z M10 20.5 a2 2 0 0 0 4 0'],
  },
  route: {
    d: [
      'M3.5 18 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0',
      'M15.5 6 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0',
      'M8.5 18 H15 a3 3 0 0 0 0 -6 H9 a3 3 0 0 1 0 -6 h6.5',
    ],
  },
  share: {
    d: ['M12 15 V3.5 M7.5 8 L12 3.5 L16.5 8', 'M8 11 H6 v9 h12 v-9 h-2'],
  },
  /** 三个圆点连线的分享(路线详情设计稿)。 */
  shareNodes: {
    d: [
      'M15.5 6 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0',
      'M3.5 12 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0',
      'M15.5 18 a2.5 2.5 0 1 0 5 0 a2.5 2.5 0 1 0 -5 0',
      'M8.2 10.8 L15.8 7.2 M8.2 13.2 L15.8 16.8',
    ],
  },
  home: { d: ['M4 11 l8 -6.5 l8 6.5 M6.5 9.5 V19 h11 V9.5'] },
  more: {
    d: [
      'M4.7 12 a1.3 1.3 0 1 0 2.6 0 a1.3 1.3 0 1 0 -2.6 0',
      'M10.7 12 a1.3 1.3 0 1 0 2.6 0 a1.3 1.3 0 1 0 -2.6 0',
      'M16.7 12 a1.3 1.3 0 1 0 2.6 0 a1.3 1.3 0 1 0 -2.6 0',
    ],
  },
  star: {
    d: [
      'M12 4.5 l2.3 4.7 l5.2 0.8 l-3.8 3.6 l0.9 5.1 L12 16.3 l-4.6 2.4 l0.9 -5.1 L4.5 10 l5.2 -0.8 z',
    ],
  },
  person: {
    d: ['M12 12 a4 4 0 1 0 0 -8 a4 4 0 1 0 0 8', 'M4 21 a8 8 0 0 1 16 0'],
    width: 1.8,
  },
  /** 以下几个照小程序 TDesign 图标的形(chat / location / ticket / error-circle),小程序复刻页用。 */
  chat: {
    d: [
      'M4 5.5 h16 v11 H10 l-4.5 3.5 V16.5 H4 z',
      'M8.5 11 h0.5 M12 11 h0.5 M15.5 11 h0.5',
    ],
  },
  location: {
    d: [
      'M12 21 s-6.5 -6.2 -6.5 -11 a6.5 6.5 0 0 1 13 0 c0 4.8 -6.5 11 -6.5 11 z',
      'M9.8 10 a2.2 2.2 0 1 0 4.4 0 a2.2 2.2 0 1 0 -4.4 0',
    ],
  },
  ticket: {
    d: [
      'M3.5 7 h17 v3 a2 2 0 0 0 0 4 v3 h-17 v-3 a2 2 0 0 0 0 -4 z',
      'M14 7 v10',
    ],
  },
  error: {
    d: ['M3 12 a9 9 0 1 0 18 0 a9 9 0 1 0 -18 0', 'M12 7.5 v5.5 M12 16 v0.5'],
  },
  /** 小程序 TDesign order / check-circle(报名管理的「审核概览」「全部处理」)。 */
  order: {
    d: ['M4 6 h3 M4 12 h3 M4 18 h3', 'M10 6 h10 M10 12 h10 M10 18 h10'],
  },
  checkCircle: {
    d: ['M3 12 a9 9 0 1 0 18 0 a9 9 0 1 0 -18 0', 'M8 12.2 l2.8 2.8 l5.2 -5.6'],
  },
  closeCircle: {
    d: ['M3 12 a9 9 0 1 0 18 0 a9 9 0 1 0 -18 0', 'M9 9 l6 6 M15 9 l-6 6'],
  },
  /** 以下几个照路线详情设计稿(人均费用的钱币叠、复制行程、状态行、同行要求)。 */
  coins: {
    d: [
      'M5 6.5 a7 2.5 0 1 0 14 0 a7 2.5 0 1 0 -14 0',
      'M5 6.5 v11 a7 2.5 0 0 0 14 0 v-11',
      'M5 12 a7 2.5 0 0 0 14 0',
    ],
  },
  copy: { d: ['M8.5 8 h10.5 v12 H8.5 z', 'M5 16 V4 h10.5'] },
  info: {
    d: ['M3 12 a9 9 0 1 0 18 0 a9 9 0 1 0 -18 0', 'M12 11 v5.5 M12 7.5 v0.5'],
  },
  group: {
    d: [
      'M9 11 a3.5 3.5 0 1 0 0 -7 a3.5 3.5 0 1 0 0 7',
      'M2.5 20 a6.5 6.5 0 0 1 13 0',
      'M15 4.4 a3.5 3.5 0 0 1 0 6.3',
      'M17.5 14 a6.5 6.5 0 0 1 4 6',
    ],
  },
} as const satisfies Record<string, { d: readonly string[]; width?: number }>;

export type XhIconName = keyof typeof PATHS;
export const xhIconNames = Object.keys(PATHS) as XhIconName[];

/** Compose `HuangerSize.IconStroke`。 */
const STROKE = 1.7;

type Props = {
  name: XhIconName;
  color: string;
  size?: number;
  /** 填充(收藏的实心心);默认只描边。 */
  fill?: string;
  testID?: string;
};

export function XhIcon({ name, color, size = 22, fill, testID }: Props) {
  const p: { d: readonly string[]; width?: number } = PATHS[name];
  return (
    <Svg
      testID={testID}
      width={size}
      height={size}
      viewBox="0 0 24 24"
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
    >
      {p.d.map(d => (
        <Path
          key={d}
          d={d}
          fill={fill ?? 'none'}
          stroke={color}
          strokeWidth={p.width ?? STROKE}
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      ))}
    </Svg>
  );
}
