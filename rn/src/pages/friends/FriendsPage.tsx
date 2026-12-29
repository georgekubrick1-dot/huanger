import React, {
  useCallback,
  useEffect,
  useMemo,
  useState,
  useSyncExternalStore,
} from 'react';
import {
  AppState,
  FlatList,
  Image,
  Pressable,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { bizApi, errorText, initialError, usePagerState } from '../../api';
import type { ConversationItem, InboxEntry, PageState, Pager } from '../../api';
import { conversationsPager } from './conversationsStore';
import { host } from '../../bridge/host';
import type { DeliveredReminder } from '../../bridge/host';
import { nav, bizPage } from '../../nav';
import { Avatar, Spinner, XhIcon, XhRefreshControl, XhTopBar } from '../../ui';
import type { XhIconName } from '../../ui';
import { messageTime, useMini } from '../../ui/miniapp';
import type { Mini } from '../../ui/miniapp';
import { isoOf, mergeReminders } from './reminders';
import { reminderFocus } from '../../nav/focus';
import { TabBackdrop, tabPageColor } from '../../ui/TabBackdrop';
import type { ReminderRow } from './reminders';
import {
  cachedReminders,
  inboxPager,
  markReadLocally,
  reloadReminders,
  subscribeReminders,
} from './noticesStore';

/* 小程序素材(cloud-assets/home,打包进 APK,见 rn/assets/miniapp/SOURCE.md)。 */
const NOTIFICATION_BELL = require('../../../assets/miniapp/messages_notification_bell.png');
const TYPE_ICONS = {
  route: require('../../../assets/miniapp/notifications_route_order.png'),
  dining: require('../../../assets/miniapp/notifications_dining_order.png'),
  system: require('../../../assets/miniapp/notifications_system_order.png'),
} as const;

export const NOTICES_TITLE = '晃儿通知';
export const NOTICES_HINT = '安排进展和提醒，会在这里告诉你。';
export const CHATS_END = '已显示全部会话';
export const NOTICES_EMPTY = '暂无通知消息';
export const NOTICES_END = '已加载全部通知';

/** 未读数:过 99 写「99+」(同小程序 unreadText)。 */
export function unreadText(n: number): string {
  return n > 99 ? '99+' : String(n);
}

/**
 * 「晃友」Tab(登记名 XhFriends),照线上小程序消息页(`pages/messages/screen`)的样子(背景 11-13 改为 AI 对话页的暖光窗影),
 * 顶上置顶一行「晃儿通知」(小程序叫「通知」,原型叫「晃儿通知」,点开是消息盒子 XhInbox,里面合着本机晃儿提醒),
 * 下面是私聊会话(头像、昵称、时间、最后一条、未读),末尾「已显示全部会话」（11-10 用户拍板去掉「去发现，认识更多晃友」）。
 * 标题下不放搜索框(11-10 用户拍板去掉)。没有会话时不画大图标空态,只留底部两行。私聊页仍是 Compose:点会话 `nav.open(bizPage.conversation(id))`。
 */
export function FriendsPage() {
  const m = useMini();
  const insets = useSafeAreaInsets();
  const { pager, state } = useConversations();
  const notices = useNotices();
  const shown = state.items;
  // 新消息、已读、重连补齐:从第一页重取(后台换上,不清列表;作废在途的旧请求)
  useEffect(() => {
    const sub = host.onConversations(() => pager.revalidate(true));
    return () => sub.remove();
  }, [pager]);
  // 进出晃友页都让宿主重拉未读数(私聊 + 晃儿通知),底栏晃友 Tab 的点和页里看到的一致
  useEffect(() => {
    host.refreshUnread();
    return () => host.refreshUnread();
  }, []);
  const retry = useCallback(() => pager.retry(), [pager]);
  const failed = initialError(state);
  // 首屏:会话和「晃儿通知」都到了(或通知等太久)再一起显示,不让置顶行、会话、页脚一段段长出来
  const convsSettled = state.items.length > 0 || state.endReached || failed;
  const ready = convsSettled && notices.settled;
  const loading = !ready && !failed;
  const empty = !loading && !failed && state.endReached && !state.items.length;
  const header =
    ready || failed ? (
      <View style={{ paddingHorizontal: m.chat.inset }}>
        <NoticesRow
          preview={notices.preview}
          time={notices.time}
          unread={notices.unread}
          onPress={() => nav.open(bizPage.inbox())}
        />
        {failed && state.items.length === 0 ? (
          <ChatState
            m={m}
            icon="error"
            danger
            title="消息暂时加载失败"
            copy={errorText(state.error)}
            action={{ label: '重新加载', onPress: retry }}
          />
        ) : null}
      </View>
    ) : null;
  return (
    <ChatBackdrop testID="rn-friends">
      <XhTopBar title="晃友" onBack={null} background="transparent" />
      <FlatList
        testID="friends-chats"
        keyboardShouldPersistTaps="handled"
        data={ready && !(failed && !state.items.length) ? shown : []}
        keyExtractor={c => c.id}
        ListHeaderComponent={header}
        // 第一页一次画完(默认 10 行,其余下一帧补,看着像从上往下加载)
        initialNumToRender={pager.pageSize}
        renderItem={({ item, index }) => (
          <View style={{ paddingHorizontal: m.chat.inset }}>
            <ConversationRow c={item} divider={index >= 0} />
          </View>
        )}
        ListFooterComponent={
          <ChatsFooter
            m={m}
            loading={loading || (state.loading && state.items.length > 0)}
            error={ready && state.items.length > 0 && state.error != null}
            end={!loading && (state.endReached || empty)}
            onRetry={retry}
          />
        }
        onEndReached={() => ready && pager.loadMore()}
        onEndReachedThreshold={1}
        refreshControl={
          <XhRefreshControl
            refreshing={state.refreshing}
            onRefresh={() => {
              pager.refresh();
              notices.refresh();
            }}
          />
        }
        contentContainerStyle={{ paddingBottom: insets.bottom + m.space.xl }}
        style={styles.fill}
      />
    </ChatBackdrop>
  );
}

/** 晃友页背景:发现、安排、晃友同一张窗影图(0.6.18.4,不再叠渐变、不按高度放大)。 */
function ChatBackdrop({
  children,
  testID,
}: {
  children: React.ReactNode;
  testID: string;
}) {
  const m = useMini();
  return (
    <View
      testID={testID}
      style={[styles.fill, { backgroundColor: tabPageColor(m.isDark) }]}
    >
      <TabBackdrop testID="chat-background" />
      {children}
    </View>
  );
}

/** 消息盒子与本机提醒合起来的摘要:置顶行的预览、时间、未读(未读只算消息盒子没读的)。 */
function useNotices() {
  const { pager, state } = useInbox();
  const locals = useDeliveredReminders();
  const rows = useMemo(
    () => mergeReminders(state.items, locals, true),
    [state.items, locals],
  );
  const first = rows[0];
  const preview = first
    ? first.kind === 'inbox'
      ? first.entry.title
      : first.reminder.text
    : NOTICES_HINT;
  const time = first
    ? messageTime(
        first.kind === 'inbox' ? first.entry.occurredAt : isoOf(first.atMs),
      )
    : '';
  const unread = state.items.filter(e => !e.read).length;
  const inboxSettled =
    state.items.length > 0 || state.endReached || state.error != null;
  const settled = useSettledWithin(inboxSettled, NOTICES_WAIT_MS);
  return { preview, time, unread, settled, refresh: () => pager.refresh() };
}

/** 首屏等「晃儿通知」最多这么久;过了就先把会话显示出来,通知回来再补到置顶行。 */
export const NOTICES_WAIT_MS = 800;

/** `done` 变真,或挂上后过了 `ms` 毫秒,就返回真(之后一直为真)。 */
function useSettledWithin(done: boolean, ms: number): boolean {
  const [timedOut, setTimedOut] = useState(false);
  useEffect(() => {
    if (done) {
      return;
    }
    const t = setTimeout(() => setTimedOut(true), ms);
    return () => clearTimeout(t);
  }, [done, ms]);
  return done || timedOut;
}

/** 共用的会话列表:有上次的直接显示,挂上时后台重取第一页;换账号时换成新账号的那份。 */
function useConversations(): {
  pager: Pager<ConversationItem>;
  state: PageState<ConversationItem>;
} {
  const [pager, setPager] = useState(conversationsPager);
  useEffect(() => {
    const sub = host.onSession(() => setPager(conversationsPager()));
    return () => sub.remove();
  }, []);
  const state = usePagerState(pager);
  useEffect(() => {
    pager.revalidate();
  }, [pager]);
  return { pager, state };
}

/** 置顶「晃儿通知」:方圆铃铛图标(小程序 `conversation-avatar--system`)、名字、时间、最新一条、未读角标。 */
function NoticesRow({
  preview,
  time,
  unread,
  onPress,
}: {
  preview: string;
  time: string;
  unread: number;
  onPress: () => void;
}) {
  const m = useMini();
  return (
    <Pressable
      testID="notices-row"
      accessibilityRole="button"
      accessibilityLabel={`${NOTICES_TITLE}，${preview}${
        unread ? `，${unreadText(unread)} 条未读` : ''
      }`}
      onPress={onPress}
      style={({ pressed }) => [rowStyle(m), pressed && styles.pressed]}
    >
      <Image
        fadeDuration={0}
        source={NOTIFICATION_BELL}
        style={{
          width: m.chat.avatar,
          height: m.chat.avatar,
          borderRadius: m.chat.typeIconRadius,
        }}
      />
      <RowText
        m={m}
        name={NOTICES_TITLE}
        time={time}
        preview={preview}
        unread={unread}
      />
    </Pressable>
  );
}

function rowStyle(m: Mini): StyleProp<ViewStyle> {
  return {
    minHeight: m.chat.rowMinHeight,
    flexDirection: 'row',
    alignItems: 'center',
    gap: m.chat.contentGap,
    paddingVertical: m.chat.rowPadV,
    paddingHorizontal: m.chat.rowPadH,
  };
}

function RowText({
  m,
  name,
  time,
  preview,
  unread,
}: {
  m: Mini;
  name: string;
  time: string;
  preview: string | null;
  unread: number;
}) {
  return (
    <View style={[styles.fill, { gap: m.chat.titleGap }]}>
      <View style={[styles.line, { gap: m.chat.contentGap }]}>
        <Text
          numberOfLines={1}
          style={[m.chat.name, styles.shrink, { color: m.color.text }]}
        >
          {name}
        </Text>
        {time ? (
          <Text style={[m.chat.time, { color: m.color.muted }]}>{time}</Text>
        ) : null}
      </View>
      {preview || unread > 0 ? (
        <View style={[styles.line, { gap: m.chat.contentGap }]}>
          <Text
            numberOfLines={1}
            style={[m.chat.preview, styles.fill, { color: m.color.secondary }]}
          >
            {preview ?? ''}
          </Text>
          {unread > 0 ? <UnreadBadge n={unread} /> : null}
        </View>
      ) : null}
    </View>
  );
}

function ConversationRow({
  c,
  divider,
}: {
  c: ConversationItem;
  divider: boolean;
}) {
  const m = useMini();
  return (
    <Pressable
      testID={`conversation-${c.id}`}
      accessibilityRole="button"
      onPress={() => nav.open(bizPage.conversation(c.id))}
      style={({ pressed }) => [rowStyle(m), pressed && styles.pressed]}
    >
      {divider ? (
        <View
          testID="conversation-divider"
          style={[
            styles.divider,
            {
              left: m.chat.rowPadH + m.chat.avatar + m.chat.contentGap,
              backgroundColor: m.color.border,
            },
          ]}
        />
      ) : null}
      <Avatar
        url={c.avatarUrl}
        name={c.title}
        seed={c.peerAccountId}
        size={m.chat.avatar}
      />
      <RowText
        m={m}
        name={c.title}
        time={messageTime(c.lastAt)}
        preview={c.preview}
        unread={c.unread}
      />
    </Pressable>
  );
}

/**
 * 未读角标:品牌色到珊瑚色的斜向渐变 pill,白字 12/18 500(小程序 `unread-badge`)。
 * 数字以文字为 key:Android 上同一个 Text 从一位数改成两位数时沿用旧的测量宽度,右边被切掉一截
 * (冷启动直接画两位数不会);位数一变就换一个新 Text 重新测量。
 */
function UnreadBadge({ n }: { n: number }) {
  const m = useMini();
  const text = unreadText(n);
  return (
    <View testID="unread-badge" style={styles.badge}>
      <GradientFill from={m.color.brand} to={m.color.coral} radius={10} />
      <Text
        key={text}
        testID="unread-badge-text"
        style={[m.chat.label, { color: m.color.inverse }]}
      >
        {text}
      </Text>
    </View>
  );
}

function GradientFill({
  from,
  to,
  radius,
}: {
  from: string;
  to: string;
  radius: number;
}) {
  const id = React.useId().replace(/[^a-zA-Z0-9]/g, '');
  return (
    <View
      pointerEvents="none"
      style={[StyleSheet.absoluteFill, { borderRadius: radius }, styles.clip]}
    >
      <Svg width="100%" height="100%">
        <Defs>
          <LinearGradient id={id} x1="0" y1="0" x2="1" y2="1">
            <Stop offset="0" stopColor={from} />
            <Stop offset="1" stopColor={to} />
          </LinearGradient>
        </Defs>
        <Rect width="100%" height="100%" fill={`url(#${id})`} />
      </Svg>
    </View>
  );
}

function ChatsFooter({
  m,
  loading,
  error,
  end,
  onRetry,
}: {
  m: Mini;
  loading: boolean;
  error: boolean;
  end: boolean;
  onRetry: () => void;
}) {
  return (
    <View style={[styles.center, { marginTop: m.space.xs }]}>
      {error ? (
        <Pressable
          testID="pager-retry"
          accessibilityRole="button"
          onPress={onRetry}
          style={[styles.footerRow, { minHeight: m.chat.searchHeight }]}
        >
          <Text style={[m.chat.label, { color: m.color.brand }]}>
            加载失败，点击重试
          </Text>
        </Pressable>
      ) : loading ? (
        <View style={[styles.footerRow, { minHeight: m.chat.searchHeight }]}>
          <Spinner size="small" />
        </View>
      ) : end ? (
        <View style={[styles.footerRow, { minHeight: m.chat.searchHeight }]}>
          <Text style={[m.chat.label, { color: m.color.muted }]}>
            {CHATS_END}
          </Text>
        </View>
      ) : null}
    </View>
  );
}

/** 整块状态(小程序 `messages-state--compact`):浅橙圆里一个图标、标题、说明,可带一个渐变按钮。 */
function ChatState({
  m,
  icon,
  title,
  copy,
  action,
  danger = false,
}: {
  m: Mini;
  icon: XhIconName;
  title: string;
  copy: string;
  action?: { label: string; onPress: () => void };
  danger?: boolean;
}) {
  return (
    <View
      testID="chat-state"
      style={[
        styles.center,
        styles.chatState,
        {
          gap: m.space.sm + 1,
          padding: m.chat.rowPadH,
        },
      ]}
    >
      <View
        style={[
          styles.center,
          {
            width: m.chat.avatar * 2,
            height: m.chat.avatar * 2,
            borderRadius: m.chat.avatar,
            backgroundColor: danger ? m.color.dangerWash : m.color.accentSoft,
          },
        ]}
      >
        <XhIcon name={icon} size={28} color={m.color.brand} />
      </View>
      <Text style={[m.chat.name, { color: m.color.text }]}>{title}</Text>
      <Text
        style={[
          m.chat.time,
          styles.centerText,
          styles.copy,
          { color: m.color.muted },
        ]}
      >
        {copy}
      </Text>
      {action ? (
        <Pressable
          testID="chat-state-action"
          accessibilityRole="button"
          accessibilityLabel={action.label}
          onPress={action.onPress}
          style={[
            styles.center,
            {
              height: m.chat.searchHeight,
              minWidth: m.chat.rowMinHeight,
              paddingHorizontal: m.chat.rowPadH,
            },
          ]}
        >
          <GradientFill
            from={m.color.brand}
            to={m.color.coral}
            radius={m.chat.searchHeight / 2}
          />
          <Text style={[m.chat.action, { color: m.color.inverse }]}>
            {action.label}
          </Text>
        </Pressable>
      ) : null}
    </View>
  );
}

/** 本机已送达的提醒:先给上次读到的,挂上时和从后台回来时重读(共用一份,见 noticesStore)。 */
function useDeliveredReminders(): DeliveredReminder[] {
  const list = useSyncExternalStore(subscribeReminders, cachedReminders);
  useEffect(() => {
    reloadReminders();
    const sub = AppState.addEventListener(
      'change',
      s => s === 'active' && reloadReminders(),
    );
    return () => sub.remove();
  }, []);
  return list;
}

/** 共用的消息盒子:有上次的直接显示,挂上时后台重取第一页;换账号时换成新账号的那份。 */
function useInbox(): {
  pager: Pager<InboxEntry>;
  state: PageState<InboxEntry>;
} {
  const [pager, setPager] = useState(inboxPager);
  useEffect(() => {
    const sub = host.onSession(() => setPager(inboxPager()));
    return () => sub.remove();
  }, []);
  const state = usePagerState(pager);
  useEffect(() => {
    pager.revalidate();
  }, [pager]);
  return { pager, state };
}

/**
 * 点开一条消息盒子:没读过的先本地标已读(共用那份里也记下)、后台告诉后端(失败不提示),再去对应的页面(不跳转的就停在这)。
 * 后端标完已读后让宿主重拉未读数,底栏晃友 Tab 的点跟着灭。
 */
export function openInbox(e: InboxEntry) {
  if (!e.read) {
    markReadLocally(e.id);
    bizApi
      .markInboxRead(e.id)
      .catch(() => {})
      .then(() => host.refreshUnread());
  }
  if (e.target) {
    nav.open(e.target);
  }
}

/** 消息盒子条目的类型图标:路线、店铺 / 景区、其他(小程序 `notificationBusinessVisual`)。 */
export function noticeIcon(target: string | null): keyof typeof TYPE_ICONS {
  if (target?.startsWith('route|')) {
    return 'route';
  }
  if (target?.startsWith('shop|') || target?.startsWith('spot|')) {
    return 'dining';
  }
  return 'system';
}

/**
 * 晃儿通知(登记名 XhInbox;晃友页置顶行和系统通知点进来):照小程序 `subpackages/im/notifications`,
 * 一条一张玻璃卡(类型图标、标题、时间、摘要)。消息盒子与本机晃儿定时提醒按时间倒序合在一起(huanger 原有的
 * 「晃儿提醒」);消息盒子取不到时本机提醒照样显示,顶上一条行内错误可重试。
 */
export function InboxPage() {
  const m = useMini();
  const insets = useSafeAreaInsets();
  const { pager, state } = useInbox();
  const locals = useDeliveredReminders();
  const inboxFailed = initialError(state);
  // 消息盒子还一条没有(第一次取、还没回来)时本机提醒先全部显示,不等后端
  const inboxComplete =
    state.endReached || inboxFailed || state.items.length === 0;
  const rows = useMemo(
    () => mergeReminders(state.items, locals, inboxComplete),
    [state.items, inboxComplete, locals],
  );
  const retry = useCallback(() => pager.retry(), [pager]);
  const loading = state.loading && rows.length === 0 && !inboxFailed;
  const renderItem = ({ item: r }: { item: ReminderRow }) =>
    r.kind === 'inbox' ? (
      <NoticeCard
        icon={TYPE_ICONS[noticeIcon(r.entry.target)]}
        title={r.entry.title}
        summary={r.entry.summary}
        time={messageTime(r.entry.occurredAt)}
        read={r.entry.read}
        onPress={() => openInbox(r.entry)}
      />
    ) : (
      <NoticeCard
        icon={TYPE_ICONS.system}
        title="晃儿提醒"
        summary={r.reminder.text}
        time={messageTime(isoOf(r.atMs))}
        read
        onPress={() =>
          r.reminder.threadId
            ? nav.conversation(r.reminder.threadId, reminderFocus(r.reminder))
            : nav.open(bizPage.schedules())
        }
      />
    );
  return (
    <View
      testID="rn-inbox"
      style={[styles.fill, { backgroundColor: m.chat.page }]}
    >
      <XhTopBar title={NOTICES_TITLE} background={m.chat.page} />
      <FlatList
        testID="inbox-list"
        style={styles.fill}
        data={rows}
        keyExtractor={r => r.key}
        renderItem={renderItem}
        ItemSeparatorComponent={CardGap}
        ListHeaderComponent={
          inboxFailed ? (
            <Pressable
              testID="inbox-retry"
              accessibilityRole="button"
              onPress={retry}
              style={[
                styles.line,
                {
                  gap: m.space.xs,
                  marginBottom: m.chat.cardGap,
                  paddingVertical: m.chat.rowPadV,
                  paddingHorizontal: m.chat.rowPadH,
                  borderRadius: m.chat.cardRadius,
                  backgroundColor: m.color.dangerWash,
                },
              ]}
            >
              <XhIcon name="error" size={14} color={m.color.danger} />
              <Text
                style={[m.chat.time, styles.fill, { color: m.color.danger }]}
              >
                {`通知暂时加载失败：${errorText(state.error)}`}
              </Text>
              <Text style={[m.chat.time, { color: m.color.danger }]}>重试</Text>
            </Pressable>
          ) : null
        }
        ListEmptyComponent={
          loading ? (
            <View collapsable={false} style={[styles.center, styles.state]}>
              <Spinner />
            </View>
          ) : inboxFailed ? null : (
            <View
              collapsable={false}
              testID="empty-state"
              style={[styles.center, styles.state]}
            >
              <XhIcon name="bell" size={32} color={m.color.muted} />
              <Text
                style={[m.chat.time, styles.mt12, { color: m.color.muted }]}
              >
                {NOTICES_EMPTY}
              </Text>
            </View>
          )
        }
        ListFooterComponent={
          rows.length ? (
            <View
              collapsable={false}
              style={[styles.center, { paddingVertical: m.space.sm }]}
            >
              {state.loading ? (
                <Text style={[m.chat.time, { color: m.color.muted }]}>
                  正在加载更多通知
                </Text>
              ) : state.error != null && !inboxFailed ? (
                <Pressable testID="pager-retry" onPress={retry}>
                  <Text style={[m.chat.time, { color: m.color.brand }]}>
                    加载失败，点击重试
                  </Text>
                </Pressable>
              ) : state.endReached || inboxFailed ? (
                <Text style={[m.chat.time, { color: m.color.muted }]}>
                  {NOTICES_END}
                </Text>
              ) : null}
            </View>
          ) : null
        }
        onEndReached={() => pager.loadMore()}
        onEndReachedThreshold={1}
        refreshControl={
          <XhRefreshControl
            refreshing={state.refreshing}
            onRefresh={() => pager.refresh()}
          />
        }
        contentContainerStyle={[
          styles.grow,
          {
            paddingTop: m.space.sm,
            paddingHorizontal: m.chat.inset,
            paddingBottom: insets.bottom + m.chat.rowPadH,
          },
        ]}
      />
    </View>
  );
}

function CardGap() {
  return <View style={styles.cardGap} />;
}

/*
 * 消息盒子的行在本机提醒到达后会按时间重新排序(FlatList 搬动单元格);安卓 Fabric 在搬动时若碰到被「拍平」的
 * 纯布局 View 会报 `Unable to find viewState for tag`(react-native#47960 一类)。这页里子内容会变的容器都标
 * `collapsable={false}`,不让 Fabric 拍平。
 */
/** 一张通知卡:半透明白玻璃、圆角 20、暖棕投影(小程序 `notification-row`);没读的标题前一个品牌色小点。 */
function NoticeCard({
  icon,
  title,
  summary,
  time,
  read,
  onPress,
}: {
  icon: number;
  title: string;
  summary: string | null;
  time: string;
  read: boolean;
  onPress: () => void;
}) {
  const m = useMini();
  return (
    <Pressable
      testID="reminder-item"
      accessibilityRole="button"
      accessibilityLabel={`${title}，${summary ?? ''}${
        time ? `，${time}` : ''
      }`}
      onPress={onPress}
      style={({ pressed }) => [
        rowStyle(m),
        styles.card,
        {
          alignItems: 'flex-start',
          borderRadius: m.chat.cardRadius,
          backgroundColor: m.chat.cardGlass,
          borderColor: m.chat.cardGlassBorder,
          shadowColor: m.chat.cardShadow,
        },
        pressed && styles.pressed,
      ]}
    >
      <Image
        fadeDuration={0}
        source={icon}
        style={{
          width: m.chat.avatar,
          height: m.chat.avatar,
          borderRadius: m.chat.typeIconRadius,
        }}
      />
      <View collapsable={false} style={[styles.fill, { gap: m.chat.titleGap }]}>
        <View
          collapsable={false}
          style={[styles.line, { gap: m.chat.contentGap }]}
        >
          {read ? null : (
            <View
              testID="dot-unread"
              style={[styles.dot, { backgroundColor: m.color.brand }]}
            />
          )}
          <Text
            numberOfLines={1}
            style={[m.chat.name, styles.fill, { color: m.color.text }]}
          >
            {title}
          </Text>
          <Text style={[m.chat.time, { color: m.color.muted }]}>{time}</Text>
        </View>
        {summary != null ? (
          <Text
            numberOfLines={1}
            style={[m.chat.preview, { color: m.color.secondary }]}
          >
            {summary}
          </Text>
        ) : null}
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1, minWidth: 0 },
  shrink: { flexShrink: 1, minWidth: 0 },
  line: { flexDirection: 'row', alignItems: 'center' },
  pressed: { opacity: 0.5 },
  center: { alignItems: 'center', justifyContent: 'center' },
  centerText: { textAlign: 'center' },
  clip: { overflow: 'hidden' },
  footerRow: { alignItems: 'center', justifyContent: 'center' },
  divider: { position: 'absolute', top: 0, right: 0, height: 0.5 },
  badge: {
    minWidth: 20,
    height: 20,
    paddingHorizontal: 6,
    flexShrink: 0,
    alignItems: 'center',
    justifyContent: 'center',
  },
  card: {
    borderWidth: 0.5,
    shadowOffset: { width: 0, height: 7 },
    shadowOpacity: 1,
    shadowRadius: 15,
    elevation: 3,
  },
  dot: { width: 8, height: 8, borderRadius: 4 },
  state: { minHeight: 280 },
  chatState: { minHeight: 360 },
  searchInput: { padding: 0, fontWeight: '600' },
  copy: { maxWidth: 260 },
  mt12: { marginTop: 12 },
  grow: { flexGrow: 1 },
  cardGap: { height: 9 },
});
