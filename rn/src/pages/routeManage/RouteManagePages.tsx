import React, { useRef, useState } from 'react';
import {
  ActivityIndicator,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { alpha, useBiz } from '../../theme';
import { useSession } from '../../bridge/hooks';
import { bizApi, errorText, useLoadable } from '../../api';
import { scene } from '../../../vendor/xianhuang/tokens';
import type { ApplicationItem, MemberItem, RouteSplitInfo } from '../../api';
import { Asset } from '../../../vendor/xianhuang/design-rn/src/primitives';
import { isSplit } from '../route/rules';
import { bizPage, nav } from '../../nav';
import * as copy from '../../biz/copy';
import {
  Avatar,
  ErrorState,
  LoadableView,
  LoadingState,
  XhButton,
  XhCard,
  XhDialog,
  XhIcon,
  XhTopBar,
  toast,
} from '../../ui';
import type { TabItem } from '../../ui';

/**
 * 报名管理的筛选,照线上小程序 `subpackages/route/applications`:全部 / 待审核 / 已处理(本地按状态分),
 * 代买路线多一个「收款」(需求 29)。
 */
export type ApplicationTab = 'All' | 'Pending' | 'Processed' | 'Payments';
export const APPLICATION_TABS: ReadonlyArray<TabItem<ApplicationTab>> = [
  { value: 'All', label: '全部' },
  { value: 'Pending', label: '待审核' },
  { value: 'Processed', label: '已处理' },
];
const PAYMENTS_TAB: TabItem<ApplicationTab> = {
  value: 'Payments',
  label: '收款',
};
/** 一次最多取这么多条报名(一条路线人数有限,够用)。 */
const MAX_APPLICATIONS = 500;

/** 取这条路线的全部报名(按页取完),本地再按筛选分。 */
async function loadAllApplications(id: string): Promise<ApplicationItem[]> {
  const all: ApplicationItem[] = [];
  let cursor: string | null = null;
  do {
    const page = await bizApi.applications(id, { cursor, limit: 50 });
    all.push(...page.items);
    cursor = page.nextCursor;
  } while (cursor && all.length < MAX_APPLICATIONS);
  return all;
}

/** 报名页的配色:浅色取令牌 scene.routeApplicationsParity(小程序原值);深色令牌没有,用 semantic 深色同位色替身。 */
function useAppColors() {
  const b = useBiz();
  const c = b.c;
  if (!b.isDark) {
    const p = scene.routeApplicationsParity;
    return {
      surface: p.surface,
      page: p.page,
      border: p.border,
      ink: p.ink,
      secondary: p.secondary,
      accentSoft: p.accentSoft,
      brandWash: p.brandWash,
      warning: p.warning,
      warningSoft: p.warningSoft,
      warningBorder: p.warningBorder,
      danger: p.danger,
      dangerSoft: p.dangerSoft,
      dangerBorder: p.dangerBorder,
      success: p.success,
      successSoft: p.successSoft,
      successBorder: p.successBorder,
    };
  }
  return {
    surface: c.surface.default,
    page: c.background.page,
    border: c.border.subtle,
    ink: c.text.primary,
    secondary: c.text.secondary,
    accentSoft: c.background.accentSoft,
    brandWash: alpha(c.brand.primary, 0.24),
    warning: c.text.accent,
    warningSoft: c.status.warning.background,
    warningBorder: alpha(c.text.accent, 0.4),
    danger: c.status.danger.foreground,
    dangerSoft: c.status.danger.background,
    dangerBorder: alpha(c.status.danger.foreground, 0.4),
    success: c.status.success.foreground,
    successSoft: c.status.success.background,
    successBorder: alpha(c.status.success.foreground, 0.4),
  };
}
type AppColors = ReturnType<typeof useAppColors>;

/** 状态徽标的色调(同小程序 status--warning / success / danger / muted)。 */
function statusTone(
  status: string,
): 'warning' | 'success' | 'danger' | 'muted' {
  switch (status) {
    case 'PENDING':
      return 'warning';
    case 'APPROVED':
      return 'success';
    case 'REJECTED':
      return 'danger';
    default:
      return 'muted';
  }
}

/**
 * 报名管理,版式照线上小程序「报名审核」:顶上审核概览(待审核条数)、全部 / 待审核 / 已处理胶囊筛选(带计数)、
 * 每条一张申请卡(头像、「同行申请人」、名字、提交时间、右上状态、申请留言块)。待审核的卡底部「拒绝」「通过」,
 * 拒绝可填理由(对方能看到);处理完就地改状态。顶栏右边「成员」;代买路线多「收款」。登记名 XhRouteApplications,props `{ id }`。
 */
export function RouteApplicationsPage({ id }: { id: string }) {
  const b = useBiz();
  const k = useAppColors();
  const insets = useSafeAreaInsets();
  const [tab, setTab] = useState<ApplicationTab>('All');
  // 代买路线才有「收款」页签:看路线详情的 costMode
  const { value: routeValue, reload: reloadRoute } = useLoadable(
    () => bizApi.route(id),
    [id],
    { key: `route:${id}` },
  );
  const routeInfo = routeValue.kind === 'ready' ? routeValue.value : null;
  const split = routeInfo != null && isSplit(routeInfo.route);
  const tabs: ReadonlyArray<TabItem<ApplicationTab>> = split
    ? [...APPLICATION_TABS, PAYMENTS_TAB]
    : APPLICATION_TABS;
  const { value, reload, set } = useLoadable(
    () => loadAllApplications(id),
    [id],
    { key: `route-apps:${id}` },
  );
  const items = value.kind === 'ready' ? value.value : [];
  const pendingCount = items.filter(a => a.status === 'PENDING').length;
  const processedCount = items.length - pendingCount;
  const countOf = (t: ApplicationTab) =>
    t === 'All'
      ? items.length
      : t === 'Pending'
      ? pendingCount
      : t === 'Processed'
      ? processedCount
      : null;
  const visible = items.filter(a =>
    tab === 'Pending'
      ? a.status === 'PENDING'
      : tab === 'Processed'
      ? a.status !== 'PENDING'
      : true,
  );
  const [busyId, setBusyId] = useState<string | null>(null);
  const busyRef = useRef<string | null>(null);
  const [rejecting, setRejecting] = useState<ApplicationItem | null>(null);

  const decide = (
    a: ApplicationItem,
    done: string,
    next: Partial<ApplicationItem>,
    run: () => Promise<void>,
  ) => {
    if (busyRef.current != null) {
      return;
    }
    busyRef.current = a.id;
    setBusyId(a.id);
    run()
      .then(
        () => {
          toast(done);
          set({
            kind: 'ready',
            value: items.map(x => (x.id === a.id ? { ...x, ...next } : x)),
          });
        },
        e => toast(errorText(e)),
      )
      .finally(() => {
        busyRef.current = null;
        setBusyId(null);
      });
  };

  const caption = { fontSize: 12, lineHeight: 18 } as const;

  const topBar = (
    <XhTopBar
      title="报名管理"
      background={k.page}
      right={
        <Pressable
          testID="applications-members"
          accessibilityRole="button"
          onPress={() => nav.open(bizPage.routeMembers(id))}
          style={styles.topLink}
        >
          <Text style={[b.type.body, { color: b.c.brand.primary }]}>成员</Text>
        </Pressable>
      }
    />
  );

  const header = (
    <>
      {/* 审核概览 */}
      <View
        testID="applications-summary"
        accessible
        accessibilityLabel={`当前有${pendingCount}条路线申请待审核`}
        style={[
          styles.summary,
          { backgroundColor: k.surface, borderColor: k.border },
        ]}
      >
        <View style={styles.fill}>
          <View style={styles.inline4}>
            <XhIcon name="order" color={k.warning} size={13} />
            <Text
              style={[
                caption,
                styles.semibold,
                { color: k.warning },
                styles.tracking,
              ]}
            >
              审核概览
            </Text>
          </View>
          <View style={styles.summaryTitle}>
            <Text style={[styles.summaryNumber, { color: k.ink }]}>
              {pendingCount}
            </Text>
            <Text style={[styles.summaryUnit, { color: k.ink }]}>
              条申请待审核
            </Text>
          </View>
          <Text style={[caption, styles.summaryDesc, { color: k.secondary }]}>
            {pendingCount
              ? '建议先核对申请人资料与时间冲突，再同意或拒绝'
              : '新的路线申请会在这里提醒你处理'}
          </Text>
        </View>
        <View
          style={[
            styles.summaryBadge,
            { backgroundColor: k.accentSoft, borderColor: k.brandWash },
          ]}
        >
          <XhIcon
            name={pendingCount ? 'clock' : 'checkCircle'}
            color={k.danger}
            size={19}
          />
          <Text
            numberOfLines={1}
            style={[styles.badgeText, { color: k.danger }]}
          >
            {pendingCount ? '优先处理' : '全部处理'}
          </Text>
        </View>
      </View>

      {/* 筛选 */}
      <View
        testID="applications-tabs"
        accessibilityRole="tablist"
        style={[
          styles.filter,
          { backgroundColor: k.surface, borderColor: k.border },
        ]}
      >
        {tabs.map(t => {
          const on = t.value === tab;
          const n = countOf(t.value);
          return (
            <Pressable
              key={t.value}
              testID={`applications-tabs-${t.value}`}
              accessibilityRole="tab"
              accessibilityState={{ selected: on }}
              onPress={() => {
                setTab(t.value);
                // 页面打开后可能刚通过报名、成团:进收款时重取一次,「已收到」等按钮才是最新的
                if (t.value === 'Payments') {
                  reloadRoute();
                }
              }}
              style={[
                styles.filterItem,
                on && { backgroundColor: k.accentSoft },
              ]}
            >
              <Text
                numberOfLines={1}
                style={[
                  caption,
                  styles.semibold,
                  { color: on ? k.danger : k.secondary },
                ]}
              >
                {t.label}
              </Text>
              {n != null ? (
                <View
                  style={[
                    styles.filterCount,
                    {
                      backgroundColor: on ? k.warningSoft : k.accentSoft,
                    },
                  ]}
                >
                  <Text
                    style={[
                      styles.filterCountText,
                      { color: on ? k.danger : k.secondary },
                    ]}
                  >
                    {n}
                  </Text>
                </View>
              ) : null}
            </Pressable>
          );
        })}
      </View>
    </>
  );

  return (
    <View
      testID="route-applications-page"
      style={[styles.page, { backgroundColor: k.page }]}
    >
      {topBar}
      {tab === 'Payments' && routeInfo ? (
        <View style={styles.fill}>
          <View style={styles.appHeader}>{header}</View>
          <PaymentsTab
            id={id}
            canConfirm={
              routeInfo.viewer?.actions.includes('confirm_transfer') === true
            }
            canEditPrice={
              routeInfo.viewer?.actions.includes('edit_price') === true
            }
          />
        </View>
      ) : (
        <ScrollView
          testID="route-applications"
          contentContainerStyle={[
            styles.appList,
            { paddingBottom: 32 + insets.bottom },
          ]}
        >
          {header}
          {value.kind === 'loading' ? (
            <LoadingState />
          ) : value.kind === 'failed' ? (
            <ErrorState error={value.error} onRetry={reload} />
          ) : items.length === 0 ? (
            <ListEmpty text="还没有收到路线申请" />
          ) : visible.length === 0 ? (
            <View style={styles.filteredEmpty}>
              <XhIcon name="ticket" color={b.c.text.muted} size={28} />
              <Text style={[caption, { color: k.secondary }]}>
                当前筛选下暂无申请
              </Text>
              <Pressable
                testID="applications-show-all"
                accessibilityRole="button"
                onPress={() => setTab('All')}
                style={[
                  styles.pillAction,
                  { backgroundColor: k.surface, borderColor: b.c.text.muted },
                ]}
              >
                <Text style={[caption, styles.semibold, { color: k.warning }]}>
                  查看全部
                </Text>
              </Pressable>
            </View>
          ) : (
            <View style={styles.cards}>
              {visible.map(a => (
                <ApplicationCard
                  key={a.id}
                  a={a}
                  k={k}
                  busy={busyId === a.id}
                  locked={busyId != null}
                  onReject={() => setRejecting(a)}
                  onApprove={() =>
                    decide(
                      a,
                      `已通过「${a.applicantName}」`,
                      { status: 'APPROVED' },
                      () => bizApi.approveApplication(a.id),
                    )
                  }
                />
              ))}
              <Text style={[caption, styles.listEnd, { color: k.secondary }]}>
                已显示当前筛选的全部申请
              </Text>
            </View>
          )}
        </ScrollView>
      )}
      <XhDialog
        open={rejecting != null}
        onClose={() => setRejecting(null)}
        title={`拒绝「${rejecting?.applicantName ?? ''}」的报名？`}
        input={{
          placeholder: '理由（可不填，对方能看到）',
          maxLength: 200,
          multiline: true,
        }}
        confirmLabel="拒绝"
        cancelLabel="再想想"
        danger
        testID="reject-dialog"
        onConfirm={reason => {
          const a = rejecting;
          setRejecting(null);
          if (a) {
            decide(
              a,
              `已拒绝「${a.applicantName}」`,
              { status: 'REJECTED', rejectReason: reason?.trim() || null },
              () => bizApi.rejectApplication(a.id, reason || null),
            );
          }
        }}
      />
    </View>
  );
}

/** 一张申请卡(小程序 application-card)。 */
function ApplicationCard({
  a,
  k,
  busy,
  locked,
  onReject,
  onApprove,
}: {
  a: ApplicationItem;
  k: AppColors;
  busy: boolean;
  locked: boolean;
  onReject: () => void;
  onApprove: () => void;
}) {
  const b = useBiz();
  const name = a.applicantName.trim() ? a.applicantName : '晃友';
  const time = copy.dateTime(a.createdAt);
  const tone = statusTone(a.status);
  const pill =
    tone === 'success'
      ? { fg: k.success, bg: k.successSoft, bd: k.successBorder }
      : tone === 'danger'
      ? { fg: k.danger, bg: k.dangerSoft, bd: k.dangerBorder }
      : tone === 'muted'
      ? { fg: k.secondary, bg: k.successSoft, bd: k.border }
      : { fg: k.warning, bg: k.accentSoft, bd: k.dangerBorder };
  const caption = { fontSize: 12, lineHeight: 18 } as const;
  const pending = a.status === 'PENDING';
  return (
    <View
      testID={`application-${a.id}`}
      style={[
        styles.card,
        { backgroundColor: k.surface, borderColor: k.border },
      ]}
    >
      <View style={styles.cardHead}>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`查看${name}的主页`}
          onPress={() => nav.open(bizPage.user(a.applicantId))}
          style={[styles.fill, styles.person]}
        >
          <Avatar url={a.applicantAvatarUrl} name={name} size={48} />
          <View style={styles.fill}>
            <Text
              style={[
                caption,
                styles.semibold,
                styles.applicantLabel,
                { color: k.secondary },
              ]}
            >
              同行申请人
            </Text>
            <Text numberOfLines={1} style={[styles.name, { color: k.ink }]}>
              {name}
            </Text>
            <View style={[styles.inline4, styles.submitted]}>
              <XhIcon name="clock" color={k.secondary} size={13} />
              <Text style={[caption, { color: k.secondary }]}>
                {time ?? '提交时间待确认'}
              </Text>
            </View>
          </View>
        </Pressable>
        <View
          style={[
            styles.status,
            { backgroundColor: pill.bg, borderColor: pill.bd },
          ]}
        >
          <XhIcon
            name={
              tone === 'success'
                ? 'checkCircle'
                : tone === 'danger'
                ? 'closeCircle'
                : 'clock'
            }
            color={pill.fg}
            size={13}
          />
          <Text style={[caption, styles.semibold, { color: pill.fg }]}>
            {copy.applicationLabel(a.status) ?? a.status}
          </Text>
        </View>
      </View>
      <View style={[styles.message, { backgroundColor: k.page }]}>
        <View style={styles.inline4}>
          <XhIcon name="chat" color={k.secondary} size={14} />
          <Text style={[caption, styles.semibold, { color: k.secondary }]}>
            申请留言
          </Text>
        </View>
        <Text numberOfLines={2} style={[styles.messageText, { color: k.ink }]}>
          {a.message?.trim() ? a.message : '申请人暂未留言。'}
        </Text>
        {a.rejectReason?.trim() ? (
          <Text style={[styles.messageText, { color: k.secondary }]}>
            {`拒绝理由：${a.rejectReason}`}
          </Text>
        ) : null}
      </View>
      {pending ? (
        <View style={[styles.footer, { borderTopColor: k.border }]}>
          <Pressable
            testID={`application-reject-${a.id}`}
            accessibilityRole="button"
            accessibilityLabel="拒绝"
            accessibilityState={{ disabled: locked }}
            disabled={locked}
            onPress={onReject}
            style={[
              styles.review,
              { backgroundColor: k.surface, borderColor: k.border },
              locked && styles.dim,
            ]}
          >
            <Text style={[caption, styles.semibold, { color: k.secondary }]}>
              拒绝
            </Text>
          </Pressable>
          <Pressable
            testID={`application-approve-${a.id}`}
            accessibilityRole="button"
            accessibilityLabel="通过"
            accessibilityState={{ disabled: locked, busy }}
            disabled={locked}
            onPress={onApprove}
            style={[
              styles.review,
              { backgroundColor: k.accentSoft, borderColor: k.warningBorder },
              locked && !busy && styles.dim,
            ]}
          >
            {busy ? (
              <ActivityIndicator size="small" color={k.warning} />
            ) : (
              <>
                <Text style={[caption, styles.semibold, { color: k.warning }]}>
                  通过
                </Text>
                <XhIcon name="check" color={k.warning} size={15} />
              </>
            )}
          </Pressable>
        </View>
      ) : null}
      {b.isDark ? null : null}
    </View>
  );
}

/**
 * 成员名单,照 Compose `RouteMembersScreen` + `RouteMembersState`:一行一个人(名字,「发起人」或「11月8日 09:30 加入」),
 * 点名字进主页;我是发起人时别人那行右边「移出」(确认后移出,名额空出来)。登记名 XhRouteMembers,props `{ id }`。
 */
export function RouteMembersPage({ id }: { id: string }) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const me = useSession().accountId;
  const { value, reload, set } = useLoadable(() => bizApi.members(id), [id], {
    key: `route-members:${id}`,
  });
  const [busy, setBusy] = useState(false);
  const [removing, setRemoving] = useState<MemberItem | null>(null);

  const remove = (m: MemberItem) => {
    if (busy) {
      return;
    }
    setBusy(true);
    bizApi
      .removeMember(id, m.accountId)
      .then(
        () => {
          toast(`已移出「${m.displayName}」`);
          if (value.kind === 'ready') {
            set({
              kind: 'ready',
              value: value.value.filter(x => x.accountId !== m.accountId),
            });
          }
        },
        e => toast(errorText(e)),
      )
      .finally(() => setBusy(false));
  };

  return (
    <View
      testID="route-members-page"
      style={[styles.page, { backgroundColor: b.c.background.page }]}
    >
      <XhTopBar title="成员" />
      <View style={styles.fill}>
        <LoadableView value={value} onRetry={reload}>
          {list => {
            const owner = list.some(
              m => m.role === 'OWNER' && m.accountId === me,
            );
            return (
              <ScrollView
                testID="route-members"
                contentContainerStyle={[
                  styles.list,
                  { paddingBottom: 16 + insets.bottom },
                ]}
              >
                {list.map(m => (
                  <XhCard key={m.accountId} testID={`member-${m.accountId}`}>
                    <View style={styles.memberRow}>
                      <Pressable
                        accessibilityRole="button"
                        onPress={() => nav.open(bizPage.user(m.accountId))}
                        android_ripple={{
                          color: alpha(b.c.text.primary, 0.08),
                        }}
                        style={[styles.fill, styles.person]}
                      >
                        <Avatar
                          url={m.avatarUrl}
                          name={m.displayName}
                          size={44}
                        />
                        <View style={styles.fill}>
                          <Text style={[b.type.body, styles.semibold]}>
                            {m.displayName.trim() ? m.displayName : '晃友'}
                          </Text>
                          <Text style={b.type.hint}>
                            {m.role === 'OWNER'
                              ? '发起人'
                              : copy.dateTime(m.joinedAt)
                              ? `${copy.dateTime(m.joinedAt)} 加入`
                              : '成员'}
                          </Text>
                        </View>
                      </Pressable>
                      {m.accountId !== me ? (
                        <XhButton
                          testID={`member-message-${m.accountId}`}
                          label="私信"
                          variant="text"
                          small
                          onPress={() =>
                            nav.open(bizPage.directWith(m.accountId))
                          }
                        />
                      ) : null}
                      {owner && m.role !== 'OWNER' ? (
                        <XhButton
                          testID={`member-remove-${m.accountId}`}
                          label="移出"
                          variant="dangerText"
                          disabled={busy}
                          onPress={() => setRemoving(m)}
                        />
                      ) : null}
                    </View>
                  </XhCard>
                ))}
              </ScrollView>
            );
          }}
        </LoadableView>
      </View>
      <XhDialog
        open={removing != null}
        onClose={() => setRemoving(null)}
        title={`移出「${removing?.displayName ?? ''}」？`}
        message="移出后对方不再是这条路线的成员，名额会空出来。"
        confirmLabel="移出"
        cancelLabel="取消"
        danger
        testID="remove-dialog"
        onConfirm={() => {
          const m = removing;
          setRemoving(null);
          if (m) {
            remove(m);
          }
        }}
      />
    </View>
  );
}

/**
 * 收款(需求 29,发起人):已记的订单与实付合计、每人金额(可改)、每个成员的转账状态和「已收到」。
 * 钱不经过闲晃,这里只记录;改每人金额走 PUT /:id/price,已收到走 settlement confirm。
 */
function PaymentsTab({
  id,
  canConfirm,
  canEditPrice,
}: {
  id: string;
  canConfirm: boolean;
  canEditPrice: boolean;
}) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const { value, reload, set } = useLoadable(
    () => bizApi.routeSplit(id),
    [id],
    {
      key: `route-split:${id}`,
    },
  );
  const [busy, setBusy] = useState<string | null>(null);
  const [editing, setEditing] = useState(false);

  const run = (key: string, task: () => Promise<void>, done: string) => {
    if (busy != null) {
      return;
    }
    setBusy(key);
    task()
      .then(
        async () => {
          toast(done);
          try {
            set({ kind: 'ready', value: await bizApi.routeSplit(id) });
          } catch {
            // 重取失败留着旧的
          }
        },
        e => toast(errorText(e)),
      )
      .finally(() => setBusy(null));
  };

  return (
    <View style={styles.fill} testID="route-payments">
      <LoadableView value={value} onRetry={reload}>
        {(s: RouteSplitInfo) => (
          <ScrollView
            contentContainerStyle={[
              styles.list,
              { paddingBottom: 16 + insets.bottom },
            ]}
          >
            <XhCard style={styles.cardGap} testID="payments-summary">
              <Text style={[b.type.body, styles.semibold]}>
                {[
                  copy.splitStatus(s.splitStatus),
                  s.maxParticipants != null
                    ? `成团进度 ${s.memberCount}/${s.maxParticipants}`
                    : null,
                ]
                  .filter(Boolean)
                  .join(' · ')}
              </Text>
              <Text style={b.type.body}>
                {`每人 ${
                  copy.yuan(s.pricePerPersonCents) ?? '待定'
                } · 已付合计 ${copy.yuan(s.totalPaidCents) ?? '¥0'}`}
              </Text>
              {canEditPrice ? (
                <XhButton
                  testID="payments-edit-price"
                  label="改每人金额"
                  variant="secondary"
                  small
                  onPress={() => setEditing(true)}
                />
              ) : null}
            </XhCard>
            <Text style={[b.type.body, styles.semibold]}>已记订单</Text>
            {s.orders.length ? (
              s.orders.map(o => (
                <XhCard
                  key={o.orderNo}
                  testID={`order-${o.orderNo}`}
                  style={styles.cardGap}
                >
                  <Text
                    style={b.type.body}
                  >{`${o.dealName} × ${o.quantity}`}</Text>
                  <Text style={b.type.hint}>
                    {`实付 ${copy.yuan(o.paidCents)} · ${orderStatus(
                      o.status,
                    )} · 订单号 ${o.orderNo}`}
                  </Text>
                </XhCard>
              ))
            ) : (
              <Text style={b.type.hint}>
                还没记订单。付完款后让晃儿把订单记到路线上。
              </Text>
            )}
            <Text style={[b.type.body, styles.semibold]}>成员转账</Text>
            {s.settlements.length ? (
              s.settlements.map(m => (
                <XhCard key={m.accountId} testID={`settlement-${m.accountId}`}>
                  <View style={styles.memberRow}>
                    <View style={styles.fill}>
                      <Text style={[b.type.body, styles.semibold]}>
                        {m.displayName.trim() ? m.displayName : '晃友'}
                      </Text>
                      <Text style={b.type.hint}>
                        {`${copy.yuan(m.amountCents)} · ${
                          copy.transferStatus(m.status) ?? m.status
                        }`}
                      </Text>
                    </View>
                    {canConfirm && m.status !== 'CONFIRMED' ? (
                      <XhButton
                        testID={`settlement-confirm-${m.accountId}`}
                        label="已收到"
                        small
                        busy={busy === m.accountId}
                        disabled={busy != null && busy !== m.accountId}
                        onPress={() =>
                          run(
                            m.accountId,
                            () => bizApi.confirmTransfer(id, m.accountId),
                            `已确认收到「${m.displayName}」的转账`,
                          )
                        }
                      />
                    ) : null}
                  </View>
                </XhCard>
              ))
            ) : (
              <Text style={b.type.hint}>
                满员成团后，这里会列出每个人的转账。
              </Text>
            )}
            <XhDialog
              open={editing}
              onClose={() => setEditing(false)}
              title="每人金额（元）"
              message="默认是已付合计 ÷ 满员人数。改了以后不再自动算。"
              input={{
                placeholder: '比如 45 或 45.5',
                maxLength: 9,
                initial:
                  s.pricePerPersonCents != null
                    ? String(s.pricePerPersonCents / 100)
                    : '',
              }}
              confirmLabel="保存"
              cancelLabel="取消"
              testID="price-dialog"
              onConfirm={text => {
                setEditing(false);
                const cents = centsOf(text);
                if (cents == null) {
                  toast('金额要填数字，最多两位小数');
                  return;
                }
                run(
                  'price',
                  () => bizApi.setRoutePrice(id, cents),
                  '每人金额已更新',
                );
              }}
            />
          </ScrollView>
        )}
      </LoadableView>
    </View>
  );
}

/** 「45」「45.5」「45.50」→ 分;不合法为 null。 */
export function centsOf(text: string): number | null {
  const t = text.trim();
  if (!/^\d{1,6}(\.\d{1,2})?$/.test(t)) {
    return null;
  }
  return Math.round(Number(t) * 100);
}

function orderStatus(s: string): string {
  switch (s) {
    case 'REFUNDING':
      return '退款中';
    case 'REFUNDED':
      return '已退款';
    case 'REFUND_FAILED':
      return '退款失败';
    default:
      return '已付';
  }
}

/** 列表空态:设计库的原稿插画(晃友)+ 本页自己的文案(设计库 EmptyState 文案写死,不合这里)。 */
function ListEmpty({ text }: { text: string }) {
  const b = useBiz();
  return (
    <View style={styles.empty} accessible accessibilityLabel={text}>
      <Asset name="empty-buddy" width={240} height={144} />
      <Text style={[b.type.body, styles.semibold, { color: b.c.text.muted }]}>
        {text}
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1 },
  person: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  empty: { alignItems: 'center', gap: 8, paddingTop: 40, paddingBottom: 16 },
  fill: { flex: 1 },
  topLink: { padding: 12 },
  list: { padding: 16, gap: 10 },
  cardGap: { gap: 6 },
  semibold: { fontWeight: '600' },
  memberRow: { flexDirection: 'row', alignItems: 'center' },
  // 报名管理(数值取令牌 scene.routeApplicationsParity,即小程序 375 宽的原值)
  appList: { paddingHorizontal: 12, paddingTop: 12 },
  appHeader: { paddingHorizontal: 12, paddingTop: 12, paddingBottom: 8 },
  inline4: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  summary: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    minHeight: 92,
    padding: 16,
    borderRadius: 16,
    borderWidth: 0.5,
  },
  summaryTitle: {
    flexDirection: 'row',
    alignItems: 'baseline',
    gap: 4,
    marginTop: 4,
  },
  summaryNumber: { fontSize: 28, lineHeight: 31.36, fontWeight: '600' },
  summaryUnit: { fontSize: 14, lineHeight: 18.9, fontWeight: '600' },
  summaryDesc: { maxWidth: 215, marginTop: 4 },
  summaryBadge: {
    minWidth: 56,
    minHeight: 56,
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
    paddingVertical: 8,
    paddingHorizontal: 4,
    borderRadius: 12,
    borderWidth: 1,
  },
  badgeText: { fontSize: 12, lineHeight: 14.4, fontWeight: '600' },
  filter: {
    flexDirection: 'row',
    gap: 4,
    marginTop: 8,
    padding: 4,
    borderRadius: 999,
    borderWidth: 0.5,
  },
  filterItem: {
    flex: 1,
    minHeight: 44,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
    borderRadius: 999,
  },
  filterCount: {
    minWidth: 17,
    height: 17,
    paddingHorizontal: 4,
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: 999,
  },
  filterCountText: { fontSize: 12, lineHeight: 15, fontWeight: '600' },
  filteredEmpty: {
    minHeight: 160,
    alignItems: 'center',
    justifyContent: 'center',
    gap: 8,
  },
  pillAction: {
    minHeight: 44,
    paddingHorizontal: 12,
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: 999,
    borderWidth: 1,
  },
  cards: { gap: 8, marginTop: 8 },
  card: { padding: 16, borderRadius: 16, borderWidth: 0.5 },
  cardHead: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    justifyContent: 'space-between',
    gap: 8,
  },
  applicantLabel: { lineHeight: 15.6, marginBottom: 4 },
  name: { fontSize: 16, lineHeight: 20.8, fontWeight: '600' },
  submitted: { marginTop: 4 },
  status: {
    height: 28,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    paddingHorizontal: 8,
    borderRadius: 999,
    borderWidth: 0.5,
  },
  message: {
    marginTop: 12,
    paddingVertical: 8,
    paddingHorizontal: 12,
    borderRadius: 12,
    gap: 4,
  },
  messageText: { fontSize: 12, lineHeight: 19.8 },
  footer: {
    minHeight: 52,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'flex-end',
    gap: 8,
    marginTop: 8,
    paddingTop: 8,
    borderTopWidth: 0.5,
  },
  review: {
    minWidth: 88,
    height: 44,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
    paddingHorizontal: 8,
    borderRadius: 999,
    borderWidth: 0.5,
  },
  dim: { opacity: 0.5 },
  tracking: { letterSpacing: 1 },
  listEnd: { textAlign: 'center', paddingVertical: 20 },
});
