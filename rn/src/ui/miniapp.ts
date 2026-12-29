/**
 * 线上小程序(`apps/tourist-miniapp-tdsign`)的组件令牌,照它的 `generated-theme.wxss`
 * 与 `subpackages/ai/xh-next-home/theme.wxss` 抄来(750 宽 rpx ÷ 2 = dp)。
 *
 * 浅色就是小程序的值;深色没有原稿,按同一个语义映射到全站 semantic 的深色(`b.c`),所以页面只取这里的名字,
 * 不自己写颜色。和 `vendor/xianhuang/tokens.ts` 的 semantic 重合的(品牌色、正文三档、页面底、线色)直接取 semantic。
 */
import { createContext, useContext, useMemo } from 'react';
import { alpha, useBiz } from '../theme';
import type { Biz } from '../theme';

export type Mini = ReturnType<typeof miniOf>;
/** 页面局部令牌覆盖；只影响 Provider 的子树，不改变全局主题。 */
export const MiniAppearanceContext = createContext<Mini | null>(null);

function miniOf(b: Biz) {
  const c = b.c;
  const dark = b.isDark;
  return {
    isDark: dark,
    color: {
      brand: c.brand.primary,
      /** 渐变的第二色(未读角标、主按钮)`--jy-scene-color-coral`。 */
      coral: c.brand.primarySoft,
      text: c.text.primary,
      secondary: c.text.secondary,
      muted: c.text.muted,
      inverse: c.text.inverse,
      page: c.background.page,
      surface: c.surface.default,
      accentSoft: c.background.accentSoft,
      border: c.border.subtle,
      /** `--jy-semantic-color-overlay` rgba(63,63,63,.66):图片上的半透明黑底、搜索框里的字。 */
      overlay: dark ? 'rgba(255, 255, 255, 0.66)' : 'rgba(63, 63, 63, 0.66)',
      /** 图上角标的底(永远深色)。 */
      scrim: 'rgba(63, 63, 63, 0.66)',
      /** `--jy-semantic-color-border-inverse` 白 72%:玻璃底。 */
      glass: dark
        ? alpha(c.surface.default, 0.72)
        : 'rgba(255, 255, 255, 0.72)',
      /** `--jy-semantic-color-border-inverse`:叠在图上的卡的细边。 */
      borderInverse: dark ? c.border.subtle : 'rgba(255, 255, 255, 0.72)',
      glassStrong: dark
        ? alpha(c.surface.default, 0.96)
        : 'rgba(255, 254, 252, 0.96)',
      dangerWash: 'rgba(141, 46, 34, 0.12)',
      shadowLow: dark ? 'rgba(0, 0, 0, 0.3)' : 'rgba(63, 63, 63, 0.06)',
      shadowMedium: dark ? 'rgba(0, 0, 0, 0.4)' : 'rgba(63, 63, 63, 0.12)',
      warning: dark ? c.status.warning.onLight : '#8D4D18',
      /**
       * 浅橙底上的标签字、景区详情的评分/图标/票价强调色:浅色同小程序警示褐 `#8D4D18`;
       * 深色用品牌橙(同发现页顶部「找晃友」选中色),不用状态黄(黄字压在褐底上发脏、和页面不搭)。
       */
      accentInk: dark ? c.brand.primary : '#8D4D18',
      warningSoft: dark ? c.status.warning.background : '#FFF6DF',
      warningBorder: dark ? c.border.subtle : '#ECD8AD',
      success: dark ? c.status.success.onLight : '#286541',
      successSoft: dark ? c.status.success.background : '#EAF5EE',
      danger: dark ? c.status.danger.onLight : '#8D2E22',
      dangerSoft: dark ? c.status.danger.background : '#FFF0ED',
      dangerBorder: dark ? c.border.subtle : '#F0CBC5',
    },
    /** 消息、通知(`--jy-component-chat-*`)。 */
    chat: {
      page: dark ? c.background.page : '#FAF7F2',
      backdropTop: dark ? c.background.page : '#FFF8EF',
      backdropBottom: dark ? c.background.page : '#FFF1DE',
      cardGlass: dark
        ? alpha(c.surface.default, 0.72)
        : 'rgba(255, 255, 255, 0.56)',
      cardGlassBorder: dark ? c.border.subtle : 'rgba(255, 255, 255, 0.82)',
      cardShadow: dark ? 'rgba(0, 0, 0, 0.3)' : 'rgba(107, 62, 38, 0.09)',
      inset: 14,
      avatar: 46,
      rowMinHeight: 74,
      rowPadV: 9,
      rowPadH: 12,
      contentGap: 11,
      titleGap: 4,
      cardGap: 9,
      cardRadius: 20,
      typeIconRadius: 20,
      searchHeight: 40,
      name: { fontSize: 18, lineHeight: 26, fontWeight: '600' as const },
      preview: { fontSize: 16, lineHeight: 26, fontWeight: '400' as const },
      time: { fontSize: 14, lineHeight: 22, fontWeight: '400' as const },
      label: { fontSize: 12, lineHeight: 18, fontWeight: '500' as const },
      action: { fontSize: 16, lineHeight: 22, fontWeight: '500' as const },
    },
    /** 首页 / 发现(xh-next-home 的 `--xh-next-*` 与 `--jy-scene-home-*`)。 */
    home: {
      page: dark ? c.background.page : '#FAF6F0',
      ink: dark ? c.text.primary : '#232323',
      neutral600: dark ? c.text.secondary : '#656565',
      neutral500: dark ? c.text.muted : '#909090',
      neutral100: dark ? c.surface.neutral : '#E5E5E5',
      card: dark ? c.surface.default : '#FFFFFF',
      tagBg: dark ? c.background.accentSoft : '#FFE8DA',
      /** 浅橙底标签字:深浅都用品牌橙(同发现页顶部「找晃友」选中色)。 */
      tagInk: c.brand.primary,
      routeCardBg: dark ? c.surface.default : '#F8F5EE',
      routeCardBorder: dark ? c.border.subtle : '#FFFEFA',
      /** 首页导航搜索框底 `--jy-scene-home-landing-nav-search-background`。 */
      searchBg: dark ? c.surface.default : '#FFFEF9',
      /** 发现页搜索框:浅色浅橙,深色用卡片灰(浅橙在深色下是褐色,发脏)。 */
      searchField: dark ? c.surface.default : c.background.accentSoft,
      ledgerLine: dark ? c.border.subtle : 'rgba(211, 205, 194, 0.8)',
      /** 找晃友卡(组件库 BuddyProfileCard `tokens.color.dark` / `border` / `placeholder`)。 */
      buddyCard: dark ? c.surface.default : '#404040',
      buddyBio: dark ? c.text.secondary : '#E5E5E5',
      buddyMuted: dark ? c.text.muted : '#C0C0C0',
      /** 店铺页 `treasure-shop-card`(`--jy-scene-home-shop-*`):边线、次要字。 */
      shopBorder: dark ? c.border.subtle : '#E4E0D9',
      shopMuted: dark ? c.text.muted : 'rgba(35, 35, 35, 0.48)',
    },
    space: { xs: 4, sm: 8, md: 12, lg: 16, xl: 20, xxl: 24, xxxl: 32 },
    radius: { sm: 8, md: 12, lg: 16, xl: 20, pill: 999 },
    font: { caption: 12, assist: 14, body: 16, section: 18, title: 22 },
    touch: 44,
  };
}

/** 页面里一行拿齐小程序令牌(跟着深浅色变)。 */
export function useMini(): Mini {
  const b = useBiz();
  const local = useContext(MiniAppearanceContext);
  const defaults = useMemo(() => miniOf(b), [b.theme]); // eslint-disable-line react-hooks/exhaustive-deps
  return local ?? defaults;
}

/**
 * 小程序消息时间(北京时间,`formatBeijingMessageTime`):今天「HH:mm」,昨天「昨天 HH:mm」,更早「M/D HH:mm」。
 */
export function messageTime(
  iso: string | null | undefined,
  now: number = Date.now(),
): string {
  if (iso == null || iso === '') {
    return '';
  }
  const t = Date.parse(iso);
  if (Number.isNaN(t)) {
    return '';
  }
  const off = 8 * 3600 * 1000;
  const day = 24 * 3600 * 1000;
  const d = new Date(t + off);
  const p2 = (n: number) => String(n).padStart(2, '0');
  const clock = `${p2(d.getUTCHours())}:${p2(d.getUTCMinutes())}`;
  const diff = Math.floor((now + off) / day) - Math.floor((t + off) / day);
  if (diff === 0) {
    return clock;
  }
  if (diff === 1) {
    return `昨天 ${clock}`;
  }
  return `${d.getUTCMonth() + 1}/${d.getUTCDate()} ${clock}`;
}

/** 收藏时间(小程序 favorites `favoriteTime`,北京时间):今天 / 昨天 HH:mm,今年「M月D日」,往年「YYYY年M月D日」。 */
export function favoriteTime(
  iso: string | null | undefined,
  now: number = Date.now(),
): string {
  if (iso == null || iso === '') {
    return '';
  }
  const t = Date.parse(iso);
  if (Number.isNaN(t)) {
    return '';
  }
  const off = 8 * 3600 * 1000;
  const day = 24 * 3600 * 1000;
  const d = new Date(t + off);
  const n = new Date(now + off);
  const p2 = (x: number) => String(x).padStart(2, '0');
  const diff = Math.max(
    0,
    Math.floor((now + off) / day) - Math.floor((t + off) / day),
  );
  const clock = `${p2(d.getUTCHours())}:${p2(d.getUTCMinutes())}`;
  if (diff === 0) {
    return `今天 ${clock}`;
  }
  if (diff === 1) {
    return `昨天 ${clock}`;
  }
  const md = `${d.getUTCMonth() + 1}月${d.getUTCDate()}日`;
  return d.getUTCFullYear() === n.getUTCFullYear()
    ? md
    : `${d.getUTCFullYear()}年${md}`;
}
