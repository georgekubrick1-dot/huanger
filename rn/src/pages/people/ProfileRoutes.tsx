import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Animated,
  PanResponder,
  Pressable,
  StyleSheet,
  Text,
  View,
  useWindowDimensions,
} from 'react-native';
import Svg, { Defs, LinearGradient, Path, Rect, Stop } from 'react-native-svg';
import { Asset } from '../../../vendor/xianhuang/design-rn/src/primitives';
import { bizApi, useLoadable } from '../../api';
import type { RouteItem, UserInfo } from '../../api';
import { routeStatus } from '../../biz/copy';
import { bizPage, nav } from '../../nav';
import { useBiz } from '../../theme';
import {
  Gradient,
  NetImage,
  Spinner,
  useCoverChain,
  useCoverRefresh,
} from '../../ui';
import { groupLabel } from '../discover/miniModels';
import { look, PROFILE_DARK } from '../me/design';
import { coverCandidates } from '../route/rules';

/*
 * 个人主页「他的路线 / 我的路线」,照 Figma 定稿「个人主页 · 他人视角」(1895:9510)路线区:
 * 标题 + 手绘橙色下划线、右边「查看更多 ›」;下面一叠 164×164 的封面卡,第一张压在最前、左倾 6°,
 * 后面的依次往右错开、右倾(-0.1° / 3.3° / 5.2° / 6.2°);封面底部渐黑,左下写路线名和城市,右上角橙色胶囊写成团状态
 * (「还差 1 人成行」);卡片左右滑换一张,下面圆点指示第几张(当前是 17×4 橙色长条)。点卡片进路线详情。
 * 只在用户主页画(别人看我、我预览自己的主页都按他人视角:标题「他 / 她 / TA 的路线」);「我的」页不画。
 * 数据是此人发布的公开路线(`/v1/routes?ownerId=`),一条没有画空态。
 * 封面是短时签名:内存缓存(`user-routes:<id>`,不落盘)命中时先摆上,同时 useLoadable 立刻后台重取;
 * 封面加载失败(NetImage 已自动重试 1 次)→ 防抖后 routes.reload 重取签名,每条路线只刷一次;
 * 仍不行退到第一个有图的地点(rules.coverCandidates / coverOf),再不行画品牌渐变。
 */

/** 卡片叠最多取几张(圆点同数);更多的去「查看更多」。 */
export const DECK_LIMIT = 10;
const CARD = 164;
const DESIGN_W = 375;
/** 定稿里每个位置(第 0 张在最前)卡片中心的横坐标(375 宽画布)、纵坐标(相对卡片区顶)和旋转角度。 */
const SLOTS = [
  { x: 112, y: 91, r: -6.19 },
  { x: 186, y: 87, r: -0.12 },
  { x: 228, y: 88.2, r: 3.32 },
  { x: 251, y: 89.9, r: 5.2 },
  { x: 263, y: 91.1, r: 6.19 },
];
/** 划走的那张往左飞出去、最后一个位置后面的藏在最后一张底下。 */
const GONE = { x: -120, y: 96, r: -12 };
const DECK_H = 186;
const SWIPE = 36;

/** 少量路线按旋转后的整组外沿居中；滑换后剩余卡片也居中，四条起保持原稿布局。 */
export function deckCenterOffsets(count: number, width: number): number[] {
  return Array.from({ length: count }, (_, index) => {
    if (count > 3) {
      return 0;
    }
    const bounds = SLOTS.slice(0, count - index).map(s => {
      const angle = (s.r * Math.PI) / 180;
      const half =
        (CARD / 2) * (Math.abs(Math.cos(angle)) + Math.abs(Math.sin(angle)));
      const center = (s.x * width) / DESIGN_W;
      return { left: center - half, right: center + half };
    });
    const left = Math.min(...bounds.map(s => s.left));
    const right = Math.max(...bounds.map(s => s.right));
    return width / 2 - (left + right) / 2;
  });
}

/** 标题里的「他 / 她 / TA」:性别未知或本人隐藏了性别标签时写 TA。 */
export function routesTitle(
  user: Pick<UserInfo, 'gender' | 'genderTagHidden'> | null,
): string {
  if (!user || user.genderTagHidden) {
    return 'TA 的路线';
  }
  return user.gender === 'MALE'
    ? '他的路线'
    : user.gender === 'FEMALE'
    ? '她的路线'
    : 'TA 的路线';
}

/** 卡片右上角胶囊:进行中 / 已结束照路线状态写,其余照小程序成团文案(还差 1 人成行 / 招募中 / 已成团，等待出发)。 */
export function deckBadge(r: RouteItem): string {
  if (r.status === 'ONGOING' || r.status === 'FINISHED') {
    return routeStatus(r.status) ?? groupLabel(r);
  }
  return groupLabel(r);
}

/**
 * 整个路线区:标题行、卡片叠或空态。[accountId] 必须是真实账号 id(不能是 `me`,后端按发起人查)。
 * [inset] 是外层左右内边距,卡片叠按整屏宽画。
 */
export function ProfileRoutes({
  accountId,
  user,
  inset,
}: {
  accountId: string | null;
  user: Pick<UserInfo, 'gender' | 'genderTagHidden'> | null;
  inset: number;
}) {
  const b = useBiz();
  const L = look(b);
  const routes = useLoadable<RouteItem[]>(
    () =>
      accountId
        ? bizApi
            .routes({ ownerId: accountId, limit: DECK_LIMIT })
            .then(p => p.items)
        : new Promise<RouteItem[]>(() => {}),
    [accountId],
    accountId ? { key: `user-routes:${accountId}` } : undefined,
  );
  const title = routesTitle(user);
  const list = routes.value.kind === 'ready' ? routes.value.value : [];
  const { reload } = routes;
  const onCoverError = useCoverRefresh(() => reload(), accountId);
  return (
    <View testID="profile-routes">
      <View style={styles.head}>
        <View>
          <Text
            accessibilityRole="header"
            style={[styles.title, { color: L.ink }]}
          >
            {title}
          </Text>
          <Svg
            width={68}
            height={6}
            viewBox="0 0 68 6"
            style={styles.underline}
          >
            <Path
              d="M1 4C13 2 25 3.5 35.5 2.5C47 1 57.5 2.5 67 1.5M6.5 5.5C21 4.5 36.5 6 60.5 4"
              stroke="#FD6715"
              strokeWidth={1.25}
              strokeLinecap="round"
              fill="none"
            />
          </Svg>
        </View>
        {list.length && accountId ? (
          <Pressable
            testID="profile-routes-more"
            accessibilityRole="button"
            accessibilityLabel={`${title}查看更多`}
            hitSlop={8}
            onPress={() => nav.open(bizPage.userRoutes(accountId, title))}
            style={({ pressed }) => [styles.more, pressed && styles.pressed]}
          >
            <Text style={[styles.moreText, { color: L.muted }]}>查看更多</Text>
            <Svg width={6} height={10} viewBox="0 0 6 10">
              <Path
                d="M1 1L5 5L1 9"
                stroke={L.muted}
                strokeLinecap="round"
                strokeLinejoin="round"
                fill="none"
              />
            </Svg>
          </Pressable>
        ) : null}
      </View>
      {list.length ? (
        <RouteDeck routes={list} inset={inset} onCoverError={onCoverError} />
      ) : routes.value.kind === 'loading' ? (
        <View style={styles.state}>
          <Spinner />
        </View>
      ) : (
        <View testID="user-routes-empty">
          {/* 设计库 EmptyState 文案是对自己说的口吻,这里按他人视角,用同一张原稿插画 + 自己的文案。
              取路线失败也按「零条」画,不挡主页其他内容。 */}
          <View
            style={styles.otherEmpty}
            accessible
            accessibilityLabel="TA 还没有公开的路线"
          >
            <Asset name="empty-route" width={240} height={144} />
            <Text style={[styles.otherEmptyText, { color: L.muted }]}>
              TA 还没有公开的路线
            </Text>
          </View>
        </View>
      )}
    </View>
  );
}

/** 可左右滑的封面卡叠 + 圆点。 */
export function RouteDeck({
  routes,
  inset,
  onCoverError,
}: {
  routes: readonly RouteItem[];
  inset: number;
  /** 某条路线的封面(重试后)仍加载失败:调用方去重取签名。 */
  onCoverError?: (routeId: string) => void;
}) {
  const b = useBiz();
  const L = look(b);
  const { width } = useWindowDimensions();
  const k = width / DESIGN_W;
  const n = routes.length;
  const [index, setIndex] = useState(0);
  const at = Math.min(index, n - 1);
  const pos = useRef(new Animated.Value(0)).current;
  const drag = useRef(new Animated.Value(0)).current;
  const live = useRef({ at, n });
  live.current = { at, n };

  useEffect(() => {
    Animated.spring(pos, {
      toValue: at,
      useNativeDriver: true,
      friction: 9,
      tension: 60,
    }).start();
  }, [at, pos]);

  const go = (to: number) => setIndex(Math.max(0, Math.min(n - 1, to)));
  const goRef = useRef(go);
  goRef.current = go;

  const responder = useMemo(
    () =>
      PanResponder.create({
        onMoveShouldSetPanResponder: (_, g) =>
          Math.abs(g.dx) > 8 && Math.abs(g.dx) > Math.abs(g.dy) * 1.2,
        onPanResponderTerminationRequest: () => false,
        onPanResponderMove: (_, g) => drag.setValue(g.dx),
        onPanResponderRelease: (_, g) => {
          const { at: cur } = live.current;
          if (g.dx < -SWIPE || g.vx < -0.5) {
            goRef.current(cur + 1);
          } else if (g.dx > SWIPE || g.vx > 0.5) {
            goRef.current(cur - 1);
          }
          Animated.spring(drag, {
            toValue: 0,
            useNativeDriver: true,
          }).start();
        },
        onPanResponderTerminate: () =>
          Animated.spring(drag, { toValue: 0, useNativeDriver: true }).start(),
      }),
    [drag],
  );

  // 每张卡的位置 = 它的序号 - 当前序号(0 在最前,负数已划走);插值到定稿的坐标和角度
  const range = [-1, 0, 1, 2, 3, 4, 5];
  const xs = [GONE, ...SLOTS, SLOTS[4]!].map(s => s.x * k - CARD / 2);
  const ys = [GONE, ...SLOTS, SLOTS[4]!].map(s => s.y - CARD / 2);
  const rs = [GONE, ...SLOTS, SLOTS[4]!].map(s => `${s.r}deg`);
  const ops = [0, 1, 1, 1, 1, 1, 0];
  const offsets = deckCenterOffsets(n, width);
  const centerShift =
    n > 1 && n <= 3
      ? pos.interpolate({
          inputRange: offsets.map((_, i) => i),
          outputRange: offsets,
          extrapolate: 'clamp',
        })
      : offsets[0] ?? 0;

  return (
    <View
      testID="user-routes"
      style={{ marginHorizontal: -inset }}
      accessible
      accessibilityRole="adjustable"
      accessibilityLabel={`路线 ${at + 1} / ${n}：${routes[at]?.title ?? ''}`}
      accessibilityActions={[
        { name: 'increment' },
        { name: 'decrement' },
        { name: 'activate' },
      ]}
      onAccessibilityAction={e => {
        if (e.nativeEvent.actionName === 'increment') {
          go(at + 1);
        } else if (e.nativeEvent.actionName === 'decrement') {
          go(at - 1);
        } else if (routes[at]) {
          nav.open(bizPage.route(routes[at]!.id));
        }
      }}
    >
      <View style={{ height: DECK_H }} {...responder.panHandlers}>
        {routes
          .map((r, i) => {
            const slot = Animated.subtract(i, pos);
            const front = i === at;
            const shift = front ? drag : 0;
            return (
              <Animated.View
                key={r.id}
                pointerEvents={front ? 'auto' : 'none'}
                style={[
                  styles.card,
                  front ? styles.cardFront : null,
                  {
                    zIndex: n - Math.abs(i - at),
                    opacity: slot.interpolate({
                      inputRange: range,
                      outputRange: ops,
                      extrapolate: 'clamp',
                    }),
                    transform: [
                      {
                        translateX: Animated.add(
                          slot.interpolate({
                            inputRange: range,
                            outputRange: xs,
                            extrapolate: 'clamp',
                          }),
                          Animated.add(centerShift, shift),
                        ),
                      },
                      {
                        translateY: slot.interpolate({
                          inputRange: range,
                          outputRange: ys,
                          extrapolate: 'clamp',
                        }),
                      },
                      {
                        rotate: slot.interpolate({
                          inputRange: range,
                          outputRange: rs,
                          extrapolate: 'clamp',
                        }),
                      },
                    ],
                  },
                ]}
              >
                <DeckCard
                  route={r}
                  onPress={() => nav.open(bizPage.route(r.id))}
                  onCoverError={onCoverError}
                />
              </Animated.View>
            );
          })
          .reverse()}
      </View>
      {n > 1 ? (
        <View testID="user-routes-dots" style={styles.dots}>
          {routes.map((r, i) => (
            <View
              key={r.id}
              style={[
                i === at ? styles.dotOn : styles.dot,
                { backgroundColor: i === at ? L.brand : DOT_OFF },
              ]}
            />
          ))}
        </View>
      ) : null}
    </View>
  );
}

const DOT_OFF = '#C0C0C0';

export function DeckCard({
  route: r,
  onPress,
  onCoverError,
}: {
  route: RouteItem;
  onPress: () => void;
  onCoverError?: (routeId: string) => void;
}) {
  const { isDark, c } = useBiz();
  const city = r.cityName || r.meetingName || r.nodes[0]?.title || '';
  const cover = useCoverChain(coverCandidates(r), () => onCoverError?.(r.id));
  return (
    <Pressable
      testID={`deck-route-${r.id}`}
      accessibilityRole="button"
      accessibilityLabel={`查看路线${r.title}`}
      onPress={onPress}
      style={({ pressed }) => [styles.cardInner, pressed && styles.pressedCard]}
    >
      {cover.url ? (
        <NetImage
          url={cover.url}
          style={StyleSheet.absoluteFill}
          testID={`deck-cover-${r.id}`}
          onLoadError={cover.onError}
        />
      ) : (
        // 路线和地点都没有能用的图:品牌渐变,不留灰底
        <View
          testID={`deck-cover-${r.id}-brand`}
          pointerEvents="none"
          style={StyleSheet.absoluteFill}
        >
          <Gradient
            diagonal
            stops={[
              [0, c.brand.primarySoft],
              [0.5, c.brand.primary],
              [1, c.brand.strong],
            ]}
          />
        </View>
      )}
      <View pointerEvents="none" style={styles.scrim}>
        <Svg width="100%" height="100%">
          <Defs>
            <LinearGradient id={`deck${r.id}`} x1="0" y1="0" x2="0" y2="1">
              <Stop offset="0" stopColor="#000" stopOpacity={0} />
              <Stop offset="1" stopColor="#000" stopOpacity={0.72} />
            </LinearGradient>
          </Defs>
          <Rect width="100%" height="100%" fill={`url(#deck${r.id})`} />
        </Svg>
      </View>
      <View
        testID={`deck-badge-${r.id}`}
        style={[
          styles.badge,
          isDark && { backgroundColor: PROFILE_DARK.routeBadge },
        ]}
      >
        <Text numberOfLines={1} style={styles.badgeText}>
          {deckBadge(r)}
        </Text>
      </View>
      <View style={styles.caption}>
        <Text numberOfLines={1} style={styles.cardTitle}>
          {r.title || '未命名路线'}
        </Text>
        {city ? (
          <Text numberOfLines={1} style={styles.cardCity}>
            {city}
          </Text>
        ) : null}
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  head: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    marginTop: 4,
    height: 30.5,
  },
  title: { fontSize: 16, lineHeight: 22, fontWeight: '600' },
  underline: { position: 'absolute', left: 8, top: 17 },
  more: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    minHeight: 30,
  },
  moreText: { fontSize: 11, lineHeight: 16 },
  pressed: { opacity: 0.45 },
  pressedCard: { opacity: 0.85 },
  card: {
    position: 'absolute',
    left: 0,
    top: 0,
    width: CARD,
    height: CARD,
    borderRadius: 20,
    backgroundColor: '#FFFFFF',
    shadowColor: '#000',
    shadowOpacity: 0.16,
    shadowRadius: 2,
    shadowOffset: { width: 0, height: 1.5 },
    elevation: 2,
  },
  cardFront: { elevation: 4 },
  cardInner: {
    flex: 1,
    borderRadius: 20,
    overflow: 'hidden',
    borderWidth: StyleSheet.hairlineWidth,
    borderColor: '#FFFFFF',
  },
  scrim: { position: 'absolute', left: 0, right: 0, bottom: 0, height: 88 },
  badge: {
    position: 'absolute',
    top: 12,
    right: 12,
    maxWidth: CARD - 24,
    height: 18,
    paddingHorizontal: 8,
    borderRadius: 4,
    justifyContent: 'center',
    backgroundColor: '#FFE8DA',
  },
  badgeText: { fontSize: 10, lineHeight: 14, color: '#FD6715' },
  caption: {
    position: 'absolute',
    left: 12,
    right: 12,
    bottom: 12,
    gap: 4,
  },
  cardTitle: {
    fontSize: 13,
    lineHeight: 18,
    fontWeight: '600',
    color: '#FFFFFF',
  },
  cardCity: { fontSize: 11, lineHeight: 14, color: 'rgba(255,255,255,0.85)' },
  dots: {
    flexDirection: 'row',
    justifyContent: 'center',
    alignItems: 'center',
    gap: 6,
    marginTop: 4,
    height: 4,
  },
  dot: { width: 4, height: 4, borderRadius: 2 },
  dotOn: { width: 17, height: 4, borderRadius: 2 },
  state: {
    minHeight: 120,
    alignItems: 'center',
    justifyContent: 'center',
  },
  otherEmpty: {
    width: '100%',
    minHeight: 236,
    alignItems: 'center',
    gap: 8,
    paddingTop: 8,
    paddingBottom: 16,
    paddingHorizontal: 12,
  },
  otherEmptyText: { fontSize: 14, lineHeight: 20, fontWeight: '600' },
});
