import React from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { levelLabel } from '../biz/levelLabel';
import { useBiz } from '../theme';
import type { Biz } from '../theme';

export type TagTone = 'accent' | 'neutral' | 'success' | 'warning' | 'danger';

export function tagColors(b: Biz, tone: TagTone): { bg: string; fg: string } {
  const c = b.c;
  switch (tone) {
    case 'accent':
      return { bg: c.background.accentSoft, fg: c.text.accent };
    case 'neutral':
      return { bg: c.surface.neutral, fg: c.text.secondary };
    case 'success':
      return {
        bg: c.status.success.background,
        fg: c.status.success.foreground,
      };
    case 'warning':
      return {
        bg: c.status.warning.background,
        fg: c.status.warning.foreground,
      };
    case 'danger':
      return { bg: c.status.danger.background, fg: c.status.danger.foreground };
  }
}

type TagProps = {
  label: string;
  /** accent 同 Compose `XhTag`(浅橙底橙字);neutral 灰底;success / warning / danger 用状态色块。 */
  tone?: TagTone;
  /** 大一号(10→12 字),用在详情页、行程卡的状态徽标。 */
  large?: boolean;
  style?: StyleProp<ViewStyle>;
  testID?: string;
};

/** 小标签,对照 Compose `XhTag`(卡片上的特点、「免费」「店铺」)与路线卡上的状态徽标。 */
export function XhTag({
  label,
  tone = 'accent',
  large = false,
  style,
  testID,
}: TagProps) {
  const b = useBiz();
  const { bg, fg } = tagColors(b, tone);
  return (
    <View
      testID={testID}
      accessibilityRole="text"
      style={[
        styles.tag,
        large ? styles.tagLarge : styles.tagSmall,
        { backgroundColor: bg },
        style,
      ]}
    >
      <Text
        numberOfLines={1}
        style={[
          large ? styles.largeText : b.type.cardMeta,
          { color: fg },
          large && styles.semibold,
        ]}
      >
        {label}
      </Text>
    </View>
  );
}

/** 等级徽章「L3」;还没有等级(null 或 0)不画,同 Compose `LevelBadge`。 */
export function LevelBadge({ level }: { level: number | null | undefined }) {
  const b = useBiz();
  if (level == null || level <= 0) {
    return null;
  }
  return (
    <View
      testID="level-badge"
      style={[styles.level, { backgroundColor: b.c.brand.strong }]}
    >
      <Text style={[styles.levelText, { color: b.c.text.inverse }]}>
        {levelLabel(level)}
      </Text>
    </View>
  );
}

type ChipProps = {
  label: string;
  selected: boolean;
  onPress: () => void;
  style?: StyleProp<ViewStyle>;
  testID?: string;
};

/** 胶囊:排序、页签、筛选;选中是品牌实底白字,同 Compose `XhChip`。 */
export function XhChip({ label, selected, onPress, style, testID }: ChipProps) {
  const b = useBiz();
  const c = b.c;
  return (
    <Pressable
      testID={testID}
      accessibilityRole="tab"
      accessibilityState={{ selected }}
      onPress={onPress}
      style={[
        styles.chip,
        {
          backgroundColor: selected ? c.brand.strong : c.surface.default,
          borderColor: selected ? c.brand.strong : c.border.subtle,
        },
        style,
      ]}
    >
      <Text
        style={[
          b.type.caption,
          selected && styles.semibold,
          {
            color: selected ? c.text.inverse : c.text.secondary,
          },
        ]}
      >
        {label}
      </Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  tag: { alignSelf: 'flex-start' },
  tagSmall: { borderRadius: 4, paddingHorizontal: 4, paddingVertical: 2 },
  tagLarge: { borderRadius: 6, paddingHorizontal: 6, paddingVertical: 1 },
  largeText: { fontSize: 10, lineHeight: 18 },
  semibold: { fontWeight: '600' },
  level: {
    borderRadius: 999,
    paddingHorizontal: 7,
    paddingVertical: 1,
    alignSelf: 'center',
  },
  levelText: { fontSize: 11, lineHeight: 17, fontWeight: '700' },
  chip: {
    height: 30,
    borderRadius: 999,
    borderWidth: 0.6,
    paddingHorizontal: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
});
