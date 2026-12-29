import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import {
  Animated,
  PanResponder,
  Pressable,
  ScrollView,
  Share,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { alpha, useBiz } from '../../theme';
import { useSession } from '../../bridge/hooks';
import { trackedPress } from '../../bridge/host';
import {
  bizApi,
  errorText,
  newIdempotencyKey,
  ready,
  useLoadable,
} from '../../api';
import type {
  ReportReason,
  RouteInfo,
  RouteNodeItem,
  UserInfo,
} from '../../api';
import { isDraftRoute } from '../../api';
import { bizPage, nav } from '../../nav';
import * as copy from '../../biz/copy';
import { routeShareText } from '../../biz/shareLink';
import {
  Gradient,
  LoadableView,
  XhActionSheet,
  XhDialog,
  XhTopBar,
  toast,
} from '../../ui';
import type { SheetAction } from '../../ui';
import { useFavorite } from '../details/favorite';
import { MapBackdrop, useRouteMap } from './map';
import { ReportDialog } from './ReportDialog';
import { StopSheet } from './StopSheet';
import {
  ActionButton,
  Description,
  InfoCard,
  MeetingNote,
  Notice,
  Overview,
  PlanningCard,
  PriceCard,
  Requirements,
  RoundAction,
  SectionTitle,
  SplitCard,
  StopRow,
} from './sections';
import { routePriceLabel } from '../discover/miniModels';
import {
  ROUTE_ACTION_LABEL,
  applyLabel,
  durationFromNodes,
  itineraryFacts,
  can,
  canCancel,
  canMessageOwner,
  canDelete,
  canReport,
  canSeeMembers,
  isOwnDraft,
  notice,
  pointCount,
  isSplit,
  primaryAction,
  requirementItems,
  showMeetingNote,
  splitLines,
  stopPage,
  stopPayNote,
} from './rules';

type Dialog =
  | 'apply'
  | 'withdraw'
  | 'delete'
  | 'leave'
  | 'cancel'
  | 'report'
  | 'more'
  | 'leaveWarning'
  | 'meetingNote'
  | 'claim'
  | null;

/**
 * 路线详情,照 Compose `RouteDetailScreen` + `RouteDetailState`:提示条、概览卡、路线地图卡、发起人卡、路线介绍、
 * 行程时间线、参与要求、底部操作栏;顶栏收藏心(草稿没有)和「更多」(成员、取消招募、举报)。
 * 报名、撤回按后端给的 `viewer.actions` 显示,做完重取一次详情;本人草稿是「发布路线」(进发布页)和删除,删掉后退回去。
 * 登记名 XhRouteDetail,props `{ id }`。
 */
/** 面板不透明度:浅色白底 90%;深色用不透明的页面底,不让深色地图透上来把面板压成纯黑(设计稿深色态是中深灰)。 */
const PANEL_ALPHA = 0.9;
const PANEL_ALPHA_DARK = 1;

export function RouteDetailPage({ id }: { id: string }) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const me = useSession().accountId;
  const { value, reload, set } = useLoadable(() => bizApi.route(id), [id], {
    key: `route:${id}`,
  });
  const fav = useFavorite('ROUTE', id);
  const map = useRouteMap(id);
  const [hostUser, setHostUser] = useState<UserInfo | null>(null);
  const [busy, setBusy] = useState(false);
  const busyRef = useRef(false);
  const [dialog, setDialog] = useState<Dialog>(null);
  // 点开的站点(店铺、自定义地点在当前页弹站点详情卡)
  const [stop, setStop] = useState<RouteNodeItem | null>(null);
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);

  const info = value.kind === 'ready' ? value.value : null;
  const ownerId = info?.route.ownerId ?? null;
  // 代买路线:成员看自己那一行转账状态(GET /:id/split,成员只拿到自己那行);各自付、没登录不取
  const splitRoute = info != null && isSplit(info.route) && info.viewer != null;
  const formed = info?.route.splitStatus ?? null;
  const [myTransfer, setMyTransfer] = useState<string | null>(null);
  useEffect(() => {
    if (!splitRoute || me == null) {
      setMyTransfer(null);
      return;
    }
    bizApi.routeSplit(id).then(
      s => {
        if (alive.current) {
          setMyTransfer(
            s.settlements.find(x => x.accountId === me)?.status ?? null,
          );
        }
      },
      // 退出后不再是成员,后端不给看:清掉,别留着退出前的「发起人已收到」
      () => alive.current && setMyTransfer(null),
    );
  }, [splitRoute, formed, me, id, info?.viewer?.actions.length]);
  useEffect(() => {
    if (ownerId == null || hostUser?.accountId === ownerId) {
      return;
    }
    bizApi.user(ownerId).then(
      u => alive.current && setHostUser(u),
      () => {},
    );
  }, [ownerId, hostUser?.accountId]);

  /** 跑一件事:在途时不重复;成功提示并重取详情,失败提示原因。 */
  const act = useCallback(
    (run: () => Promise<unknown>, done: string, after?: () => void) => {
      if (busyRef.current) {
        return;
      }
      busyRef.current = true;
      setBusy(true);
      run()
        .then(
          async () => {
            toast(done);
            if (after) {
              after();
              return;
            }
            try {
              const fresh = await bizApi.route(id);
              if (alive.current) {
                set(ready(fresh));
              }
            } catch {
              // 重取失败就留着旧的,和 Compose 一样
            }
          },
          e => toast(errorText(e)),
        )
        .finally(() => {
          busyRef.current = false;
          if (alive.current) {
            setBusy(false);
          }
        });
    },
    [id, set],
  );

  const close = () => setDialog(null);
  const more: SheetAction[] = info
    ? [
        canSeeMembers(info)
          ? { label: '成员', onPress: () => nav.open(bizPage.routeMembers(id)) }
          : null,
        canMessageOwner(info)
          ? {
              label: '私信发起人',
              onPress: () => nav.open(bizPage.directWith(info.route.ownerId!)),
            }
          : null,
        canCancel(info)
          ? {
              label: '取消招募',
              danger: true,
              onPress: () => setDialog('cancel'),
            }
          : null,
        canReport(info, me)
          ? { label: '举报', onPress: () => setDialog('report') }
          : null,
      ].filter((x): x is SheetAction => x != null)
    : [];

  return (
    <View
      testID="route-detail"
      style={[styles.page, { backgroundColor: b.c.background.page }]}
    >
      <View style={styles.fill}>
        <LoadableView value={value} onRetry={reload}>
          {d => (
            <Body
              info={d}
              me={me}
              hostUser={
                hostUser?.accountId === d.route.ownerId ? hostUser : null
              }
              busy={busy}
              bottomInset={insets.bottom}
              topInset={insets.top}
              map={map}
              myTransfer={myTransfer}
              fav={isDraftRoute(d.route) ? null : fav.state}
              onFavorite={() => fav.toggle(d.route.title, d.route.coverUrl)}
              onShare={shareAction(d)}
              onCopy={
                can(d, 'copy')
                  ? () =>
                      act(
                        () => bizApi.copyRoute(id, newIdempotencyKey()),
                        '已复制到我的草稿',
                        () => {},
                      )
                  : null
              }
              onDialog={setDialog}
              onStop={n => {
                // 同小程序 showNode:景点、酒店进详情页;店铺、自定义地点在当前页弹站点详情卡
                const page = stopPage(n);
                if (page) {
                  nav.open(page);
                } else {
                  setStop(n);
                }
              }}
            />
          )}
        </LoadableView>
      </View>
      {/* 顶栏压在地图上:透明底,左返回、标题居中、右「更多」 */}
      <View style={styles.topBar} pointerEvents="box-none">
        {/* 设计稿顶上一条 88 高的米色渐变(48%),压住地图让返回键和标题看得清 */}
        <Gradient
          stops={[
            [0, alpha(b.c.background.page, 0.48)],
            [0.63, alpha(b.c.background.page, 0.48)],
            [1, alpha(b.c.background.page, 0)],
          ]}
        />
        <XhTopBar
          title="路线详情"
          background="transparent"
          backAppearance="map"
          right={
            more.length ? (
              <Pressable
                testID="route-more"
                accessibilityRole="button"
                accessibilityLabel="更多操作"
                onPress={trackedPress('action.rn.route_more', () =>
                  setDialog('more'),
                )}
                style={[
                  styles.more,
                  { backgroundColor: alpha(b.c.surface.default, 0.9) },
                ]}
              >
                <Text style={[b.type.body, { color: b.c.text.secondary }]}>
                  更多
                </Text>
              </Pressable>
            ) : null
          }
        />
      </View>

      <StopSheet node={stop} onClose={() => setStop(null)} />
      <XhActionSheet open={dialog === 'more'} onClose={close} actions={more} />
      <XhDialog
        open={dialog === 'apply'}
        onClose={close}
        title="报名参加"
        input={{
          placeholder: '给发起人留句话（可不填）',
          maxLength: 200,
          multiline: true,
        }}
        confirmLabel="提交报名"
        cancelLabel="取消"
        testID="apply-dialog"
        onConfirm={msg => {
          close();
          const key = newIdempotencyKey();
          act(() => bizApi.applyRoute(id, msg || null, key), '报名已提交');
        }}
      />
      <XhDialog
        open={dialog === 'withdraw'}
        onClose={close}
        title="撤回报名？"
        message="撤回后名额会让给别人，之后还可以重新报名。"
        confirmLabel="撤回"
        cancelLabel="再想想"
        danger
        testID="withdraw-dialog"
        onConfirm={() => {
          close();
          const app = info?.viewer?.applicationId;
          if (app) {
            act(() => bizApi.withdrawApplication(app), '已撤回报名');
          }
        }}
      />
      <XhDialog
        open={dialog === 'delete'}
        onClose={close}
        title="删除这份草稿？"
        message="删除后找不回来，需要时可以再让晃儿规划一条。"
        confirmLabel="删除"
        cancelLabel="取消"
        danger
        testID="delete-dialog"
        onConfirm={() => {
          close();
          act(
            () => bizApi.deleteRoute(id),
            '草稿已删除',
            () => nav.back(),
          );
        }}
      />
      <XhDialog
        open={dialog === 'leave'}
        onClose={close}
        title="退出这条路线？"
        message="退出后名额会让给别人，想再参加需要重新报名。"
        confirmLabel="退出"
        cancelLabel="再想想"
        danger
        testID="leave-dialog"
        onConfirm={() => {
          close();
          act(() => bizApi.leaveRoute(id), '已退出这条路线');
        }}
      />
      <XhDialog
        open={dialog === 'leaveWarning'}
        onClose={close}
        title="退出前先说一声"
        message={info?.viewer?.leaveWarning ?? ''}
        confirmLabel="仍要退出"
        cancelLabel="再想想"
        danger
        testID="leave-warning-dialog"
        onConfirm={() => setDialog('leave')}
      />
      <XhDialog
        open={dialog === 'meetingNote'}
        onClose={close}
        title="集合说明"
        message="写给成员看：带什么、怎么找到大家。只有你和成员能看到。"
        input={{
          placeholder: '比如：地铁 2 号线江汉路站 C 口见，穿橙色外套',
          maxLength: 500,
          multiline: true,
          initial: info?.route.meetingNote ?? '',
        }}
        confirmLabel="保存"
        cancelLabel="取消"
        testID="meeting-note-dialog"
        onConfirm={note => {
          close();
          act(() => bizApi.setMeetingNote(id, note), '集合说明已保存');
        }}
      />
      <XhDialog
        open={dialog === 'claim'}
        onClose={close}
        title="确认已经转账？"
        message={`确认你已把${
          copy.yuan(info?.route.pricePerPersonCents) ?? '应付的钱'
        }转给发起人。钱不经过闲晃，发起人收到后会点「已收到」。`}
        confirmLabel="我已转账"
        cancelLabel="还没有"
        testID="claim-dialog"
        onConfirm={() => {
          close();
          act(() => bizApi.claimTransfer(id), '已告诉发起人你转账了');
        }}
      />
      <XhDialog
        open={dialog === 'cancel'}
        onClose={close}
        title="取消招募？"
        message="取消后路线不再招募，已加入的成员和待审核的报名都会收到通知，不能恢复。"
        input={{
          placeholder: '取消原因（可不填，成员和报名人会看到）',
          maxLength: 200,
          multiline: true,
        }}
        confirmLabel="取消招募"
        cancelLabel="再想想"
        danger
        testID="cancel-dialog"
        onConfirm={reason => {
          close();
          act(() => bizApi.cancelRoute(id, reason || null), '已取消招募');
        }}
      />
      <ReportDialog
        open={dialog === 'report'}
        onClose={close}
        onReport={(reason: ReportReason, desc: string) => {
          close();
          act(
            () => bizApi.report('ROUTE', id, reason, desc.trim() || null),
            '举报已提交，我们会尽快处理',
            () => {},
          );
        }}
      />
    </View>
  );
}

/**
 * 内容面板上下拖,照小程序路线详情的 sheet(settleSheet / resolveSheetExpanded):
 * 默认收起(设计稿「路线详情｜地图展开态」:地图铺满,面板只露标题、发布时间、出发时间 / 人均费用和发起人);
 * 往上拖或点把手展开到地图下面;展开后内容在面板里滚,按住把手和标题那一条往下拖(或点把手)收回去。
 */
function useSheet({
  pageH,
  expandedTop,
  peek,
  collapsible,
}: {
  pageH: number;
  expandedTop: number;
  peek: number;
  /** 没有地图的路线不收起(收起也只露出空白) */
  collapsible: boolean;
}) {
  // 收起时面板往下挪多少:面板顶落在 pageH - peek,但不能比展开态还高
  const maxOffset = collapsible ? Math.max(0, pageH - peek - expandedTop) : 0;
  const measured = !collapsible || (pageH > 0 && peek > 0);
  const [expandedState, setExpanded] = useState(false);
  // 收起也挪不动(没地图、还没量好、内容本来就短)时就当展开:底栏照常显示
  const expanded = expandedState || maxOffset <= 0;
  const translateY = useRef(new Animated.Value(0)).current;
  const offset = useRef(0);
  const scrollRef = useRef<ScrollView>(null);
  const state = useRef({ expanded, maxOffset });
  state.current = { expanded, maxOffset };

  const settle = useCallback(
    (open: boolean) => {
      const to = open ? 0 : state.current.maxOffset;
      offset.current = to;
      setExpanded(open);
      if (!open) {
        scrollRef.current?.scrollTo({ y: 0, animated: false });
      }
      Animated.spring(translateY, {
        toValue: to,
        useNativeDriver: true,
        bounciness: 0,
        speed: 18,
      }).start();
    },
    [translateY],
  );

  // 布局量好后(或高度变了)停在当前状态的位置
  useEffect(() => {
    if (!measured) {
      return;
    }
    const to = state.current.expanded ? 0 : maxOffset;
    offset.current = to;
    translateY.setValue(to);
  }, [measured, maxOffset, translateY]);

  const pan = useCallback(
    (wants: () => boolean) =>
      PanResponder.create({
        onMoveShouldSetPanResponderCapture: (_, g) =>
          state.current.maxOffset > 0 &&
          Math.abs(g.dy) >= 8 &&
          Math.abs(g.dy) > Math.abs(g.dx) &&
          wants(),
        onPanResponderMove: (_, g) => {
          const v = Math.min(
            state.current.maxOffset,
            Math.max(0, offset.current + g.dy),
          );
          translateY.setValue(v);
        },
        onPanResponderRelease: (_, g) => {
          if (g.dy < -SNAP_DISTANCE || g.vy < -SNAP_VELOCITY) {
            settle(true);
          } else if (g.dy > SNAP_DISTANCE || g.vy > SNAP_VELOCITY) {
            settle(false);
          } else {
            settle(state.current.expanded);
          }
        },
        onPanResponderTerminationRequest: () => false,
        onPanResponderTerminate: () => settle(state.current.expanded),
      }).panHandlers,
    [settle, translateY],
  );
  // 收起时整块面板都能拖;展开后内容在面板里滚,只有顶上把手和标题那一条能拖(安卓原生滚动和拖面板抢手势)
  const panelHandlers = useMemo(
    () => pan(() => !state.current.expanded),
    [pan],
  );
  const headerHandlers = useMemo(
    () => pan(() => state.current.expanded),
    [pan],
  );

  return {
    expanded,
    ready: measured,
    translateY,
    collapsedTop: expandedTop + maxOffset,
    panelHandlers,
    headerHandlers,
    scrollRef,
    toggle: () => {
      if (state.current.maxOffset > 0) {
        settle(!state.current.expanded);
      }
    },
  };
}

/** 分享按钮:分享的一段话见 biz/shareLink.ts(标题、出发时间、几站、链接);草稿不分享,不显示按钮。 */
function shareAction(info: RouteInfo): (() => void) | null {
  const message = routeShareText(info);
  if (!message) return null;
  return () => {
    Share.share({ title: info.route.title, message }).catch(() => {});
  };
}

function Body({
  info,
  me,
  hostUser,
  busy,
  bottomInset,
  topInset,
  map,
  myTransfer,
  fav,
  onFavorite,
  onShare,
  onCopy,
  onDialog,
  onStop,
}: {
  myTransfer: string | null;
  info: RouteInfo;
  me: string | null;
  hostUser: UserInfo | null;
  busy: boolean;
  bottomInset: number;
  topInset: number;
  map: ReturnType<typeof useRouteMap>;
  fav: { on: boolean; busy: boolean } | null;
  onFavorite: () => void;
  onShare: (() => void) | null;
  onCopy: (() => void) | null;
  onDialog: (d: Dialog) => void;
  onStop: (n: RouteNodeItem) => void;
}) {
  const b = useBiz();
  const r = info.route;
  const draft = isOwnDraft(info, me);
  const tip = notice(info, draft);
  const reqs = requirementItems(r, draft);
  const action = primaryAction(info, me);
  const id = r.id;
  // 地图上的点位按 sortOrder 对回行程节点
  const openPoint = (i: number) => {
    const p = map.points?.[i];
    const n = r.nodes.find(x => x.sortOrder === p?.sortOrder);
    if (n) {
      onStop(n);
    }
  };
  const priceText = routePriceLabel(r.displayPrice);
  const hasMap = pointCount(r) > 0;
  const [pageH, setPageH] = useState(0);
  const [headerH, setHeaderH] = useState(0);
  const [peekBody, setPeekBody] = useState(0);
  const [barH, setBarH] = useState(0);
  const mapH = hasMap ? MAP_HEIGHT + topInset : TOP_BAR + topInset + 8;
  const facts = itineraryFacts(
    info.summary?.distanceKm ?? r.distanceKm,
    info.summary?.durationMin ?? durationFromNodes(r),
  );
  const showBar = (action != null && action !== 'SignIn') || onCopy != null;
  const hasReqs = !!(reqs.length || r.requirements?.trim());
  const sheet = useSheet({
    pageH,
    expandedTop: mapH - PANEL_OVERLAP,
    peek: headerH + peekBody + PEEK_GAP + bottomInset,
    collapsible: hasMap,
  });
  // 地图露出的那段:展开时是面板上面那截,收起时一直到面板顶;取景框住所有站点
  const windowH = sheet.expanded ? mapH : sheet.collapsedTop + PANEL_OVERLAP;
  const showActions = showBar && sheet.expanded;
  return (
    <View
      testID="route-detail-body"
      style={styles.fill}
      onLayout={e => setPageH(e.nativeEvent.layout.height)}
    >
      {hasMap ? (
        // 同小程序:整页铺能拖、能缩放的地图,点站点直接看站点详情,不另开全屏地图页
        <MapBackdrop
          map={map}
          onStop={openPoint}
          height={pageH}
          window={windowH}
          topInset={topInset}
          style={styles.mapFixed}
        />
      ) : null}
      <Animated.View
        testID="route-panel"
        {...sheet.panelHandlers}
        style={[
          styles.panel,
          sheet.ready ? null : styles.hidden,
          {
            top: mapH - PANEL_OVERLAP,
            height: Math.max(0, pageH - (mapH - PANEL_OVERLAP)),
            transform: [{ translateY: sheet.translateY }],
            // 白色半透明面板(设计稿 58%,真机上字压地图太花,调到 90%) + 白描边 + 淡蓝投影;深色下用页面底色,透明度高一点保证字看得清
            backgroundColor: b.isDark
              ? alpha(b.c.background.page, PANEL_ALPHA_DARK)
              : alpha(b.c.surface.default, PANEL_ALPHA),
            borderColor: alpha(b.c.surface.default, b.isDark ? 0.18 : 1),
          },
          b.isDark ? null : styles.panelShadow,
        ]}
      >
        <View
          testID="route-sheet-header"
          {...sheet.headerHandlers}
          style={styles.panelHeader}
          onLayout={e => setHeaderH(e.nativeEvent.layout.height)}
        >
          <Pressable
            testID="route-sheet-handle"
            accessibilityRole="button"
            accessibilityLabel={
              sheet.expanded ? '收起路线详情' : '展开路线详情'
            }
            accessibilityState={{ expanded: sheet.expanded }}
            onPress={trackedPress('action.rn.route_toggle_panel', sheet.toggle)}
            hitSlop={8}
            style={styles.handle}
          >
            <View
              style={[styles.grabber, { backgroundColor: b.c.border.subtle }]}
            />
          </Pressable>
          <Overview
            info={info}
            actions={
              <>
                {onShare ? (
                  <RoundAction
                    testID="route-share"
                    icon="shareNodes"
                    label="分享"
                    color={b.c.text.primary}
                    onPress={trackedPress('action.rn.route_share', onShare)}
                  />
                ) : null}
                {fav ? (
                  <RoundAction
                    testID="detail-favorite"
                    icon="heart"
                    label={fav.on ? '取消收藏' : '收藏'}
                    color={b.c.brand.primary}
                    fill={fav.on ? b.c.brand.primary : undefined}
                    disabled={fav.busy}
                    onPress={trackedPress(
                      'action.rn.route_favorite',
                      onFavorite,
                    )}
                  />
                ) : null}
              </>
            }
          />
        </View>
        <ScrollView
          testID="route-detail-scroll"
          ref={sheet.scrollRef}
          scrollEnabled={sheet.expanded}
          showsVerticalScrollIndicator={sheet.expanded}
          style={styles.fill}
          contentContainerStyle={[
            styles.content,
            showActions ? { paddingBottom: barH } : null,
          ]}
        >
          <View
            style={[
              styles.panelBody,
              hasReqs ? styles.panelUnderSheet : styles.grow,
            ]}
          >
            <View
              testID="route-sheet-peek"
              onLayout={e => {
                const l = e.nativeEvent.layout;
                setPeekBody(l.y + l.height);
              }}
            >
              <InfoCard
                route={r}
                price={priceText}
                user={hostUser}
                onOpenUser={() =>
                  hostUser && nav.open(bizPage.user(hostUser.accountId))
                }
              />
            </View>
            {priceText ? (
              <PriceCard
                label="费用说明"
                note={
                  isSplit(r)
                    ? '发起人代买，大家 AA，报名后转给发起人'
                    : '大家各自付，以实际消费为准'
                }
              />
            ) : null}
            {r.description?.trim() ? (
              <Description text={r.description} />
            ) : null}
            {showMeetingNote(info) ? (
              <MeetingNote
                text={r.meetingNote}
                onEdit={
                  can(info, 'edit_meeting_note')
                    ? () => onDialog('meetingNote')
                    : undefined
                }
              />
            ) : null}
            {isSplit(r) ? (
              <SplitCard
                lines={splitLines(r)}
                myTransfer={copy.transferStatus(myTransfer)}
                busy={busy}
                onClaim={
                  can(info, 'claim_transfer')
                    ? () => onDialog('claim')
                    : undefined
                }
              />
            ) : null}
            {r.nodes.length ? (
              <View testID="route-itinerary" style={styles.itinerary}>
                <View style={styles.itineraryHead}>
                  <SectionTitle
                    text="行程安排"
                    extra={`${r.nodes.length} 个路线节点`}
                  />
                  {facts ? (
                    <Text
                      numberOfLines={1}
                      style={[styles.facts, { color: b.c.text.secondary }]}
                    >
                      {facts}
                    </Text>
                  ) : null}
                </View>
                {r.nodes.map((n, i) => {
                  return (
                    <StopRow
                      key={`${i}-${n.title}`}
                      index={i + 1}
                      total={r.nodes.length}
                      node={n}
                      leg={
                        i === 0
                          ? null
                          : copy.leg(n.transportMode, n.transportMin)
                      }
                      payNote={stopPayNote(r, n)}
                      onPress={trackedPress('action.rn.route_open_stop', () =>
                        onStop(n),
                      )}
                      // 不跳美团:回对话替用户说一句,由晃儿按路线去下单(同「发布」)
                      onDeal={() =>
                        nav.sendToHuanger(
                          copy.routeDealOrderRequest(
                            r.title,
                            id,
                            i + 1,
                            n.title,
                            n.deal?.title ?? '',
                          ),
                        )
                      }
                    />
                  );
                })}
              </View>
            ) : null}
            {info.planning && !hasReqs ? (
              <PlanningCard planning={info.planning} />
            ) : null}
          </View>
          {hasReqs ? (
            // 同行要求:实底圆角卡,往上压进面板一个圆角的高度,圆角外露出的是面板而不是地图,不留缝;下面铺到底栏
            <View
              testID="route-requirements-sheet"
              style={[
                styles.sheet,
                styles.grow,
                {
                  // 同行要求是实底卡,不透明
                  backgroundColor: b.c.surface.default,
                  paddingBottom: (showActions ? 0 : bottomInset) + SHEET_PAD,
                },
              ]}
            >
              <Requirements items={reqs} other={r.requirements} />
              {info.planning ? (
                <View style={styles.planning}>
                  <PlanningCard planning={info.planning} />
                </View>
              ) : null}
            </View>
          ) : null}
        </ScrollView>
      </Animated.View>
      {showActions ? (
        <View
          testID="route-actions"
          onLayout={e => setBarH(e.nativeEvent.layout.height)}
          style={[
            styles.bar,
            {
              backgroundColor: b.c.surface.default,
              borderTopColor: b.c.border.subtle,
              paddingBottom: 10 + bottomInset,
            },
          ]}
        >
          {tip ? <Notice text={tip} /> : null}
          <View style={styles.barRow}>
            {canMessageOwner(info) ? (
              <ActionButton
                testID="route-message-owner"
                label="私信发起人"
                kind="outline"
                flex={1}
                onPress={trackedPress('action.rn.route_message_owner', () =>
                  nav.open(bizPage.directWith(r.ownerId!)),
                )}
              />
            ) : onCopy && !draft ? (
              <ActionButton
                testID="route-copy"
                label="复制行程"
                kind="outline"
                flex={1}
                busy={busy}
                onPress={trackedPress('action.rn.route_copy', onCopy)}
              />
            ) : null}
            {draft && canDelete(info, me) ? (
              <ActionButton
                testID="route-delete"
                label="删除"
                kind="danger"
                flex={1}
                busy={busy}
                onPress={trackedPress('action.rn.route_open_delete', () =>
                  onDialog('delete'),
                )}
              />
            ) : null}
            {action != null && action !== 'SignIn' ? (
              <ActionButton
                testID="route-primary"
                label={
                  action === 'Apply'
                    ? applyLabel(r)
                    : ROUTE_ACTION_LABEL[action]
                }
                kind={
                  action === 'Withdraw' || action === 'Leave'
                    ? 'quiet'
                    : 'primary'
                }
                flex={1}
                busy={busy && action !== 'Publish' && action !== 'Manage'}
                onPress={trackedPress(
                  (
                    {
                      Apply: 'action.rn.route_apply',
                      Withdraw: 'action.rn.route_withdraw',
                      Publish: 'action.rn.route_publish',
                      Manage: 'action.rn.route_manage',
                      Leave: 'action.rn.route_leave',
                    } as const
                  )[action],
                  () => {
                    switch (action) {
                      case 'Apply':
                        return onDialog('apply');
                      case 'Withdraw':
                        return onDialog('withdraw');
                      case 'Publish':
                        // 不进发布页:回对话替用户说一句,由晃儿发布(同对话路线卡的发布按钮)
                        return nav.sendToHuanger(
                          copy.routePublishRequest(r.title, id),
                        );
                      case 'Manage':
                        return nav.open(bizPage.routeApplications(id));
                      case 'Leave':
                        return onDialog(
                          info.viewer?.leaveWarning ? 'leaveWarning' : 'leave',
                        );
                    }
                  },
                )}
              />
            ) : null}
          </View>
        </View>
      ) : null}
    </View>
  );
}

/** 地图铺底的高度(不含状态栏)和面板压上地图的部分,照设计稿 375 宽:地图露出约 270,面板圆角压上 24。 */
const MAP_HEIGHT = 250;
const PANEL_OVERLAP = 24;
const TOP_BAR = 48;
const SHEET_PAD = 16;
/** 收起态面板在发起人卡下面多露的一点,和屏幕底留白(设计稿卡片离底约 20)。 */
const PEEK_GAP = 20;
/** 拖过这么多(dp)或甩得够快就切换展开 / 收起,同小程序 resolveSheetExpanded。 */
const SNAP_DISTANCE = 64;
const SNAP_VELOCITY = 0.5;
const SHEET_RADIUS = 24;

const styles = StyleSheet.create({
  page: { flex: 1 },
  fill: { flex: 1 },
  topBar: {
    position: 'absolute',
    left: 0,
    right: 0,
    top: 0,
  },
  more: {
    paddingHorizontal: 12,
    height: 32,
    borderRadius: 16,
    marginRight: 8,
    justifyContent: 'center',
  },
  // 内容不够一屏时也撑满,最后一块(同行要求或面板)用 grow 铺到底栏,下面不露地图
  content: { flexGrow: 1 },
  grow: { flexGrow: 1 },
  hidden: { opacity: 0 },
  mapFixed: { position: 'absolute', left: 0, right: 0, top: 0 },
  panel: {
    position: 'absolute',
    left: 0,
    right: 0,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    borderWidth: 0.8,
    borderBottomWidth: 0,
    overflow: 'hidden',
  },
  panelHeader: { paddingHorizontal: 16, paddingTop: 8, paddingBottom: 14 },
  panelBody: { paddingHorizontal: 16, paddingBottom: 8, gap: 14 },
  panelUnderSheet: { paddingBottom: 8 + SHEET_RADIUS },
  handle: { alignSelf: 'stretch', alignItems: 'center', paddingVertical: 4 },
  panelShadow: { boxShadow: '0 6px 16px rgba(166,199,237,0.18)' },
  grabber: {
    width: 36,
    height: 4,
    borderRadius: 2,
    marginBottom: 6,
  },
  itinerary: { gap: 10 },
  itineraryHead: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    justifyContent: 'space-between',
    gap: 8,
    marginBottom: 4,
  },
  facts: { flexShrink: 1, fontSize: 12, lineHeight: 18, paddingBottom: 6 },
  sheet: {
    borderTopLeftRadius: SHEET_RADIUS,
    borderTopRightRadius: SHEET_RADIUS,
    marginTop: -SHEET_RADIUS,
    paddingHorizontal: 16,
    paddingTop: 18,
  },
  planning: { paddingTop: 12 },
  bar: {
    position: 'absolute',
    left: 0,
    right: 0,
    bottom: 0,
    // 设计稿两个按钮离屏幕两边各 16
    paddingHorizontal: 16,
    paddingTop: 10,
    borderTopWidth: StyleSheet.hairlineWidth,
  },
  barRow: { flexDirection: 'row', gap: 12 },
});
