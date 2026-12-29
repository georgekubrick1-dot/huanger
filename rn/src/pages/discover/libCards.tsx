/**
 * 发现页的路线和店铺卡:明暗主题都复用 `ui/miniCards` 的小程序样式，只调整 semantic 配色。
 * 晃友卡浅色用设计库副本(`vendor/xianhuang/design-rn`)的 BuddyProfileCard；
 * 设计库颜色写死，晃友卡深色使用 MiniBuddyCard。
 * huanger 的数据先经 `ui/designLib` 整理成组件要的形状(签名图片地址是 https,原样通过)。
 * 设计库文案与 huanger 原文冲突时保留 huanger 原文:空态不用设计库 EmptyState(它的文案写死),用 huanger 的空态。
 */
import React, {
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
} from 'react';
import type { ReactNode } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import { BuddyProfileCard } from '../../../vendor/xianhuang/design-rn/src';
import { bizApi, errorText } from '../../api';
import type {
  FavoriteType,
  Pager,
  RouteItem,
  ShopItem,
  SpotItem,
} from '../../api';
import {
  MiniBuddyCard,
  MiniRouteCard,
  libList,
  libMedia,
  libText,
  toast,
  useCoverRefresh,
  useMini,
} from '../../ui';
import { DefaultAvatar } from '../../ui/media';
import { MiniAppearanceContext } from '../../ui/miniapp';
import { TreasureShopCard } from '../../ui/TreasureShopCard';
import { XhThemeProvider } from '../../theme';
import { useDiscoverAppearance } from './appearance';
import { miniRoute, miniShop, miniSpot } from './miniModels';

/** 用详情接口拿到的新签名换掉列表里这条路线的封面和地点图(其余字段不动)。 */
export function withFreshCovers(old: RouteItem, fresh: RouteItem): RouteItem {
  if (fresh.id !== old.id) {
    return old;
  }
  // 地点没有 id,按排序号对上
  const byOrder = new Map(fresh.nodes.map(n => [n.sortOrder, n.coverUrl]));
  return {
    ...old,
    coverUrl: fresh.coverUrl,
    nodes: old.nodes.map(n =>
      byOrder.has(n.sortOrder)
        ? { ...n, coverUrl: byOrder.get(n.sortOrder) ?? null }
        : n,
    ),
  };
}

/**
 * 分页路线列表的封面自愈:某张卡封面(NetImage 自动重试后)仍失败,防抖后按 id 取一次详情换上新签名,
 * 同一条只刷一次;不整页 revalidate(会把翻到后面的页丢掉、列表跳回顶)。
 */
export function useRouteCoverRefresh(
  pager: Pager<RouteItem>,
): (routeId: string) => void {
  return useCoverRefresh(ids => {
    for (const id of ids) {
      bizApi
        .route(id)
        .then(info => pager.update(r => withFreshCovers(r, info.route)))
        .catch(() => {
          // 取不到就留着卡片自己的兜底(地点图或占位),不再重试
        });
    }
  }, null);
}

/** 卡片上的收藏心:当前状态、请求在途、点击。 */
export type CardFavorite = { on: boolean; busy: boolean; onPress: () => void };

/**
 * 列表卡片的收藏状态:新出现的卡一批查一次(`/v1/favorites/status`,一次最多 50 个);点了先改界面,
 * 失败改回来并提示原因;在途时不重复点(同详情页 `useFavorite`)。
 */
export function useCardFavorites(type: FavoriteType, ids: readonly string[]) {
  const [on, setOn] = useState<ReadonlySet<string>>(() => new Set());
  const [busy, setBusy] = useState<ReadonlySet<string>>(() => new Set());
  const asked = useRef(new Set<string>());
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  const key = ids.join('\n');
  useEffect(() => {
    const fresh = key
      .split('\n')
      .filter(id => id !== '' && !asked.current.has(id));
    if (fresh.length === 0) {
      return;
    }
    fresh.forEach(id => asked.current.add(id));
    for (let i = 0; i < fresh.length; i += 50) {
      const chunk = fresh.slice(i, i + 50);
      bizApi.favoriteStatuses(chunk.map(id => ({ type, id }))).then(
        saved => {
          if (alive.current && saved.size > 0) {
            setOn(prev => {
              const next = new Set(prev);
              chunk.forEach(id => saved.has(`${type}:${id}`) && next.add(id));
              return next;
            });
          }
        },
        () => {},
      );
    }
  }, [key, type]);
  const state = useRef({ on, busy });
  state.current = { on, busy };
  const toggle = useCallback(
    (id: string, title: string, cover: string | null) => {
      if (state.current.busy.has(id)) {
        return;
      }
      const target = !state.current.on.has(id);
      const flip = (v: boolean) =>
        setOn(prev => {
          const next = new Set(prev);
          v ? next.add(id) : next.delete(id);
          return next;
        });
      const setBusyOf = (v: boolean) =>
        setBusy(prev => {
          const next = new Set(prev);
          v ? next.add(id) : next.delete(id);
          return next;
        });
      flip(target);
      setBusyOf(true);
      bizApi.setFavorite(type, id, target, title, cover).then(
        () => {
          if (alive.current) {
            setBusyOf(false);
          }
          toast(target ? '已收藏' : '已取消收藏');
        },
        e => {
          if (alive.current) {
            flip(!target);
            setBusyOf(false);
          }
          toast(errorText(e));
        },
      );
    },
    [type],
  );
  return {
    of: (id: string, title: string, cover: string | null): CardFavorite => ({
      on: on.has(id),
      busy: busy.has(id),
      onPress: () => toggle(id, title, cover),
    }),
  };
}

/**
 * 页面传下来局部配色(发现页 `MiniAppearanceContext`)时，路线卡固定取它的浅色那套：小程序
 * darkmode:false，深色下手撕纸仍是浅色纸，若沿用页面深色配色，字成了浅灰写在浅纸上看不清。
 * 没有页面配色(我的路线、他人路线)时原样返回，不改那些页面。
 */
function LightRouteAppearance({ children }: { children: ReactNode }) {
  const local = useContext(MiniAppearanceContext);
  if (local == null || !local.isDark) {
    return <>{children}</>;
  }
  return (
    <XhThemeProvider scheme="light">
      <MiniAppearanceContext.Provider value={null}>
        <LightPageAppearance>{children}</LightPageAppearance>
      </MiniAppearanceContext.Provider>
    </XhThemeProvider>
  );
}

function LightPageAppearance({ children }: { children: ReactNode }) {
  const m = useDiscoverAppearance();
  return (
    <MiniAppearanceContext.Provider value={m}>
      {children}
    </MiniAppearanceContext.Provider>
  );
}

/** 路线卡:浅色照小程序手撕纸原稿；发现页深色照 11/16 深色稿(深灰撕纸、白字)。 */
export function DiscoverRouteCard({
  route,
  favorite,
  onPress,
  onCoverError,
}: {
  route: RouteItem;
  favorite?: CardFavorite;
  onPress: () => void;
  /** 封面仍加载失败:列表去重取签名(用 ui `useCoverRefresh` 防抖)。 */
  onCoverError?: (routeId: string) => void;
}) {
  const local = useContext(MiniAppearanceContext);
  const r = miniRoute(route);
  const stations = libList(
    route.nodes.map(n => n.title),
    4,
  );
  const shown = stations.length ? { ...r, tags: stations } : r;
  return (
    <View testID={`discover-route-${route.id}`}>
      {local?.isDark ? (
        <MiniRouteCard
          route={shown}
          onPress={onPress}
          favorite={favorite}
          tone="dark"
          onCoverError={onCoverError}
        />
      ) : (
        <LightRouteAppearance>
          <MiniRouteCard
            route={shown}
            onPress={onPress}
            favorite={favorite}
            onCoverError={onCoverError}
          />
        </LightRouteAppearance>
      )}
    </View>
  );
}

/** 店铺卡:可复用的 `TreasureShopCard`(照 Figma「发现-宝藏店铺」),浅色深色同一个组件。 */
export function DiscoverShopCard({
  shop,
  favorite,
  onPress,
  width,
  onCoverError,
}: {
  shop: ShopItem;
  favorite: CardFavorite;
  onPress: () => void;
  width: number;
  onCoverError?: (url: string) => void;
}) {
  return (
    <TreasureShopCard
      shop={miniShop(shop)}
      onCoverError={onCoverError}
      onPress={onPress}
      favorite={favorite}
      coverAspectRatio={330 / 152}
      style={[styles.shopCell, { width, minHeight: (width * 352) / 330 }]}
    />
  );
}

/** 宝藏机位卡:同宝藏店铺卡(`TreasureShopCard`),先用景区数据;读屏里的类别写「机位」。 */
export function DiscoverSpotCard({
  spot,
  favorite,
  onPress,
  width,
}: {
  spot: SpotItem;
  favorite: CardFavorite;
  onPress: () => void;
  width: number;
}) {
  return (
    <TreasureShopCard
      shop={miniSpot(spot)}
      kind="机位"
      onPress={onPress}
      favorite={favorite}
      coverAspectRatio={330 / 152}
      style={[styles.shopCell, { width }]}
    />
  );
}

export type BuddyFollow = {
  label: string;
  on: boolean;
  busy: boolean;
  onPress: () => void;
};

/**
 * 找晃友卡:浅色用设计库 BuddyProfileCard(深卡、头像 44、标签、签名),它右边的箭头只是装饰,关注是 huanger
 * 自己的功能,胶囊叠在卡片右上;深色用 MiniBuddyCard(同几何,自带关注胶囊)。
 */
export function DiscoverBuddyCard({
  id,
  name,
  avatarUrl,
  tags,
  bio,
  onPress,
  follow,
  testID,
}: {
  id: string;
  name: string;
  avatarUrl: string | null;
  tags: string[];
  bio: string | null;
  onPress: () => void;
  follow?: BuddyFollow;
  testID?: string;
}) {
  const m = useMini();
  if (m.isDark) {
    return (
      <MiniBuddyCard
        testID={testID}
        name={name}
        avatarUrl={avatarUrl}
        tags={tags}
        bio={bio}
        onPress={onPress}
        follow={follow}
      />
    );
  }
  return (
    <View testID={testID ? `${testID}-card` : undefined}>
      <BuddyProfileCard
        cardId={id}
        nickname={libText(name) ?? '晃友'}
        bio={libText(bio)}
        avatarUrl={libMedia(avatarUrl)}
        tags={libList(tags, 3)}
        showWorks={false}
        onOpen={onPress}
      />
      {libMedia(avatarUrl) ? null : (
        // 设计库卡片没头像时画灰色剪影;按定稿换成设计稿默认头像(和其它页同一套,按账号固定)
        <View pointerEvents="none" style={styles.buddyAvatar}>
          <DefaultAvatar size={44} seed={id} />
        </View>
      )}
      {follow ? (
        <Pressable
          testID={testID ? `${testID}-follow` : undefined}
          accessibilityRole="button"
          accessibilityLabel={follow.label}
          accessibilityState={{ selected: follow.on, busy: follow.busy }}
          disabled={follow.busy}
          onPress={follow.onPress}
          style={[
            styles.follow,
            follow.on
              ? { borderColor: m.home.buddyMuted }
              : { backgroundColor: m.color.brand, borderColor: m.color.brand },
            follow.busy && styles.dim,
          ]}
        >
          <Text
            style={[
              styles.followText,
              { color: follow.on ? m.home.buddyMuted : m.color.inverse },
            ]}
          >
            {follow.label}
          </Text>
        </Pressable>
      ) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  shopCell: { alignSelf: 'stretch' },
  buddyAvatar: {
    position: 'absolute',
    left: 12,
    top: 12,
    width: 44,
    height: 44,
    borderRadius: 22,
    overflow: 'hidden',
  },
  follow: {
    position: 'absolute',
    top: 19,
    right: 40,
    height: 28,
    minWidth: 56,
    paddingHorizontal: 12,
    borderRadius: 999,
    borderWidth: 1,
    alignItems: 'center',
    justifyContent: 'center',
  },
  followText: { fontSize: 12, lineHeight: 16, fontWeight: '600' },
  dim: { opacity: 0.5 },
});
