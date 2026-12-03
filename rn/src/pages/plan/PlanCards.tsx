import React from 'react';
import { Pressable, StyleSheet, Switch, Text, View } from 'react-native';
import { useBiz } from '../../theme';
import { XhButton, XhIcon, XhIconButton, XhTag } from '../../ui';
import type { ScheduleGroupEntry } from './timeline';
import type { ScheduleItem } from './types';

/*
 * 安排页自己的几张卡,尺寸照 Compose(ScheduledTasks.kt 的 ScheduleCard / AlarmCard,PlanScreen.kt 的 AgendaCard、
 * DayHeader、PastHeader):白卡圆角 16、左 16 右 12 上下 12、三行间隔 3。颜色换成 semantic,深色下跟着变。
 */

/** 一条定时任务:左边三行(做什么 + 循环小标签、重复规则与下次、上次结果),右边开关(一次性做完的灰掉)。 */
export function ScheduleCard({
  plan,
  onPress,
  onToggle,
  onMore,
  showTag = false,
}: {
  plan: ScheduleItem;
  onPress: () => void;
  onToggle: (on: boolean) => void;
  /** 右边「⋯」:升起操作面板(看对话、立即执行、改时间、删除),让删除看得见。 */
  onMore?: () => void;
  /** 时间线上在标题后挂「每天」「每周三」这类小标签;「重复的」里不挂。 */
  showTag?: boolean;
}) {
  const b = useBiz();
  const c = b.c;
  const tag = showTag ? plan.tag : null;
  return (
    <Pressable
      testID={`plan-schedule-${plan.id}`}
      accessibilityRole="button"
      accessibilityLabel={plan.title}
      onPress={onPress}
      style={[
        styles.card,
        styles.row,
        {
          backgroundColor: c.surface.default,
          borderRadius: b.theme.radius.lg,
          gap: b.theme.spacing.md,
        },
      ]}
    >
      <View style={[styles.grow, styles.lines]}>
        {tag == null ? (
          <Text numberOfLines={2} style={[b.type.body, styles.semibold]}>
            {plan.title}
          </Text>
        ) : (
          <View style={[styles.row, { gap: b.theme.spacing.xs }]}>
            <Text
              numberOfLines={2}
              style={[b.type.body, styles.semibold, styles.shrink]}
            >
              {plan.title}
            </Text>
            <XhTag label={tag} testID="plan-repeat-tag" />
          </View>
        )}
        <Text numberOfLines={2} style={b.type.caption}>
          {plan.line}
        </Text>
        <Text
          numberOfLines={1}
          testID={`plan-last-${plan.id}`}
          style={[
            b.type.hint,
            {
              color: plan.delivered ? c.status.success.onLight : c.text.muted,
            },
          ]}
        >
          {plan.last}
        </Text>
      </View>
      {onMore ? (
        <XhIconButton
          icon="more"
          label={`${plan.title} 更多操作：改时间、删除`}
          onPress={onMore}
          testID={`plan-more-${plan.id}`}
        />
      ) : null}
      <Switch
        testID={`plan-switch-${plan.id}`}
        accessibilityLabel={plan.title}
        value={plan.enabled}
        disabled={!plan.canToggle}
        onValueChange={onToggle}
        trackColor={{ true: c.brand.primary, false: c.surface.neutral }}
        thumbColor={c.text.inverse}
        style={
          !plan.canToggle && { opacity: b.theme.interaction.disabledOpacity }
        }
      />
    </Pressable>
  );
}

/**
 * 同组的几条定时任务(外卖跟进:查单、问反馈)合成的一张白卡,同 Compose `ScheduleGroupCard`:
 * 标题「外卖跟进 · 店名」,下面每条一行;点卡升起整组的面板,点某一行升起那一条的面板。
 */
export function ScheduleGroupCard({
  group,
  onPress,
  onMember,
}: {
  group: ScheduleGroupEntry;
  onPress: () => void;
  onMember: (plan: ScheduleItem) => void;
}) {
  const b = useBiz();
  const c = b.c;
  return (
    <Pressable
      testID={`plan-group-${group.info.group}`}
      accessibilityRole="button"
      accessibilityLabel={group.info.title}
      onPress={onPress}
      style={[
        styles.card,
        styles.lines,
        { backgroundColor: c.surface.default, borderRadius: b.theme.radius.lg },
      ]}
    >
      <Text numberOfLines={2} style={[b.type.body, styles.semibold]}>
        {group.info.title}
      </Text>
      {group.members.map(m => (
        <Pressable
          key={m.id}
          testID={`plan-group-member-${m.id}`}
          accessibilityRole="button"
          accessibilityLabel={m.memberLabel}
          onPress={() => onMember(m)}
        >
          <Text
            numberOfLines={2}
            style={[
              b.type.caption,
              { color: m.enabled ? c.text.secondary : c.text.muted },
            ]}
          >
            {m.memberLine}
          </Text>
        </Pressable>
      ))}
    </Pressable>
  );
}

/** 没开准时闹钟:浅橙卡片,写明后果,右边「去开启」。 */
export function AlarmCard({
  title,
  body,
  action,
  onOpen,
}: {
  title: string;
  body: string;
  action: string;
  onOpen: () => void;
}) {
  const b = useBiz();
  const c = b.c;
  return (
    <View
      testID="plans-alarm"
      style={[
        styles.row,
        {
          backgroundColor: c.background.accentSoft,
          borderRadius: b.theme.radius.lg,
          padding: b.theme.spacing.md,
          gap: b.theme.spacing.md,
        },
      ]}
    >
      <View style={[styles.alarmIcon, { backgroundColor: c.surface.default }]}>
        <XhIcon name="alarm" color={c.brand.primary} size={20} />
      </View>
      <View style={[styles.grow, styles.alarmText]}>
        <Text style={[b.type.body, styles.semibold]}>{title}</Text>
        <Text style={b.type.caption}>{body}</Text>
      </View>
      <XhButton label={action} onPress={onOpen} testID="plans-alarm-open" />
    </View>
  );
}

/** 「已过去(n)」,点一下展开 / 收起。 */
export function PastHeader({
  count,
  expanded,
  onToggle,
}: {
  count: number;
  expanded: boolean;
  onToggle: () => void;
}) {
  const b = useBiz();
  const c = b.c;
  return (
    <Pressable
      testID="plan-past"
      accessibilityRole="button"
      accessibilityLabel={expanded ? '收起已过去' : '展开已过去'}
      accessibilityState={{ expanded }}
      onPress={onToggle}
      style={[
        styles.row,
        { paddingVertical: b.theme.spacing.sm, gap: b.theme.spacing.xs },
      ]}
    >
      <Text
        style={[b.type.body, styles.semibold, { color: c.text.secondary }]}
      >{`已过去（${count}）`}</Text>
      <View style={{ transform: [{ rotate: expanded ? '270deg' : '90deg' }] }}>
        <XhIcon name="chevron" color={c.text.muted} size={12} />
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  card: { paddingLeft: 16, paddingRight: 12, paddingVertical: 12 },
  row: { flexDirection: 'row', alignItems: 'center' },
  lines: { gap: 3 },
  grow: { flex: 1 },
  shrink: { flexShrink: 1 },
  semibold: { fontWeight: '600' },
  alarmIcon: {
    width: 36,
    height: 36,
    borderRadius: 18,
    alignItems: 'center',
    justifyContent: 'center',
  },
  alarmText: { gap: 2 },
});
