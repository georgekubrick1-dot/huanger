/* Vendored from the xianhuang repository by rn/scripts/sync-xianhuang.mjs. Do not edit; re-run the script. */
/**
 * Platform-neutral theme resolution. No React or React Native imports so it can be
 * unit-tested with Node and reused by non-RN hosts.
 */
import {
  colorSchemes,
  themes,
  type XhColorScheme,
  type XhSemanticColors,
  type XhSemanticTheme,
  type XhSemanticTypography,
} from '../tokens';

export type { XhColorScheme, XhSemanticColors, XhSemanticTheme, XhSemanticTypography };

/** `system` (or null/undefined) follows the OS appearance; a scheme forces it. */
export type XhColorSchemePreference = XhColorScheme | 'system';

export type XhTheme = {
  readonly colorScheme: XhColorScheme;
  readonly isDark: boolean;
  /** Semantic colors of the active scheme (`semantic.color`). */
  readonly colors: XhSemanticColors;
  /** Text styles; each `color` follows the active scheme. */
  readonly typography: XhSemanticTypography;
  readonly spacing: XhSemanticTheme['spacing'];
  readonly radius: XhSemanticTheme['radius'];
  readonly interaction: XhSemanticTheme['interaction'];
  readonly motion: XhSemanticTheme['motion'];
  readonly layout: XhSemanticTheme['layout'];
  /** The full semantic layer of the active scheme. */
  readonly semantic: XhSemanticTheme;
};

export const xhColorSchemes: readonly XhColorScheme[] = colorSchemes;
export const defaultXhColorScheme: XhColorScheme = 'light';

export function isXhColorScheme(value: unknown): value is XhColorScheme {
  return typeof value === 'string' && (colorSchemes as readonly string[]).includes(value);
}

/**
 * An explicit scheme wins; otherwise the system scheme (React Native returns
 * `light`, `dark`, `unspecified` or null); anything unknown falls back to light.
 */
export function resolveXhColorScheme(
  preference: XhColorSchemePreference | null | undefined,
  systemScheme: string | null | undefined,
): XhColorScheme {
  if (isXhColorScheme(preference)) return preference;
  if (isXhColorScheme(systemScheme)) return systemScheme;
  return defaultXhColorScheme;
}

function createTheme(colorScheme: XhColorScheme): XhTheme {
  const semantic: XhSemanticTheme = themes[colorScheme].semantic;
  return Object.freeze({
    colorScheme,
    isDark: colorScheme === 'dark',
    colors: semantic.color,
    typography: semantic.type,
    spacing: semantic.spacing,
    radius: semantic.radius,
    interaction: semantic.interaction,
    motion: semantic.motion,
    layout: semantic.layout,
    semantic,
  });
}

const themeCache: Record<XhColorScheme, XhTheme> = {
  light: createTheme('light'),
  dark: createTheme('dark'),
};

/** Stable (referentially equal) theme object per scheme. */
export function getXhTheme(colorScheme: XhColorScheme): XhTheme {
  return themeCache[colorScheme];
}
