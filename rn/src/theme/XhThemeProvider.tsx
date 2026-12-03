import React from 'react';
import type { PropsWithChildren } from 'react';
import { XhThemeProvider as TokensThemeProvider } from '../../vendor/xianhuang/theme';
import type { XhColorScheme } from '../../vendor/xianhuang/theme';
import { useHostColorScheme } from '../bridge/hooks';

type Props = PropsWithChildren<{
  /** 不给时跟随宿主(晃儿设置里的外观,经原生桥推送);组件画廊、单测里可固定成一种。 */
  scheme?: XhColorScheme;
}>;

/**
 * 业务页主题:T1 的 `XhThemeProvider`(xianhuang `packages/ui-native/src/theme`),scheme 取原生桥。
 * 不直接用系统的 useColorScheme:用户在晃儿设置里选了「一直浅色 / 深色」时以设置为准,和对话页一致;
 * 设置一改宿主推 onColorSchemeChange,这里当场换主题,页面不重建。
 */
export function XhThemeProvider({ scheme, children }: Props) {
  const host = useHostColorScheme();
  return (
    <TokensThemeProvider scheme={scheme ?? host}>
      {children}
    </TokensThemeProvider>
  );
}
