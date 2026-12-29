import React from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { alpha, splitAlpha } from '../../theme';
import { Spinner, XhIcon, useMini } from '../../ui';
import type { Mini, XhIconName } from '../../ui';
import type { FavoriteState } from './favorite';

/*
 * 店铺、景区详情复刻线上小程序(`subpackages/shop/detail`、`subpackages/scenic/detail`)用到的几块:
 * 玻璃卡、分区标题、竖排收藏按钮、图标行、小标签、渐变压暗。尺寸 rpx÷2=dp,颜色取 `useMini()`。
 */

/** 竖向渐变(stops: [位置 0–1, 颜色])铺满父层。 */
export function Gradient({
  id,
  stops,
  style,
}: {
  id: string;
  stops: [number, string][];
  style?: StyleProp<ViewStyle>;
}) {
  return (
    <View pointerEvents="none" style={[StyleSheet.absoluteFill, style]}>
      <Svg width="100%" height="100%">
        <Defs>
          <LinearGradient id={id} x1="0" y1="0" x2="0" y2="1">
            {stops.map(([o, c]) => {
              const [color, opacity] = splitAlpha(c);
              return (
                <Stop
                  key={o}
                  offset={String(o)}
                  stopColor={color}
                  stopOpacity={opacity}
                />
              );
            })}
          </LinearGradient>
        </Defs>
        <Rect width="100%" height="100%" fill={`url(#${id})`} />
      </Svg>
    </View>
  );
}

/**
 * 小程序 `surface-card`:玻璃强底(白 96%)、0.5 细边、16 圆角、0 8 22 浅影。`plain` 用 `.card`(实底 + 默认边线)。
 */
export function MiniDetailCard({
  children,
  style,
  plain = false,
  testID,
}: {
  children: React.ReactNode;
  style?: StyleProp<ViewStyle>;
  plain?: boolean;
  testID?: string;
}) {
  const m = useMini();
  return (
    <View
      testID={testID}
      style={[
        styles.card,
        plain
          ? { backgroundColor: m.color.surface, borderColor: m.color.border }
          : {
              backgroundColor: m.color.glassStrong,
              borderColor: m.color.shadowLow,
            },
        style,
      ]}
    >
      {children}
    </View>
  );
}

/** 小程序 `.section__title`:18/600 正文色,右边可带一句灰字。 */
export function MiniSectionTitle({
  text,
  note,
}: {
  text: string;
  note?: string | null;
}) {
  const m = useMini();
  return (
    <View style={styles.sectionHead}>
      <Text
        accessibilityRole="header"
        style={[styles.sectionTitle, { color: m.color.text }]}
      >
        {text}
      </Text>
      {note ? (
        <Text style={[styles.caption, { color: m.color.muted }]}>{note}</Text>
      ) : null}
    </View>
  );
}

/** 店铺概览右上角竖排收藏(44 宽):心 20 + 12 字;收藏了危险色 + 浅红底;请求在途半透明不响应。 */
export function FavoriteColumn({
  state,
  onToggle,
  name,
}: {
  state: FavoriteState;
  onToggle: () => void;
  name: string;
}) {
  const m = useMini();
  const fg = state.on ? m.color.danger : m.color.text;
  return (
    <Pressable
      testID="detail-favorite"
      accessibilityRole="button"
      accessibilityState={{ selected: state.on, disabled: state.busy }}
      accessibilityLabel={`${state.on ? '取消收藏' : '收藏'}${name}`}
      disabled={state.busy}
      onPress={onToggle}
      style={({ pressed }) => [
        styles.favorite,
        state.on && { backgroundColor: m.color.dangerSoft },
        (pressed || state.busy) && styles.dim,
      ]}
    >
      {state.busy ? (
        <Spinner size="small" />
      ) : (
        <XhIcon
          name="heart"
          size={20}
          color={fg}
          fill={state.on ? fg : undefined}
        />
      )}
      <Text style={[styles.favoriteText, { color: fg }]}>
        {state.busy ? '处理中' : state.on ? '已收藏' : '收藏'}
      </Text>
    </Pressable>
  );
}

/** 小程序 `address-row` / `detail-line`:14 灰图标 + 12 次要字,行高 1.55。 */
export function IconLine({
  icon,
  text,
  testID,
}: {
  icon: XhIconName;
  text: string;
  testID?: string;
}) {
  const m = useMini();
  return (
    <View testID={testID} style={styles.iconLine}>
      <View style={styles.iconLineIcon}>
        <XhIcon name={icon} size={14} color={m.color.muted} />
      </View>
      <Text style={[styles.iconLineText, { color: m.color.secondary }]}>
        {text}
      </Text>
    </View>
  );
}

/** 小程序店铺 `.tag`:24 高、12/500 警示色、浅橙底、8 圆角。 */
export function MiniTag({
  label,
  textColor,
}: {
  label: string;
  textColor?: string;
}) {
  const m = useMini();
  return (
    <Text
      numberOfLines={1}
      style={[
        styles.tag,
        {
          color: textColor ?? m.color.accentInk,
          backgroundColor: m.color.accentSoft,
        },
      ]}
    >
      {label}
    </Text>
  );
}

/** 图片上从上到下的压暗(店铺 hero:overlay → overlay-soft → 玻璃 → 页面底)。 */
export function shopShade(m: Mini): [number, string][] {
  return [
    [0, m.color.scrim],
    [0.28, 'rgba(63, 63, 63, 0.12)'],
    [0.58, alpha(m.color.page, 0.24)],
    [0.76, alpha(m.color.page, 0.72)],
    [1, m.color.page],
  ];
}

const styles = StyleSheet.create({
  card: {
    borderWidth: 0.5,
    borderRadius: 16,
    shadowColor: '#3F3F3F',
    shadowOpacity: 0.06,
    shadowRadius: 11,
    shadowOffset: { width: 0, height: 8 },
    elevation: 1,
  },
  sectionHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    marginBottom: 8,
  },
  sectionTitle: { fontSize: 18, lineHeight: 26, fontWeight: '600' },
  caption: { fontSize: 12, lineHeight: 18 },
  favorite: {
    width: 44,
    minHeight: 44,
    marginTop: -4,
    marginRight: -4,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
  },
  favoriteText: { fontSize: 12, lineHeight: 16, fontWeight: '500' },
  dim: { opacity: 0.5 },
  iconLine: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: 4,
    marginTop: 8,
  },
  iconLineIcon: { marginTop: 2.5 },
  iconLineText: { flex: 1, fontSize: 12, lineHeight: 18.6 },
  tag: {
    height: 24,
    lineHeight: 24,
    paddingHorizontal: 8,
    fontSize: 12,
    fontWeight: '500',
    borderRadius: 8,
    overflow: 'hidden',
  },
});
