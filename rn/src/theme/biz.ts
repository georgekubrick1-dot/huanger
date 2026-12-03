import type { TextStyle } from 'react-native';
import { useXhTheme } from '../../vendor/xianhuang/theme';
import type { XhSemanticColors, XhTheme } from '../../vendor/xianhuang/theme';

/**
 * 业务页的字号档,对照 Compose 的 `XhType`(app/.../ui/biz/XhTheme.kt,取自老版小程序令牌,375 宽的 px 当 dp)。
 * 和全站 semantic 一致的档直接用 semantic.type(pageTitle = section);卡片上的小字号 semantic 没有,沿用 Compose 的尺寸。
 * 颜色一律取当前 scheme 的 semantic 颜色,所以深色下跟着变。
 */
export type BizType = {
  /** 顶栏标题 18/24 600。 */
  pageTitle: TextStyle;
  /** 卡片、分区标题 16/22 600。 */
  title: TextStyle;
  /** 正文 14/20。 */
  body: TextStyle;
  /** 说明 12/18 次要色。 */
  caption: TextStyle;
  /** 提示 12/17 弱色。 */
  hint: TextStyle;
  /** 双列卡标题 13/17 700。 */
  cardTitle: TextStyle;
  /** 双列卡副信息 10/12 次要色。 */
  cardMeta: TextStyle;
  /** 个人页昵称 20/26 700。 */
  heroName: TextStyle;
  /** 按钮字 14/20 600。 */
  button: TextStyle;
};

const cache = new WeakMap<XhTheme, BizType>();

export function bizType(theme: XhTheme): BizType {
  const hit = cache.get(theme);
  if (hit) {
    return hit;
  }
  const c = theme.colors.text;
  const section = theme.typography.section;
  const t: BizType = {
    pageTitle: {
      fontSize: section.fontSize,
      lineHeight: 24,
      fontWeight: section.fontWeight,
      color: c.primary,
    },
    title: {
      fontSize: 16,
      lineHeight: 22,
      fontWeight: '600',
      color: c.primary,
    },
    body: { fontSize: 14, lineHeight: 20, color: c.primary },
    caption: { fontSize: 12, lineHeight: 18, color: c.secondary },
    hint: { fontSize: 12, lineHeight: 17, color: c.muted },
    cardTitle: {
      fontSize: 13,
      lineHeight: 17,
      fontWeight: '700',
      color: c.primary,
    },
    cardMeta: { fontSize: 10, lineHeight: 12, color: c.secondary },
    heroName: {
      fontSize: 20,
      lineHeight: 26,
      fontWeight: '700',
      color: c.primary,
    },
    button: { fontSize: 14, lineHeight: 20, fontWeight: '600' },
  };
  cache.set(theme, t);
  return t;
}

export type Biz = {
  theme: XhTheme;
  /** 当前 scheme 的 semantic 颜色。 */
  c: XhSemanticColors;
  type: BizType;
  isDark: boolean;
};

/** 组件里一行拿齐:主题、颜色、业务字号档。 */
export function useBiz(): Biz {
  const theme = useXhTheme();
  return {
    theme,
    c: theme.colors,
    type: bizType(theme),
    isDark: theme.isDark,
  };
}

/**
 * 令牌颜色加透明度(压暗封面、半透明底):`#RRGGBB` / `#RGB` → rgba;已经是 rgba 的乘上 [a]。
 * 用来派生令牌,不用来写新颜色。
 */
export function alpha(color: string, a: number): string {
  const k = Math.max(0, Math.min(1, a));
  const hex = /^#([0-9a-f]{3}|[0-9a-f]{6})$/i.exec(color.trim());
  if (hex) {
    let h = hex[1]!;
    if (h.length === 3) {
      h = h
        .split('')
        .map(x => x + x)
        .join('');
    }
    const n = parseInt(h, 16);
    const r = Math.floor(n / 65536) % 256;
    const g = Math.floor(n / 256) % 256;
    return `rgba(${r}, ${g}, ${n % 256}, ${k})`;
  }
  const rgba = /^rgba?\(([^)]+)\)$/i.exec(color.trim());
  if (rgba) {
    const parts = rgba[1]!.split(',').map(s => s.trim());
    const base = parts.length > 3 ? Number(parts[3]) : 1;
    const v = Math.round(base * k * 1000) / 1000;
    return `rgba(${parts[0]}, ${parts[1]}, ${parts[2]}, ${v})`;
  }
  return color;
}

/**
 * `rgba(r, g, b, a)` 拆成不透明色和透明度。react-native-svg 在 Android 上不认 stopColor 里的 alpha,
 * 整段画成实色(店铺封面因此被压暗层整块盖住),透明度要单独给 stopOpacity。其他写法原样返回、透明度 1。
 */
export function splitAlpha(c: string): [string, number] {
  const m =
    /^rgba\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)\s*\)$/i.exec(
      c.trim(),
    );
  if (!m) {
    return [c, 1];
  }
  return [
    `rgb(${m[1]}, ${m[2]}, ${m[3]})`,
    Math.max(0, Math.min(1, Number(m[4]))),
  ];
}
