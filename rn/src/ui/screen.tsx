import React from 'react';
import {
  RefreshControl,
  ScrollView,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import type { RefreshControlProps, StyleProp, ViewStyle } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useBiz } from '../theme';
import { nav } from '../nav';
import { XhBackButton } from './backButton';
import type { BackAppearance } from './backButton';

type TopBarProps = {
  title: string;
  /** 左边返回;不给时用 nav.back,给 null 不显示(Tab 根页面)。 */
  onBack?: (() => void) | null;
  /** 右边的按钮(XhIconButton / 文字按钮)。 */
  right?: React.ReactNode;
  /** 底色;插画上用 'transparent'。默认页面底。 */
  background?: string;
  /** 标题颜色;插画上压暗时给 text.inverse。 */
  tint?: string;
  /** 返回键样子:默认白圆底(surface);压在封面、照片上给 overlay(无底白箭头)。 */
  backAppearance?: BackAppearance;
  testID?: string;
};

/**
 * 顶栏:状态栏留白(安全区)+ 48 高,左返回、标题居中、右边按钮,同 Compose `XhTopBar`。
 */
export function XhTopBar({
  title,
  onBack,
  right,
  background,
  tint,
  backAppearance = 'surface',
  testID = 'top-bar',
}: TopBarProps) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const back = onBack === undefined ? nav.back : onBack;
  const fg = tint ?? b.c.text.primary;
  return (
    <View
      testID={testID}
      style={{
        backgroundColor: background ?? b.c.background.page,
        paddingTop: insets.top,
      }}
    >
      <View style={styles.bar}>
        {back ? (
          <View style={styles.left}>
            <XhBackButton onPress={back} appearance={backAppearance} />
          </View>
        ) : null}
        <Text
          accessibilityRole="header"
          numberOfLines={1}
          style={[b.type.pageTitle, styles.title, { color: fg }]}
        >
          {title}
        </Text>
        {right ? <View style={styles.right}>{right}</View> : null}
      </View>
    </View>
  );
}

type ScreenProps = {
  /** 有标题时画顶栏;不给(沉浸式插画页)自己画顶部。 */
  title?: string;
  onBack?: (() => void) | null;
  right?: React.ReactNode;
  /** 内容是不是包一层可滚动(ScrollView)。列表页传 false,自己放 XhPagedList。 */
  scroll?: boolean;
  /** 下拉刷新:给了 onRefresh 才有(只对 scroll 内容)。 */
  refreshing?: boolean;
  onRefresh?: () => void;
  /** 贴底的操作栏(XhBottomBar),不随内容滚动。 */
  bottom?: React.ReactNode;
  /** 内容区内边距;默认左右 16(`personalProfile.horizontalInset`)、上下 12。 */
  contentStyle?: StyleProp<ViewStyle>;
  /** 页面底色(连同顶栏);默认 semantic 页面底。照设计库 2.0 画的页给 `bgPage`。 */
  background?: string;
  children?: React.ReactNode;
  testID?: string;
};

/**
 * 页面骨架:页面底色铺满、顶栏(含状态栏安全区)、可滚动内容(可下拉刷新)、贴底操作栏(含导航栏安全区)。
 * 同 Compose 的 `XhPage` + `XhTopBar` + 各页自己的 Column/LazyColumn。系统栏图标深浅由 Compose 宿主按外观设置管,这里不动。
 */
export function XhScreen({
  title,
  onBack,
  right,
  scroll = true,
  refreshing = false,
  onRefresh,
  bottom,
  contentStyle,
  background,
  children,
  testID = 'screen',
}: ScreenProps) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const pad = {
    paddingHorizontal: b.theme.spacing.lg,
    paddingTop: b.theme.spacing.md,
    paddingBottom: b.theme.spacing.xxl + (bottom ? 0 : insets.bottom),
    gap: b.theme.spacing.md,
  };
  return (
    <View
      testID={testID}
      style={[
        styles.page,
        { backgroundColor: background ?? b.c.background.page },
      ]}
    >
      {title != null ? (
        <XhTopBar
          title={title}
          onBack={onBack}
          right={right}
          background={background}
        />
      ) : null}
      {scroll ? (
        <ScrollView
          testID={`${testID}-scroll`}
          style={styles.fill}
          contentContainerStyle={[pad, contentStyle]}
          keyboardShouldPersistTaps="handled"
          refreshControl={
            onRefresh ? (
              <XhRefreshControl refreshing={refreshing} onRefresh={onRefresh} />
            ) : undefined
          }
        >
          {children}
        </ScrollView>
      ) : (
        <View style={[styles.fill, contentStyle]}>{children}</View>
      )}
      {bottom}
    </View>
  );
}

/**
 * 下拉刷新的圈,颜色取品牌色、底取卡片底(深色下不会是一块白)。
 * Android 上 ScrollView/FlatList 会 cloneElement 这个控件,把真正的列表当 children、外层尺寸当 style 塞进来;
 * 必须原样传给 RefreshControl,否则列表整个不见(高 0)。
 */
export function XhRefreshControl({
  refreshing,
  onRefresh,
  ...rest
}: {
  refreshing: boolean;
  onRefresh: () => void;
} & Omit<RefreshControlProps, 'refreshing' | 'onRefresh'>) {
  const b = useBiz();
  // 安卓上 ScrollView 用 cloneElement 把列表(children)和外层 style 塞进 refreshControl 元素,由它包住列表;
  // 这里必须原样转交,否则列表根本不挂上(页面只剩顶栏)。iOS 和单测不走这条路,看不出来。
  return (
    <RefreshControl
      {...rest}
      refreshing={refreshing}
      onRefresh={onRefresh}
      colors={[b.c.brand.primary]}
      tintColor={b.c.brand.primary}
      progressBackgroundColor={b.c.surface.default}
    />
  );
}

/** 贴底操作栏:卡片底、上边一道细线、导航栏安全区,同 Compose 详情页底部的 ActionBar。 */
export function XhBottomBar({
  children,
  testID = 'bottom-bar',
}: {
  children: React.ReactNode;
  testID?: string;
}) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  return (
    <View
      testID={testID}
      style={[
        styles.bottom,
        {
          backgroundColor: b.c.surface.default,
          borderTopColor: b.c.border.subtle,
          paddingHorizontal: b.theme.spacing.lg,
          paddingTop: b.theme.spacing.md,
          paddingBottom: b.theme.spacing.md + insets.bottom,
          gap: b.theme.spacing.md,
        },
      ]}
    >
      {children}
    </View>
  );
}

/** 分区标题(16/22 600),右边可放「查看全部」。 */
export function XhSectionTitle({
  title,
  right,
}: {
  title: string;
  right?: React.ReactNode;
}) {
  const b = useBiz();
  return (
    <View style={styles.section}>
      <Text accessibilityRole="header" style={[b.type.title, styles.fill]}>
        {title}
      </Text>
      {right}
    </View>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1 },
  fill: { flex: 1 },
  bar: { height: 48, justifyContent: 'center', paddingHorizontal: 4 },
  left: { position: 'absolute', left: 4, top: 2 },
  right: {
    position: 'absolute',
    right: 4,
    top: 0,
    bottom: 0,
    flexDirection: 'row',
    alignItems: 'center',
  },
  title: { textAlign: 'center', marginHorizontal: 56 },
  bottom: {
    flexDirection: 'row',
    alignItems: 'center',
    borderTopWidth: StyleSheet.hairlineWidth,
  },
  section: { flexDirection: 'row', alignItems: 'center' },
});
