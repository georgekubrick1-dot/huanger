import React from 'react';
import Svg, { Path } from 'react-native-svg';
import type { Biz } from '../../theme';

/*
 * 会员中心定稿(2026-11-13「深色 · 源 Tokens」「浅色 · 源 Tokens」两张 375 宽设计稿)的颜色。
 * 设计稿是两套独立定稿,颜色不在全站 semantic 里,集中放这里;页面其余地方仍取 semantic。
 */
export const MEMBER_DARK = {
  page: '#232323',
  heroStart: '#232323',
  heroMiddle: '#4B3329',
  heroEnd: '#F19665',
  card: '#404040',
  cardBorder: '#795B49',
  cardEar: '#4B3329',
  ink: '#E5E5E5',
  secondary: '#C0C0C0',
  accentText: '#F19665',
  pillText: '#FB8149',
  barFill: '#F19665',
  barTrack: '#4B3329',
  buttonBg: '#4B3329',
  buttonText: '#E5E5E5',
  divider: '#555555',
  chevron: '#FFFFFF',
  level: '#F19665',
  iconAccent: '#FD6715',
  backBg: '#FFFFFF',
  backInk: '#232323',
} as const;

export const MEMBER_LIGHT = {
  page: '#FAF6F0',
  heroStart: '#FAF6F0',
  heroMiddle: '#FFE8DA',
  heroEnd: '#FD6715',
  card: '#FFFFFF',
  cardBorder: '#FFFFFF',
  cardEar: '#FFE8DA',
  ink: '#232323',
  secondary: '#656565',
  accentText: '#9D5A1C',
  pillText: '#FD6715',
  barFill: '#FD6715',
  barTrack: '#FFE8DA',
  buttonBg: '#FBEBE2',
  buttonText: '#714020',
  divider: '#E5E5E5',
  chevron: '#909090',
  level: '#FD6715',
  iconAccent: '#FD6715',
  backBg: '#FFFFFF',
  backInk: '#232323',
} as const;

export type MemberLook = {
  [K in keyof typeof MEMBER_DARK]: string;
} & {
  dark: boolean;
  /** 总等级胶囊底:深色是 #F19665 22% 透明。 */
  pillBg: string;
  /** 顶部棋盘格的白色透明度。 */
  checker: number;
};

export function memberLook(b: Biz): MemberLook {
  return b.isDark
    ? {
        ...MEMBER_DARK,
        dark: true,
        pillBg: 'rgba(241, 150, 101, 0.22)',
        checker: 0.04,
      }
    : { ...MEMBER_LIGHT, dark: false, pillBg: '#FFE8DA', checker: 0.11 };
}

/** 定稿里的小图标(16 视框,1.07 线宽),原样取自设计稿路径。 */
type IconName = 'radio' | 'map' | 'spark';

const ICONS: Record<
  IconName,
  { box: string; ink: string[]; accent: string[] }
> = {
  radio: {
    box: '34 446 16 16',
    ink: [
      'M37 451.857H47C47.789 451.857 48.4286 452.497 48.4286 453.286V459C48.4286 459.789 47.789 460.429 47 460.429H37C36.211 460.429 35.5714 459.789 35.5714 459V453.286C35.5714 452.497 36.211 451.857 37 451.857Z',
      'M38.4286 451.857L43.4286 448.107',
      'M41.4643 456.143C41.4643 457.228 40.5848 458.107 39.5 458.107C38.4151 458.107 37.5357 457.228 37.5357 456.143C37.5357 455.058 38.4151 454.179 39.5 454.179C40.5848 454.179 41.4643 455.058 41.4643 456.143Z',
    ],
    accent: ['M43.4286 454.714H46.2857M43.4286 457.571H46.2857'],
  },
  map: {
    box: '34 547 16 16',
    ink: [
      'M35.5714 550.357L39.5 548.929L44.1429 550.357L48.4286 548.929V559.643L44.1429 561.071L39.5 559.643L35.5714 561.071V550.357Z',
      'M39.5 548.929V559.643M44.1429 550.357V561.071',
    ],
    accent: [
      'M37.2143 556.214C38.5714 554 40.0714 556.643 41.7857 555.429C43.5 554 44.6429 555.286 46.6429 553.429',
    ],
  },
  spark: {
    box: '34 648 16 16',
    ink: [
      'M41.2857 650.286C41.7857 653.571 43.7143 655.5 47 656C43.7143 656.5 41.7857 658.429 41.2857 661.714C40.7857 658.429 38.8571 656.5 35.5714 656C38.8571 655.5 40.7857 653.571 41.2857 650.286Z',
    ],
    accent: [
      'M47 649.214V650.643M47 650.643V652.071M47 650.643H45.5714M47 650.643H48.4286',
    ],
  },
};

export function MemberIcon({
  name,
  look,
  size = 16,
}: {
  name: IconName;
  look: MemberLook;
  size?: number;
}) {
  const icon = ICONS[name];
  const line = (d: string, stroke: string) => (
    <Path
      key={d}
      d={d}
      stroke={stroke}
      strokeWidth={1.07143}
      strokeLinecap="round"
      strokeLinejoin="round"
      fill="none"
    />
  );
  return (
    <Svg
      width={size}
      height={size}
      viewBox={icon.box}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
    >
      {icon.ink.map(d => line(d, look.ink))}
      {icon.accent.map(d => line(d, look.iconAccent))}
    </Svg>
  );
}

/** 「2,480」。 */
export function thousands(n: number): string {
  const s = String(Math.max(0, Math.round(n)));
  return s.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
}
