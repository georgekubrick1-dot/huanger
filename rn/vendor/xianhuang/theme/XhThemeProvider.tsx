/* Vendored from the xianhuang repository by rn/scripts/sync-xianhuang.mjs. Do not edit; re-run the script. */
import { createContext, useContext, useMemo, type ReactNode } from 'react';
import { useColorScheme } from 'react-native';

import {
  getXhTheme,
  resolveXhColorScheme,
  type XhColorScheme,
  type XhColorSchemePreference,
  type XhTheme,
} from './theme-core';

export type XhThemeProviderProps = {
  /**
   * Scheme supplied by the host (for example the App native bridge). `system`,
   * null or undefined follow `useColorScheme()`.
   */
  scheme?: XhColorSchemePreference | null;
  children?: ReactNode;
};

const XhThemeContext = createContext<XhTheme | null>(null);
XhThemeContext.displayName = 'XhThemeContext';

export function XhThemeProvider({ scheme, children }: XhThemeProviderProps) {
  const systemScheme = useColorScheme();
  const colorScheme = resolveXhColorScheme(scheme, systemScheme);
  const theme = useMemo(() => getXhTheme(colorScheme), [colorScheme]);
  return <XhThemeContext.Provider value={theme}>{children}</XhThemeContext.Provider>;
}

/**
 * Active semantic theme. Outside an `XhThemeProvider` it follows the system scheme,
 * so leaf components stay correct when a host has not mounted the provider yet.
 */
export function useXhTheme(): XhTheme {
  const provided = useContext(XhThemeContext);
  const systemScheme = useColorScheme();
  return provided ?? getXhTheme(resolveXhColorScheme(null, systemScheme));
}

export function useXhColorScheme(): XhColorScheme {
  return useXhTheme().colorScheme;
}
