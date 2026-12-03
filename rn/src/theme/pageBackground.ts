import type { XhTheme } from './index';

/** 发现、安排、晃友共用窗影图(assets/home/window-*.webp)的底部实色(0.6.18.4)。 */
export const TAB_PAGE_LIGHT = '#FCF8F3';
export const TAB_PAGE_DARK = '#121212';
export function tabPageColor(dark: boolean): string {
  return dark ? TAB_PAGE_DARK : TAB_PAGE_LIGHT;
}

/** 安排页浅色实底(原生 RnPageColors.PlanLight 与此一致)。 */
export const planLightPage = TAB_PAGE_LIGHT;

/** 共用窗影背景的三个 Tab 页。 */
const TAB_PAGES = new Set(['XhDiscover', 'XhPlan', 'XhFriends']);

/** 每张 RN surface 的过渡实底:三个 Tab 页取窗影图底部实色,切页时不闪别的底;其余跟 semantic。 */
export function rnPageBackground(theme: XhTheme, name?: string): string {
  if (name && TAB_PAGES.has(name)) return tabPageColor(theme.isDark);
  if (theme.isDark && name === 'XhMe') return '#232323';
  return theme.colors.background.page;
}
