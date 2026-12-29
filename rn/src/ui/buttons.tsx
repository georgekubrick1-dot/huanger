import React from 'react';
import {
  ActivityIndicator,
  Pressable,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { recordUiAction } from '../bridge/host';
import type { UiAction } from '../bridge/host';
import { alpha, useBiz } from '../theme';
import type { Biz } from '../theme';
import { XhIcon } from './icons';
import type { XhIconName } from './icons';

export type XhButtonVariant =
  | 'primary'
  | 'secondary'
  | 'text'
  | 'dangerText'
  | 'danger';

type ButtonProps = {
  label: string;
  onPress: () => void;
  /**
   * primary:品牌实底白字(`brand.strong`,深浅两套都满足白字对比度);secondary:浅橙底橙字(同 Compose 的 primary=false);
   * text:无底的链接色文字(对话框按钮、行内操作);dangerText:无底的危险色文字(对话框里的「删除」「撤回」);
   * danger:危险实底(底部操作栏的「取消招募」)。
   */
  variant?: XhButtonVariant;
  disabled?: boolean;
  /** 请求在途:转圈、不响应点击。 */
  busy?: boolean;
  /** 小号(行内,高 32):列表行里的关注、发私聊。 */
  small?: boolean;
  fullWidth?: boolean;
  icon?: XhIconName;
  style?: StyleProp<ViewStyle>;
  testID?: string;
  accessibilityLabel?: string;
  analyticsAction?: UiAction;
};

export function buttonColors(
  b: Biz,
  variant: XhButtonVariant,
): { bg: string; fg: string } {
  const c = b.c;
  switch (variant) {
    case 'primary':
      return { bg: c.brand.strong, fg: c.text.inverse };
    case 'secondary':
      return { bg: c.background.accentSoft, fg: c.brand.onSoft };
    case 'danger':
      return {
        bg: c.status.danger.strongBackground,
        fg: c.status.danger.strongForeground,
      };
    case 'text':
      return { bg: 'transparent', fg: c.link };
    case 'dangerText':
      return { bg: 'transparent', fg: c.status.danger.onLight };
  }
}

/** 按钮,对照 Compose `XhButton`(主 / 次)并补上文字、危险两种。 */
export function XhButton({
  label,
  onPress,
  variant = 'primary',
  disabled = false,
  busy = false,
  small = false,
  fullWidth = false,
  icon,
  style,
  testID,
  accessibilityLabel,
  analyticsAction,
}: ButtonProps) {
  const b = useBiz();
  const { bg, fg } = buttonColors(b, variant);
  const inactive = disabled || busy;
  const flat = variant === 'text' || variant === 'dangerText';
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel ?? label}
      accessibilityState={{ disabled: inactive, busy }}
      disabled={inactive}
      onPress={() => {
        if (inactive) return;
        if (analyticsAction) recordUiAction(analyticsAction);
        onPress();
      }}
      android_ripple={{ color: alpha(fg, 0.16), borderless: false }}
      style={({ pressed }) => [
        styles.base,
        {
          backgroundColor: bg,
          borderRadius: b.theme.radius.md,
          minHeight: small ? 32 : 40,
          paddingHorizontal: small ? b.theme.spacing.md : b.theme.spacing.lg,
          opacity: disabled ? b.theme.interaction.disabledOpacity : 1,
        },
        flat && styles.text,
        fullWidth && styles.full,
        pressed && !flat && { opacity: 0.88 },
        style,
      ]}
    >
      {busy ? (
        <ActivityIndicator size="small" color={fg} />
      ) : (
        <View style={styles.row}>
          {icon ? (
            <XhIcon name={icon} color={fg} size={small ? 16 : 18} />
          ) : null}
          <Text
            numberOfLines={1}
            style={[b.type.button, small && styles.smallLabel, { color: fg }]}
          >
            {label}
          </Text>
        </View>
      )}
    </Pressable>
  );
}

type IconButtonProps = {
  icon: XhIconName;
  onPress: () => void;
  /** 读屏念的字(没有可见文字,必须给)。 */
  label: string;
  color?: string;
  /** 圆底(插画上的返回、更多);默认无底。 */
  filled?: boolean;
  size?: number;
  disabled?: boolean;
  testID?: string;
};

/** 只有图标的圆形按钮(顶栏返回、更多、关闭),点击区至少 44(`interaction.minimumTarget`)。 */
export function XhIconButton({
  icon,
  onPress,
  label,
  color,
  filled = false,
  size = 22,
  disabled = false,
  testID,
}: IconButtonProps) {
  const b = useBiz();
  const target = b.theme.interaction.minimumTarget;
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      hitSlop={4}
      android_ripple={{
        color: alpha(b.c.text.primary, 0.12),
        borderless: true,
        radius: target / 2,
      }}
      style={[
        styles.icon,
        { width: target, height: target, borderRadius: target / 2 },
        disabled && { opacity: b.theme.interaction.disabledOpacity },
      ]}
    >
      <View
        style={
          filled
            ? [
                styles.iconFill,
                { backgroundColor: alpha(b.c.surface.default, 0.85) },
              ]
            : undefined
        }
      >
        <XhIcon name={icon} color={color ?? b.c.text.primary} size={size} />
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  base: {
    alignItems: 'center',
    justifyContent: 'center',
    paddingVertical: 8,
    overflow: 'hidden',
  },
  text: { paddingHorizontal: 8, minHeight: 36 },
  full: { alignSelf: 'stretch' },
  row: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  smallLabel: { fontSize: 13, lineHeight: 18 },
  icon: { alignItems: 'center', justifyContent: 'center' },
  iconFill: {
    width: 32,
    height: 32,
    borderRadius: 16,
    alignItems: 'center',
    justifyContent: 'center',
  },
});
