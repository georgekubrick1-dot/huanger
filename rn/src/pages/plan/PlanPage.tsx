import React, { useEffect, useMemo, useRef, useState } from 'react';
import { FlatList, StyleSheet, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { bizApi } from '../../api';
import { usePager } from '../../api';
import type { PageState } from '../../api/paging';
import type { TripItem } from '../../api/models';
import { hostPlans } from '../../bridge/host';
import { bizPage, nav } from '../../nav';
import { useBiz } from '../../theme';
import {
  EmptyState,
  ErrorState,
  LoadingState,
  PagerFooter,
  XhActionSheet,
  XhDialog,
  XhTopBar,
} from '../../ui';
import type { SheetAction } from '../../ui';
import { initialError, initialLoading } from '../../api/paging';

import {
  cardOf,
  filterLabel,
  filterTimeline,
  isPlannedTrip,
  overviewOf,
  toggleFilter,
} from './cards';
import type { PlanFilter } from './cards';
import {
  focusNear,
  focusOf,
  focusRun,
  focusText,
  focusTrigger,
} from '../../nav/focus';
import {
  PlanBackdrop,
  PlanDayHeader,
  PlanEntryCard,
  PlanOverviewCard,
} from './PlanTimelineParts';
import {
  buildTimeline,
  isEmptyTimeline,
  nextRegroupAt,
  splitGroups,
  timeLabel,
} from './timeline';
import type { PlanEntry, ScheduleGroupEntry } from './timeline';
import { parsePreview } from './types';
import type { AgendaEntry, PlanLabels, ScheduleItem } from './types';
import { BAD_TIME, planError, usePlans } from './usePlans';
import type { PlansController } from './usePlans';

export type PlanView = 'Timeline' | 'Repeating';

const EMPTY_TIMELINE =
  '还没有安排。跟晃儿说「明早 8 点提醒我…」或让它规划一条路线，就会出现在这里';

/**
 * 「安排」Tab(登记名 XhPlan)。时间线照定稿「07 · 安排」(Figma DQraXcxb3jE2SSWiaMJLzy 4188:17222):
 * 暖光窗影背景、顶上概览毛玻璃卡(件安排 / 待你处理 / 下一件),按日分组(大号几号 +「今天 · 11月10日」),
 * 定时任务、晃儿记下的事和我的行程统一成事项卡;没定时间的放「待定」,过去的仅保留数据不展示。
 * 不显示「时间线 / 重复的」Tab 或页内权限条；本页不拦截闹钟权限，也不自动跳系统设置。
 * 点定时任务或跟进组打开操作面板，点记下的事可看对话、标记完成、删除，路线点开详情。
 *
 * 定时任务和记下的事都在本机:经原生桥(hostPlans)读写,调度、改时间、立即执行全是 App 现有的 Kotlin 逻辑;行程走后端。
 * 兼容旧宿主的 `view` / `seq` 参数：Repeating 入口统一归一为 Timeline。
 */
export function PlanPage({
  view: initial,
  seq,
}: {
  view?: string;
  seq?: number;
}) {
  useEffect(() => {
    if (initial === 'Repeating') {
      hostPlans.setView('Timeline');
    }
  }, [initial, seq]);
  const c = usePlans();
  const b = useBiz();
  const insets = useSafeAreaInsets();
  return (
    <View testID="rn-plan" style={styles.page}>
      <PlanBackdrop />
      {b.isDark ? (
        <View
          testID="plan-dark-header"
          style={[
            styles.darkHeader,
            { paddingTop: insets.top, height: insets.top + 44 },
          ]}
        >
          <Text accessibilityRole="header" style={styles.darkTitle}>
            安排
          </Text>
        </View>
      ) : (
        <XhTopBar title="安排" onBack={null} background="transparent" />
      )}
      <TimelineList c={c} />
    </View>
  );
}

// ---------- 时间线 ----------

type Row =
  | { key: string; type: 'overview' }
  | { key: string; type: 'error'; text: string }
  | { key: string; type: 'loading' }
  | { key: string; type: 'tripsError' }
  | { key: string; type: 'empty' }
  | { key: string; type: 'filterEmpty'; text: string }
  | { key: string; type: 'day'; day: number | null; label: string }
  | { key: string; type: 'entry'; entry: PlanEntry; withDate: boolean }
  | { key: string; type: 'footer' };

/**
 * 时间线上一行一行摆什么:定稿的概览卡在最上;闹钟提示、出错、空态照旧;按日分组(日期头 + 事项卡),
 * 没定时间的放「待定」,过去的完全不渲染。行程只放已发布、已加入、报过名的(草稿不进安排)。
 */
export function timelineRows(
  data: ReturnType<typeof buildTimeline>,
  trips: PageState<TripItem>,
  error: string | null,
  filter: PlanFilter | null = null,
  filterEmpty = '这一类暂时没有安排',
): Row[] {
  const rows: Row[] = [{ key: 'overview', type: 'overview' }];
  if (error) {
    rows.push({ key: 'error', type: 'error', text: error });
  }
  const empty = isEmptyTimeline(data);
  if (filter != null && filter !== 'coming') {
    // 待处理、以往:筛完是空的就说一句,不显示「还没有安排」那段引导
    if (empty && !initialLoading(trips)) {
      rows.push({
        key: 'filter-empty',
        type: 'filterEmpty',
        text: filterEmpty,
      });
    }
  } else if (empty && initialLoading(trips)) {
    rows.push({ key: 'loading', type: 'loading' });
  } else if (empty && initialError(trips)) {
    rows.push({ key: 'trips-error', type: 'tripsError' });
  } else if (empty && trips.endReached) {
    rows.push({ key: 'empty', type: 'empty' });
  }
  const entries = (list: PlanEntry[], withDate: boolean) =>
    list.forEach(e =>
      rows.push({ key: e.key, type: 'entry', entry: e, withDate }),
    );
  data.days.forEach(d => {
    rows.push({
      key: `day:${d.date}`,
      type: 'day',
      day: d.day,
      label: d.label,
    });
    entries(d.entries, false);
  });
  if (data.pending.length > 0) {
    rows.push({ key: 'pending', type: 'day', day: null, label: '待定' });
    entries(data.pending, false);
  }
  if (!empty) {
    rows.push({ key: 'trips-footer', type: 'footer' });
  }
  return rows;
}

function TimelineList({ c }: { c: PlansController }) {
  const { pager, state: trips } = usePager(
    (cursor, limit) => bizApi.trips({ cursor, limit }),
    [],
    undefined,
    { key: 'trips', persist: true },
  );
  const listRef = useRef<FlatList<Row>>(null);
  const scrollRetry = useRef<ReturnType<typeof setTimeout> | null>(null);
  const scrollAttempts = useRef(0);
  useEffect(
    () => () => {
      if (scrollRetry.current) clearTimeout(scrollRetry.current);
    },
    [],
  );
  const [acting, setActing] = useState<ScheduleItem | null>(null);
  const [groupActing, setGroupActing] = useState<ScheduleGroupEntry | null>(
    null,
  );
  const [agendaActing, setAgendaActing] = useState<AgendaEntry | null>(null);
  const [agendaDeleting, setAgendaDeleting] = useState<AgendaEntry | null>(
    null,
  );
  // 现在几点:读到新的安排、翻到新的行程时重算(同 Compose remember(snapshot, items, agendaVersion));
  // 页面停着跨过某条的时间(或零点)时 clock 走一下再重算,回到前台时 usePlans 重读也会重算(0.6.18.3)
  const [clock, setClock] = useState(0);
  const { data, now } = useMemo(() => {
    const t = Date.now();
    return {
      now: t,
      data: buildTimeline(
        c.plans.schedules,
        trips.items.filter(isPlannedTrip),
        c.plans.agenda,
        t,
        c.plans.groups,
      ),
    };
    // clock 只是重算的信号
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [c.plans, trips.items, clock]);
  useEffect(() => {
    // setTimeout 最长约 24.8 天,多出的到点再算一次
    const wait = Math.min(
      nextRegroupAt(data, now) - Date.now() + 500,
      2 ** 31 - 1,
    );
    const timer = setTimeout(() => setClock(x => x + 1), Math.max(wait, 1000));
    return () => clearTimeout(timer);
  }, [data, now]);
  const overview = overviewOf(data);
  const L = c.plans.labels;
  // 顶上三个筛选(0.6.17):null 是默认视图(同以前,只摆往后的),再点生效的那个回到默认
  const [filter, setFilter] = useState<PlanFilter | null>(null);
  const shown = useMemo(
    () => filterTimeline(data, filter, now),
    [data, filter, now],
  );
  const rows = timelineRows(shown, trips, c.error, filter, L.filterEmpty);
  const onFilter = (f: PlanFilter) => {
    setFilter(old => toggleFilter(old, f));
    scrollAttempts.current = 0;
    if (scrollRetry.current) clearTimeout(scrollRetry.current);
    listRef.current?.scrollToOffset({ offset: 0, animated: false });
  };
  const render = ({ item: r }: { item: Row }) => {
    switch (r.type) {
      case 'overview':
        return (
          <PlanOverviewCard
            items={[
              {
                key: 'coming',
                count: overview.total,
                label: filterLabel(L.filterComing, overview.total),
              },
              {
                key: 'todo',
                count: overview.needsYou,
                label: filterLabel(L.filterTodo, overview.needsYou),
              },
              {
                key: 'past',
                count: overview.past,
                label: filterLabel(L.filterPast, overview.past),
              },
            ]}
            active={filter}
            onPress={onFilter}
          />
        );
      case 'error':
        return <ErrorLine text={r.text} />;
      case 'loading':
        return <LoadingState />;
      case 'tripsError':
        return <ErrorState error={trips.error} onRetry={() => pager.retry()} />;
      case 'empty':
        return <EmptyState text={EMPTY_TIMELINE} />;
      case 'filterEmpty':
        return <EmptyState text={r.text} />;
      case 'day':
        return <PlanDayHeader day={r.day} label={r.label} />;
      case 'footer':
        return (
          <PagerFooter state={trips} onRetry={() => pager.retry()} endText="" />
        );
      case 'entry':
        return (
          <EntryRow
            entry={r.entry}
            withDate={r.withDate || filter === 'past'}
            onSchedule={setActing}
            onGroup={setGroupActing}
            onAgenda={setAgendaActing}
          />
        );
    }
  };
  return (
    <>
      <FlatList
        ref={listRef}
        testID="plan-timeline"
        data={rows}
        keyExtractor={r => r.key}
        renderItem={render}
        onEndReached={() => pager.loadMore()}
        onEndReachedThreshold={1}
        onScrollToIndexFailed={({ index, averageItemLength }) => {
          listRef.current?.scrollToOffset({
            offset: Math.max(1, averageItemLength) * index,
            animated: true,
          });
          if (scrollRetry.current) clearTimeout(scrollRetry.current);
          if (scrollAttempts.current++ < 3) {
            scrollRetry.current = setTimeout(() => {
              listRef.current?.scrollToIndex({ index, animated: true });
            }, 250);
          }
        }}
        contentContainerStyle={styles.timeline}
      />
      <ScheduleDialogs
        c={c}
        acting={acting}
        setActing={setActing}
        groupActing={groupActing}
        setGroupActing={setGroupActing}
      />
      <XhActionSheet
        testID="plan-agenda-sheet"
        open={agendaActing != null}
        onClose={() => setAgendaActing(null)}
        title={agendaActing?.title}
        actions={agendaActions(agendaActing, L, setAgendaDeleting, c)}
      />
      <XhDialog
        testID="plan-agenda-delete"
        open={agendaDeleting != null}
        onClose={() => setAgendaDeleting(null)}
        title="删除这项安排?"
        message={agendaDeleting?.title}
        confirmLabel={L.delete}
        cancelLabel={L.cancel}
        danger
        onConfirm={() => {
          const item = agendaDeleting;
          setAgendaDeleting(null);
          if (item) {
            c.act(() => hostPlans.removeAgenda(item.id));
          }
        }}
      />
    </>
  );
}

function agendaActions(
  item: AgendaEntry | null,
  L: PlanLabels,
  onDelete: (item: AgendaEntry) => void,
  c: PlansController,
): SheetAction[] {
  if (!item) {
    return [];
  }
  const list: SheetAction[] = [
    {
      label: L.openChat,
      // 定位到记下这件事的那一轮并闪烁(0.6.17);找不到就停在末尾
      onPress: () =>
        nav.conversation(
          item.threadId,
          focusOf(focusRun(item.runId), focusNear(item.createdAtMs)),
        ),
    },
  ];
  if (
    !item.done &&
    (!item.status ||
      ['SCHEDULED', 'QUEUED', 'PAID', 'READY_TO_USE'].includes(item.status))
  ) {
    list.push({
      label: '标记完成',
      onPress: () => {
        c.act(() => hostPlans.markAgendaDone(item.id));
      },
    });
  }
  list.push({ label: L.delete, danger: true, onPress: () => onDelete(item) });
  return list;
}

function EntryRow({
  entry: e,
  withDate,
  onSchedule,
  onGroup,
  onAgenda,
}: {
  entry: PlanEntry;
  withDate: boolean;
  onSchedule: (p: ScheduleItem) => void;
  onGroup: (g: ScheduleGroupEntry) => void;
  onAgenda: (a: AgendaEntry) => void;
}) {
  const time =
    e.atMs != null
      ? timeLabel(e.atMs, withDate || e.kind === 'agenda')
      : '待定';
  const card = cardOf(e);
  switch (e.kind) {
    case 'schedule':
      return (
        <PlanEntryCard
          testID={`plan-schedule-${e.plan.id}`}
          time={time}
          card={card}
          onPress={() => onSchedule(e.plan)}
        />
      );
    case 'group':
      return (
        <PlanEntryCard
          testID={`plan-group-${e.group.info.group}`}
          time={time}
          card={card}
          onPress={() => onGroup(e.group)}
        />
      );
    case 'trip':
      return (
        <PlanEntryCard
          testID={`plan-trip-${e.trip.route.id}`}
          time={time}
          card={card}
          onPress={() => nav.open(bizPage.route(e.trip.route.id))}
        />
      );
    case 'agenda':
      return (
        <PlanEntryCard
          testID="plan-agenda"
          time={time}
          card={card}
          onPress={() => onAgenda(e.item)}
        />
      );
  }
}

function ErrorLine({ text }: { text: string }) {
  const b = useBiz();
  return (
    <Text
      testID="plan-error"
      style={[b.type.hint, { color: b.c.status.danger.onLight }]}
    >
      {text}
    </Text>
  );
}

// ---------- 重复的 ----------

type RepeatingCard =
  | { kind: 'schedule'; key: string; atMs: number; plan: ScheduleItem }
  | { kind: 'group'; key: string; atMs: number; group: ScheduleGroupEntry };

/** 「重复的」一段里的卡:同组的合成一张(还有开着的成员就算进行中),按时间排,同 Compose `RepeatingSchedules`。 */
export function repeatingCards(
  schedules: readonly ScheduleItem[],
  infos: PlansController['plans']['groups'],
  running: boolean,
): RepeatingCard[] {
  const { singles, groups } = splitGroups(schedules, infos);
  const cards: RepeatingCard[] = [
    ...singles
      .filter(p => p.enabled === running)
      .map(
        (plan): RepeatingCard => ({
          kind: 'schedule',
          key: plan.id,
          atMs: plan.nextAtMs,
          plan,
        }),
      ),
    ...groups
      .filter(g => g.enabled === running)
      .map(
        (group): RepeatingCard => ({
          kind: 'group',
          key: `g:${group.info.group}`,
          atMs: group.atMs,
          group,
        }),
      ),
  ];
  return cards.sort((x, y) => x.atMs - y.atMs);
}

// ---------- 定时任务的操作面板、改时间、删除确认 ----------

function ScheduleDialogs({
  c,
  acting,
  setActing,
  groupActing,
  setGroupActing,
}: {
  c: PlansController;
  acting: ScheduleItem | null;
  setActing: (p: ScheduleItem | null) => void;
  groupActing: ScheduleGroupEntry | null;
  setGroupActing: (g: ScheduleGroupEntry | null) => void;
}) {
  const b = useBiz();
  const L = c.plans.labels;
  const [editing, setEditing] = useState<ScheduleItem | null>(null);
  const [deleting, setDeleting] = useState<ScheduleItem | null>(null);
  const [groupDeleting, setGroupDeleting] = useState<ScheduleGroupEntry | null>(
    null,
  );
  const [preview, setPreview] = useState<string[]>([]);
  const [editError, setEditError] = useState<string | null>(null);
  const previewSeq = useRef(0);
  const refreshPreview = (plan: ScheduleItem, value: string) => {
    const n = ++previewSeq.current;
    hostPlans.preview(plan.id, value).then(
      json => {
        if (n === previewSeq.current) {
          const p = parsePreview(json);
          setPreview(p.valid ? p.times : []);
        }
      },
      () => n === previewSeq.current && setPreview([]),
    );
  };
  const startEdit = (plan: ScheduleItem) => {
    setEditError(null);
    setPreview([]);
    setEditing(plan);
    refreshPreview(plan, plan.editTime);
  };
  const actions: SheetAction[] = acting
    ? [
        {
          label: L.openChat,
          // 定位到这条计划最近一次到点的那一轮,没有就建它的那一轮(0.6.17)
          onPress: () =>
            nav.conversation(
              acting.threadId,
              focusOf(
                focusRun(acting.originRun),
                focusText(acting.title),
                focusTrigger(acting.id),
              ),
            ),
        },
        {
          label: L.runNow,
          onPress: () => {
            c.act(() => hostPlans.runNow(acting.id));
          },
        },
        { label: L.editTime, onPress: () => startEdit(acting) },
        // 周期任务每次新开的对话(最近 5 次),点开就是那一次
        ...(acting.chats ?? []).slice(0, 5).map(
          (chat): SheetAction => ({
            label: `${L.pastRuns ?? ''} · ${chat.title}`,
            // 周期任务每次新开的对话:打开就是那一次,停在末尾(那一次的结果就在最后)
            onPress: () => nav.conversation(chat.conversationId),
          }),
        ),
        { label: L.delete, danger: true, onPress: () => setDeleting(acting) },
        ...(acting.canToggle
          ? [
              {
                label: acting.enabled ? '暂停' : '恢复',
                onPress: () => {
                  c.act(() => hostPlans.setEnabled(acting.id, !acting.enabled));
                },
              },
            ]
          : []),
      ]
    : [];
  const groupActions: SheetAction[] = groupActing
    ? [
        {
          label: L.openChat,
          onPress: () =>
            nav.conversation(
              groupActing.info.threadId,
              focusOf(
                ...groupActing.members.map(m => focusRun(m.originRun)),
                ...groupActing.members.map(m => focusTrigger(m.id)),
              ),
            ),
        },
        ...groupActing.members.map(
          (m): SheetAction => ({
            label: m.memberLabel,
            onPress: () => setActing(m),
          }),
        ),
        {
          label: L.groupDelete,
          danger: true,
          onPress: () => setGroupDeleting(groupActing),
        },
      ]
    : [];
  return (
    <>
      <XhActionSheet
        testID="plan-group-sheet"
        open={groupActing != null}
        onClose={() => setGroupActing(null)}
        title={groupActing?.info.title}
        actions={groupActions}
        cancelLabel={L.cancel}
      />
      <XhDialog
        testID="plan-group-delete"
        open={groupDeleting != null}
        onClose={() => setGroupDeleting(null)}
        title={L.groupDeleteTitle}
        message={
          groupDeleting
            ? `${groupDeleting.info.title}\n${L.groupDeleteBody}`
            : undefined
        }
        confirmLabel={L.delete}
        cancelLabel={L.cancel}
        danger
        onConfirm={() => {
          const g = groupDeleting;
          setGroupDeleting(null);
          if (g) {
            c.act(() => hostPlans.removeGroup(g.info.group));
          }
        }}
      />
      <XhActionSheet
        testID="plan-schedule-sheet"
        open={acting != null}
        onClose={() => setActing(null)}
        title={acting?.title}
        actions={actions}
        cancelLabel={L.cancel}
      />
      <XhDialog
        testID="plan-edit"
        open={editing != null}
        onClose={() => setEditing(null)}
        title={L.editTitle}
        confirmLabel={L.save}
        cancelLabel={L.cancel}
        input={{ placeholder: L.editLabel, initial: editing?.editTime }}
        onInputChange={t => editing && refreshPreview(editing, t)}
        onConfirm={async value => {
          const plan = editing;
          if (!plan) {
            return;
          }
          let json: string;
          try {
            json = await hostPlans.reschedule(plan.id, value);
          } catch (e) {
            const text = planError(e);
            c.setError(text);
            // 时间不对:同 Compose,对话框留着、提示写在列表顶上;对话框里另写一遍(遮罩下看不清列表)。别的失败关掉对话框
            if ((e as { code?: unknown } | null)?.code === BAD_TIME) {
              setEditError(text);
            } else {
              setEditing(null);
            }
            return;
          }
          await c.act(() => Promise.resolve(json));
          setEditing(null);
        }}
      >
        <View style={styles.preview}>
          {editError ? <ErrorLine text={editError} /> : null}
          {preview.length > 0 ? (
            <>
              <Text style={b.type.hint}>{L.preview}</Text>
              {preview.map((t, i) => (
                <Text
                  key={t}
                  testID={`plan-preview-${i}`}
                  style={b.type.hint}
                >{`${i + 1}  ${t}`}</Text>
              ))}
            </>
          ) : null}
        </View>
      </XhDialog>
      <XhDialog
        testID="plan-delete"
        open={deleting != null}
        onClose={() => setDeleting(null)}
        title={L.deleteTitle}
        message={deleting?.goal}
        confirmLabel={L.delete}
        cancelLabel={L.cancel}
        danger
        onConfirm={() => {
          const plan = deleting;
          setDeleting(null);
          if (plan) {
            c.act(() => hostPlans.remove(plan.id));
          }
        }}
      />
    </>
  );
}

const styles = StyleSheet.create({
  darkHeader: { alignItems: 'center' },
  darkTitle: {
    color: '#E5E5E5',
    fontSize: 18,
    lineHeight: 24,
    fontWeight: '600',
    marginTop: 2.7,
  },
  page: { flex: 1 },
  list: { paddingHorizontal: 16, paddingTop: 8, flexGrow: 1 },
  // 定稿:左右各 12、概览卡在顶栏下 10,卡与卡 12;日期分组之间多 4(分组间距 16)
  timeline: {
    paddingHorizontal: 12,
    paddingTop: 10,
    paddingBottom: 24,
    gap: 12,
    flexGrow: 1,
  },
  segments: { flexDirection: 'row' },
  preview: { gap: 2 },
});
