import React from 'react';
import {
  ActivityIndicator,
  Pressable,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { alpha, useBiz } from '../../theme';
import type { Biz } from '../../theme';
import { XhIcon } from '../../ui';

/**
 * 会员中心、勋章详情、管理佩戴、贡献记录共用的按钮(0.6.18 统一)。同一层级只用一种样式:
 * - primary 主按钮:品牌实底白字(`brand.strong`),一屏最多一个主要去处(佩戴、去分享路书、确定);
 * - secondary 次按钮:浅橙底橙字(`background.accentSoft` + `brand.onSoft`),行内的推荐行动(去投稿、去分享、去试试);
 * - text 文字按钮:无底链接色字 + 小箭头(`link`),页内跳转(成长规则、管理佩戴、全部、全部贡献记录、恢复默认)。
 * 尺寸两档:md 高 44(整行按钮)、sm 高 32(行内);圆角统一 12;字 14/20 600(sm 13/18 600)。
 * 颜色全部取当前 scheme 的 semantic,深浅两套都满足 WCAG AA(见 `memberButtonColors` 单测)。
 */
export type MemberButtonVariant = 'primary' | 'secondary' | 'text';

export const MEMBER_BUTTON = {
  radius: 12,
  md: { height: 44, fontSize: 14, lineHeight: 20, paddingHorizontal: 16 },
  sm: {
    height: 32,
    fontSize: 13,
    lineHeight: 18,
    paddingHorizontal: 14,
    minWidth: 72,
  },
  fontWeight: '600' as const,
};

export function memberButtonColors(
  b: Biz,
  variant: MemberButtonVariant,
): { bg: string; fg: string } {
  const c = b.c;
  switch (variant) {
    case 'primary':
      return { bg: c.brand.strong, fg: c.text.inverse };
    case 'secondary':
      return { bg: c.background.accentSoft, fg: c.brand.onSoft };
    case 'text':
      return { bg: 'transparent', fg: c.link };
  }
}

export function MemberButton({
  label,
  onPress,
  variant = 'primary',
  size = 'md',
  disabled = false,
  busy = false,
  fullWidth = false,
  chevron = variant === 'text',
  style,
  testID,
  accessibilityLabel,
}: {
  label: string;
  onPress: () => void;
  variant?: MemberButtonVariant;
  size?: 'md' | 'sm';
  disabled?: boolean;
  busy?: boolean;
  fullWidth?: boolean;
  /** 文字按钮默认带右箭头,表示进下一页。 */
  chevron?: boolean;
  style?: StyleProp<ViewStyle>;
  testID?: string;
  accessibilityLabel?: string;
}) {
  const b = useBiz();
  const { bg, fg } = memberButtonColors(b, variant);
  const dim = MEMBER_BUTTON[size];
  const flat = variant === 'text';
  const inactive = disabled || busy;
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel ?? label}
      accessibilityState={{ disabled: inactive, busy }}
      disabled={inactive}
      onPress={onPress}
      hitSlop={flat ? 8 : undefined}
      android_ripple={{ color: alpha(fg, 0.16), borderless: flat }}
      style={({ pressed }) => [
        styles.base,
        {
          backgroundColor: bg,
          borderRadius: MEMBER_BUTTON.radius,
          minHeight: flat ? 32 : dim.height,
          paddingHorizontal: flat ? 4 : dim.paddingHorizontal,
        },
        !flat && size === 'sm' && { minWidth: MEMBER_BUTTON.sm.minWidth },
        fullWidth && styles.full,
        disabled && { opacity: b.theme.interaction.disabledOpacity },
        pressed && { opacity: 0.85 },
        style,
      ]}
    >
      {busy ? (
        <ActivityIndicator size="small" color={fg} />
      ) : (
        <View style={styles.row}>
          <Text
            numberOfLines={1}
            style={{
              color: fg,
              fontSize: dim.fontSize,
              lineHeight: dim.lineHeight,
              fontWeight: MEMBER_BUTTON.fontWeight,
            }}
          >
            {label}
          </Text>
          {chevron ? <XhIcon name="chevron" color={fg} size={12} /> : null}
        </View>
      )}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  base: { alignItems: 'center', justifyContent: 'center', overflow: 'hidden' },
  full: { alignSelf: 'stretch' },
  row: { flexDirection: 'row', alignItems: 'center', gap: 2 },
});
