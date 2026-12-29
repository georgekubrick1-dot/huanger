import React from 'react';
import {
  ActivityIndicator,
  Pressable,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { useBiz } from '../theme';
import { errorText } from '../api/errors';
import { initialError, initialLoading, isEmpty } from '../api/paging';
import type { Loadable, PageState } from '../api/paging';
import { XhButton } from './buttons';
import { XhIcon } from './icons';

/** 品牌色转圈,同 Compose `Spinner`。 */
export function Spinner({ size = 'large' }: { size?: 'small' | 'large' }) {
  const b = useBiz();
  return (
    <ActivityIndicator
      testID="spinner"
      accessibilityLabel="加载中"
      size={size}
      color={b.c.brand.primary}
    />
  );
}

/** 居中的一块(最小高 240),同 Compose `CenterState`。 */
export function CenterState({
  children,
  style,
}: {
  children: React.ReactNode;
  style?: StyleProp<ViewStyle>;
}) {
  const b = useBiz();
  return (
    <View style={[styles.center, { padding: b.theme.spacing.xxl }, style]}>
      {children}
    </View>
  );
}

/** 加载中。 */
export function LoadingState({ style }: { style?: StyleProp<ViewStyle> }) {
  return (
    <CenterState style={style}>
      <Spinner />
    </CenterState>
  );
}

/**
 * 首次加载的占位:把真实内容的样子(用一份空数据画)摆上但看不见,中间一个转圈。占位和真内容一样高,
 * 数据到了只是显出来,下面的东西不跳。
 */
export function GhostState({
  children,
  testID = 'ghost-state',
}: {
  children: React.ReactNode;
  testID?: string;
}) {
  return (
    <View testID={testID}>
      <View
        style={styles.ghost}
        pointerEvents="none"
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
      >
        {children}
      </View>
      <View style={styles.ghostSpinner} pointerEvents="none">
        <Spinner />
      </View>
    </View>
  );
}

/** 空态:浅橙圆里一片叶子加一句话,同 Compose `EmptyState`。 */
/** 空态里的那个按钮。 */
export type EmptyAction = {
  label: string;
  onPress: () => void;
  testID?: string;
};

export function EmptyState({
  text,
  action,
  style,
}: {
  text: string;
  /** 可选的一个按钮(「去发现」)。 */
  action?: EmptyAction;
  style?: StyleProp<ViewStyle>;
}) {
  const b = useBiz();
  return (
    <CenterState style={style}>
      <View
        testID="empty-state"
        style={[styles.column, { gap: b.theme.spacing.md }]}
      >
        <View
          style={[styles.leaf, { backgroundColor: b.c.background.accentSoft }]}
        >
          <XhIcon name="leaf" color={b.c.brand.primarySoft} size={26} />
        </View>
        <Text style={[b.type.caption, styles.centerText]}>{text}</Text>
        {action ? (
          <XhButton
            label={action.label}
            onPress={action.onPress}
            testID={action.testID}
            variant="secondary"
          />
        ) : null}
      </View>
    </CenterState>
  );
}

/** 出错:错误文案(同 BizCopy.errorText)加「重新加载」,同 Compose `ErrorState`。 */
export function ErrorState({
  error,
  onRetry,
  style,
}: {
  error: unknown;
  onRetry: () => void;
  style?: StyleProp<ViewStyle>;
}) {
  const b = useBiz();
  return (
    <CenterState style={style}>
      <View
        testID="error-state"
        style={[styles.column, { gap: b.theme.spacing.md }]}
      >
        <Text style={[b.type.caption, styles.centerText]}>
          {errorText(error)}
        </Text>
        <XhButton label="重新加载" onPress={onRetry} variant="secondary" />
      </View>
    </CenterState>
  );
}

/**
 * 整页的加载中 / 出错 / 空,同 Compose `PageStatus`:画了状态返回元素,否则返回 null(调用方画列表)。
 *
 *   const status = pageStatus(state, '还没有收藏', pager.retry);
 *   if (status) return status;
 */
export function pageStatus(
  state: PageState<unknown>,
  emptyText: string,
  onRetry: () => void,
  emptyAction?: EmptyAction,
): React.ReactElement | null {
  if (initialLoading(state)) {
    return <LoadingState />;
  }
  if (initialError(state)) {
    return <ErrorState error={state.error} onRetry={onRetry} />;
  }
  if (isEmpty(state)) {
    return <EmptyState text={emptyText} action={emptyAction} />;
  }
  return null;
}

/** 一次性加载的三态,同 Compose `LoadableContent`。 */
export function LoadableView<T>({
  value,
  onRetry,
  children,
  placeholder,
}: {
  value: Loadable<T>;
  onRetry: () => void;
  children: (v: T) => React.ReactNode;
  /** 首次加载时按真内容的样子占位(见 GhostState);不给时是居中转圈。 */
  placeholder?: React.ReactNode;
}) {
  switch (value.kind) {
    case 'loading':
      return placeholder ? (
        <GhostState>{placeholder}</GhostState>
      ) : (
        <LoadingState />
      );
    case 'failed':
      return <ErrorState error={value.error} onRetry={onRetry} />;
    case 'ready':
      return <>{children(value.value)}</>;
  }
}

/** 列表末尾一行:加载中转圈 / 出错点击重试 / 到底「没有更多了」,同 Compose `PagerFooter`。 */
export function PagerFooter({
  state,
  onRetry,
  endText = '没有更多了',
}: {
  state: PageState<unknown>;
  onRetry: () => void;
  endText?: string;
}) {
  const b = useBiz();
  let body: React.ReactNode = null;
  if (state.items.length === 0) {
    body = null;
  } else if (state.error != null) {
    body = (
      <Pressable
        testID="pager-retry"
        accessibilityRole="button"
        onPress={onRetry}
        style={{ padding: b.theme.spacing.sm }}
      >
        <Text style={[b.type.caption, { color: b.c.brand.onSoft }]}>
          加载失败，点击重试
        </Text>
      </Pressable>
    );
  } else if (state.loading) {
    body = <Spinner size="small" />;
  } else if (state.endReached) {
    body = <Text style={b.type.hint}>{endText}</Text>;
  }
  return (
    <View
      testID="pager-footer"
      style={[styles.footer, { padding: b.theme.spacing.md }]}
    >
      {body}
    </View>
  );
}

const styles = StyleSheet.create({
  center: { minHeight: 240, alignItems: 'center', justifyContent: 'center' },
  column: { alignItems: 'center' },
  leaf: {
    width: 56,
    height: 56,
    borderRadius: 28,
    alignItems: 'center',
    justifyContent: 'center',
  },
  centerText: { textAlign: 'center' },
  footer: { minHeight: 52, alignItems: 'center', justifyContent: 'center' },
  ghost: { opacity: 0 },
  ghostSpinner: {
    position: 'absolute',
    left: 0,
    right: 0,
    top: 0,
    height: 160,
    alignItems: 'center',
    justifyContent: 'center',
  },
});
