import { useMini } from '../../ui/miniapp';

/** Figma 09/10 的页面局部语义色；不修改应用级 theme 或设计库副本。 */
export const discoverColors = {
  light: {
    page: '#FAF6F0',
    surface: '#FFFFFF',
    text: '#232323',
    secondary: '#656565',
    muted: '#909090',
    accentSoft: '#FFE8DA',
    border: '#E5E5E5',
    search: 'rgba(255, 255, 255, 0.58)',
  },
  dark: {
    page: '#232323',
    surface: '#404040',
    text: '#E5E5E5',
    secondary: '#C0C0C0',
    muted: '#909090',
    accentSoft: '#4B3329',
    border: '#404040',
    search: 'rgba(64, 64, 64, 0.48)',
  },
} as const;

export function useDiscoverAppearance() {
  const m = useMini();
  const c = discoverColors[m.isDark ? 'dark' : 'light'];
  return {
    ...m,
    color: {
      ...m.color,
      ...c,
      brand: '#FD6715',
      warning: '#FD6715',
      accentInk: '#FD6715',
    },
    home: {
      ...m.home,
      page: c.page,
      ink: c.text,
      card: c.surface,
      searchField: c.search,
      routeCardBg: c.surface,
      routeCardBorder: c.border,
      shopBorder: c.border,
      shopMuted: c.muted,
      buddyCard: c.surface,
      buddyBio: c.secondary,
      buddyMuted: c.muted,
    },
  };
}
