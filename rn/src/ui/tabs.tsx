import React from 'react';
import { Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { useBiz } from '../theme';

export type TabItem<T extends string> = { value: T; label: string };

type TabsProps<T extends string> = {
  items: ReadonlyArray<TabItem<T>>;
  value: T;
  onChange: (value: T) => void;
  /** 页签多、一屏放不下时横向滚动。 */
  scrollable?: boolean;
  /**
   * 大号均分(发现页顶部,原型 `discovery-tabs`):每项等宽、字 17、选中品牌色加粗、未选次要色、短线 32×3。
   * 不给就是原来的紧凑样式。
   */
  large?: boolean;
  /** 和 large 一起用:均分但收紧,字 14 中粗、上下边距更小(发现页四个页签)。 */
  compact?: boolean;
  style?: StyleProp<ViewStyle>;
  testID?: string;
};

/**
 * 页签条:文字加下面一段品牌色短线,同 Compose `XhTabs`(发现页三个页签、安排页「时间线 | 重复的」、晃友页)。
 */
export function XhTabs<T extends string>({
  items,
  value,
  onChange,
  scrollable = false,
  large = false,
  compact = false,
  style,
  testID,
}: TabsProps<T>) {
  const b = useBiz();
  const row = items.map(item => {
    const on = item.value === value;
    return (
      <Pressable
        key={item.value}
        testID={testID ? `${testID}-${item.value}` : undefined}
        accessibilityRole="tab"
        accessibilityState={{ selected: on }}
        onPress={() => onChange(item.value)}
        style={
          large ? [styles.tabLarge, compact && styles.tabCompact] : styles.tab
        }
      >
        <Text
          style={
            large
              ? [
                  compact ? styles.labelCompact : styles.labelLarge,
                  on && (compact ? styles.labelCompactOn : styles.labelLargeOn),
                  { color: on ? b.c.brand.primary : b.c.text.secondary },
                ]
              : on
              ? b.type.title
              : [b.type.body, { color: b.c.text.muted }]
          }
        >
          {item.label}
        </Text>
        <View
          style={[
            large
              ? compact
                ? styles.barCompact
                : styles.barLarge
              : styles.bar,
            on ? { backgroundColor: b.c.brand.primary } : styles.barOff,
          ]}
        />
      </Pressable>
    );
  });
  const pad = large
    ? { paddingHorizontal: b.theme.spacing.lg }
    : {
        paddingHorizontal: b.theme.spacing.lg,
        gap: b.theme.spacing.xxl,
      };
  return scrollable ? (
    <ScrollView
      testID={testID}
      accessibilityRole="tablist"
      horizontal
      showsHorizontalScrollIndicator={false}
      contentContainerStyle={[styles.row, pad]}
      style={style}
    >
      {row}
    </ScrollView>
  ) : (
    <View
      testID={testID}
      accessibilityRole="tablist"
      style={[styles.row, pad, style]}
    >
      {row}
    </View>
  );
}

/**
 * 分段切换:浅底槽里一块白的选中段,照 ui-native `RouteSegmentedTabs` 的 filled 样式
 * (`component.segmentedTabs`:高 44、圆角 12、内边 4),颜色换成 semantic,深色下跟着变。
 * 用在页内的二选一、三选一(收藏的「宝藏店铺 | 路线」、组件画廊的深浅切换)。
 */
export function XhSegmented<T extends string>({
  items,
  value,
  onChange,
  style,
  testID,
}: Omit<TabsProps<T>, 'scrollable'>) {
  const b = useBiz();
  const c = b.c;
  return (
    <View
      testID={testID}
      accessibilityRole="tablist"
      style={[
        styles.segments,
        {
          backgroundColor: c.background.accentSoft,
          borderRadius: b.theme.radius.md,
        },
        style,
      ]}
    >
      {items.map(item => {
        const on = item.value === value;
        return (
          <Pressable
            key={item.value}
            testID={testID ? `${testID}-${item.value}` : undefined}
            accessibilityRole="tab"
            accessibilityState={{ selected: on }}
            onPress={() => onChange(item.value)}
            style={[
              styles.segment,
              { borderRadius: b.theme.radius.md - 2 },
              on && {
                backgroundColor: c.surface.default,
                borderColor: c.border.selected,
                borderWidth: b.theme.interaction.borderWidth,
              },
            ]}
          >
            <Text
              numberOfLines={1}
              style={[
                b.type.body,
                on && styles.semibold,
                {
                  color: on ? c.text.accent : c.text.secondary,
                },
              ]}
            >
              {item.label}
            </Text>
          </Pressable>
        );
      })}
    </View>
  );
}

const styles = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'flex-end' },
  tab: { alignItems: 'center', paddingVertical: 8 },
  barOff: { backgroundColor: 'transparent' },
  semibold: { fontWeight: '600' },
  bar: { width: 18, height: 3, borderRadius: 2, marginTop: 4 },
  tabLarge: {
    flex: 1,
    alignItems: 'center',
    paddingTop: 10,
    paddingBottom: 8,
  },
  labelLarge: { fontSize: 17, lineHeight: 24, fontWeight: '600' },
  labelLargeOn: { fontWeight: '700' },
  barLarge: { width: 32, height: 3, borderRadius: 2, marginTop: 8 },
  tabCompact: { paddingTop: 6, paddingBottom: 4 },
  labelCompact: { fontSize: 14, lineHeight: 20, fontWeight: '500' },
  labelCompactOn: { fontWeight: '600' },
  barCompact: { width: 20, height: 3, borderRadius: 2, marginTop: 4 },
  segments: { flexDirection: 'row', padding: 4, minHeight: 44 },
  segment: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 12,
  },
});
