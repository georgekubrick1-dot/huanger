import React from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { alpha, useBiz } from '../theme';
import { XhIcon } from './icons';
import type { XhIconName } from './icons';
import { Avatar } from './media';
import { LevelBadge } from './tags';
import { XhButton } from './buttons';
import type { UserItem } from '../api/models';
import { followLabel } from '../biz/copy';

type CardProps = {
  children: React.ReactNode;
  /** 点整张卡;不给不可点。 */
  onPress?: () => void;
  /** 内边距;默认 16。列表卡(行在里面)给 0。 */
  padding?: number;
  style?: StyleProp<ViewStyle>;
  testID?: string;
  accessibilityLabel?: string;
};

/** 卡片:卡片底、圆角 16、0.6 细边,同 Compose `XhCard`。 */
export function XhCard({
  children,
  onPress,
  padding,
  style,
  testID,
  accessibilityLabel,
}: CardProps) {
  const b = useBiz();
  const box = [
    styles.card,
    {
      backgroundColor: b.c.surface.default,
      borderColor: b.c.border.subtle,
      borderRadius: b.theme.radius.lg,
      padding: padding ?? b.theme.spacing.lg,
    },
    style,
  ];
  if (!onPress) {
    return (
      <View testID={testID} style={box}>
        {children}
      </View>
    );
  }
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel}
      onPress={onPress}
      android_ripple={{ color: alpha(b.c.text.primary, 0.08) }}
      style={box}
    >
      {children}
    </Pressable>
  );
}

type ListRowProps = {
  title: string;
  /** 标题下面一行说明。 */
  subtitle?: string | null;
  /** 右边的说明(「3 条」「已开启」)。 */
  value?: string | null;
  icon?: XhIconName;
  /** 左边换成任意元素(头像、封面)。 */
  leading?: React.ReactNode;
  /** 右边换成任意元素(开关、按钮);给了就不画箭头。 */
  trailing?: React.ReactNode;
  onPress?: () => void;
  /** 下面画分隔线(卡片里多行时除最后一行都给)。 */
  divider?: boolean;
  /** 标题用危险色(退出登录、删除)。 */
  danger?: boolean;
  testID?: string;
};

/** 一行入口:图标、标题、右边说明和箭头,同 Compose `EntryRow`;放在 XhCard(padding 0)里成组。 */
export function ListRow({
  title,
  subtitle,
  value,
  icon,
  leading,
  trailing,
  onPress,
  divider = false,
  danger = false,
  testID,
}: ListRowProps) {
  const b = useBiz();
  const c = b.c;
  const body = (
    <>
      {leading ??
        (icon ? (
          <XhIcon name={icon} color={c.text.secondary} size={20} />
        ) : null)}
      <View style={styles.grow}>
        <Text
          numberOfLines={1}
          style={[b.type.body, danger && { color: c.status.danger.onLight }]}
        >
          {title}
        </Text>
        {subtitle ? (
          <Text numberOfLines={2} style={[b.type.hint, styles.sub]}>
            {subtitle}
          </Text>
        ) : null}
      </View>
      {value ? <Text style={b.type.hint}>{value}</Text> : null}
      {trailing ??
        (onPress ? (
          <XhIcon name="chevron" color={c.text.muted} size={14} />
        ) : null)}
    </>
  );
  const rowStyle = [
    styles.row,
    {
      paddingHorizontal: b.theme.spacing.lg,
      gap: b.theme.spacing.md,
    },
    divider && {
      borderBottomWidth: StyleSheet.hairlineWidth,
      borderBottomColor: c.border.subtle,
    },
  ];
  return onPress ? (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      onPress={onPress}
      android_ripple={{ color: alpha(c.text.primary, 0.08) }}
      style={rowStyle}
    >
      {body}
    </Pressable>
  ) : (
    <View testID={testID} style={rowStyle}>
      {body}
    </View>
  );
}

type UserRowProps = {
  user: UserItem;
  onPress: () => void;
  /** 关注按钮;自己那一行不给。 */
  onFollow?: () => void;
  /** 关注请求在途。 */
  busy?: boolean;
  /** 「发私聊」按钮。 */
  onDirect?: () => void;
  testID?: string;
};

/** 一行用户:头像、昵称和等级、签名,右边关注按钮,同 Compose `UserRow`。 */
export function UserRow({
  user,
  onPress,
  onFollow,
  busy = false,
  onDirect,
  testID,
}: UserRowProps) {
  const b = useBiz();
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      onPress={onPress}
      android_ripple={{ color: alpha(b.c.text.primary, 0.08) }}
      style={[
        styles.user,
        {
          paddingHorizontal: b.theme.spacing.lg,
          gap: b.theme.spacing.md,
        },
      ]}
    >
      <Avatar
        url={user.avatarUrl}
        name={user.displayName}
        seed={user.accountId}
        size={44}
      />
      <View style={styles.grow}>
        <View style={styles.nameRow}>
          <Text
            numberOfLines={1}
            style={[b.type.body, styles.semibold, styles.shrink]}
          >
            {user.displayName}
          </Text>
          <LevelBadge level={user.level} />
        </View>
        <Text numberOfLines={1} style={b.type.hint}>
          {user.signature?.trim() ? user.signature : '这个人很懒，还没写签名'}
        </Text>
      </View>
      {onDirect ? (
        <XhButton
          label="发私聊"
          onPress={onDirect}
          variant="secondary"
          small
          testID="user-direct"
        />
      ) : null}
      {onFollow ? (
        <XhButton
          label={followLabel(user.relation)}
          onPress={onFollow}
          variant={user.relation.following ? 'secondary' : 'primary'}
          busy={busy}
          small
          testID="user-follow"
        />
      ) : null}
    </Pressable>
  );
}

/** 一道细分隔线(卡片里分组)。 */
export function XhDivider({ inset = 0 }: { inset?: number }) {
  const b = useBiz();
  return (
    <View
      style={{
        height: StyleSheet.hairlineWidth,
        backgroundColor: b.c.border.subtle,
        marginLeft: inset,
      }}
    />
  );
}

const styles = StyleSheet.create({
  card: { borderWidth: 0.6, overflow: 'hidden' },
  row: { minHeight: 52, flexDirection: 'row', alignItems: 'center' },
  grow: { flex: 1 },
  sub: { marginTop: 2 },
  user: { flexDirection: 'row', alignItems: 'center', paddingVertical: 10 },
  nameRow: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  semibold: { fontWeight: '600' },
  shrink: { flexShrink: 1 },
});
