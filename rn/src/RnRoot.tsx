import React, { useEffect, useState } from 'react';
import { Dimensions, StyleSheet } from 'react-native';
import type { ComponentType, PropsWithChildren } from 'react';
import { GestureHandlerRootView } from 'react-native-gesture-handler';
import {
  SafeAreaProvider,
  initialWindowMetrics,
  type Metrics,
} from 'react-native-safe-area-context';
import { XhThemeProvider, useXhTheme } from './theme';
import { rnPageBackground } from './theme/pageBackground';
import './fonts';

/**
 * 等真实安全区测量的上限。正常情况首帧前后就到;surface 以 0x0 创建(快速来回切页)时
 * 原生端的首次 insets 事件可能丢失且不再重发,provider 会永远不挂载 children → 整页白屏。
 */
export const SAFE_AREA_FALLBACK_MS = 600;

function fallbackMetrics(): Metrics {
  if (initialWindowMetrics) return initialWindowMetrics;
  const { width, height } = Dimensions.get('window');
  return {
    insets: { top: 0, right: 0, bottom: 0, left: 0 },
    frame: { x: 0, y: 0, width, height },
  };
}

/** 放在 provider 里:只有 insets 就绪、children 真正挂载时才会运行。 */
function MountedProbe({ onMounted }: { onMounted: () => void }) {
  useEffect(onMounted, [onMounted]);
  return null;
}

/**
 * 安全区测量完成前 provider 不挂载 children,底色必须放在它外面,并在主题 provider 内取色。
 *
 * 默认不给 initialMetrics:RN 页嵌在 Compose 里(如 Tab 页下方还有原生 TabBar),窗口级 insets
 * 与页面真实 insets 不同,首帧用它会先错位再跳。只有超过 [SAFE_AREA_FALLBACK_MS] 仍未测到时,
 * 才换 key 用窗口级 metrics 重挂 provider(此时 children 从未挂载,不丢状态);重挂后原生端
 * 重新测量,真实 insets 到达照常更新。
 */
function ThemedRoot({ children, name }: PropsWithChildren<{ name?: string }>) {
  const theme = useXhTheme();
  const background = { backgroundColor: rnPageBackground(theme, name) };
  const [mounted, setMounted] = useState(false);
  const [fallback, setFallback] = useState<Metrics | null>(null);
  const markMounted = React.useCallback(() => setMounted(true), []);

  useEffect(() => {
    if (mounted || fallback) return;
    const timer = setTimeout(
      () => setFallback(fallbackMetrics()),
      SAFE_AREA_FALLBACK_MS,
    );
    return () => clearTimeout(timer);
  }, [mounted, fallback]);

  return (
    <GestureHandlerRootView style={[styles.root, background]}>
      <SafeAreaProvider
        key={fallback ? 'fallback' : 'measured'}
        initialMetrics={fallback ?? undefined}
        style={background}
      >
        <MountedProbe onMounted={markMounted} />
        {children}
      </SafeAreaProvider>
    </GestureHandlerRootView>
  );
}

/** 每个 RN 业务页的根:手势、安全区、主题(跟随宿主深浅色)。 */
export function withRnRoot<P extends object>(
  Page: ComponentType<P>,
  name?: string,
): ComponentType<P> {
  function Root(props: P) {
    return (
      <XhThemeProvider>
        <ThemedRoot name={name}>
          <Page {...props} />
        </ThemedRoot>
      </XhThemeProvider>
    );
  }
  Root.displayName = `RnRoot(${Page.displayName ?? Page.name ?? 'Page'})`;
  return Root;
}

const styles = StyleSheet.create({ root: { flex: 1 } });
