import React, { useMemo, useState } from 'react';
import { FlatList, Pressable, StyleSheet, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import {
  bizApi,
  errorText,
  initialError,
  initialLoading,
  Pager,
  usePagerState,
} from '../../api';
import type { FavoriteItem, FavoriteType, Page } from '../../api';
import { favoriteTarget, nav } from '../../nav';
import {
  ErrorState,
  LoadingState,
  NetImage,
  ShopCover,
  Spinner,
  XhIcon,
  XhRefreshControl,
  XhTopBar,
  toast,
} from '../../ui';
import { favoriteTime, useMini } from '../../ui/miniapp';
import type { Mini } from '../../ui/miniapp';

type Tab = 'Places' | 'Routes';
/** 原型「地点与路线分开显示」;小程序分「路线 / 店铺 / 摄影师」,huanger 的地点里含店铺、景区、酒店。 */
const TABS: ReadonlyArray<{ value: Tab; label: string }> = [
  { value: 'Places', label: '地点' },
  { value: 'Routes', label: '路线' },
];

const EMPTY: Record<Tab, { title: string; hint: string; explore: string }> = {
  Places: {
    title: '还没有收藏地点',
    hint: '遇到喜欢的小店，点亮收藏后就会出现在这里。',
    explore: '去发现地点',
  },
  Routes: {
    title: '还没有收藏路线',
    hint: '收藏心动路线，之后可以更快找到并查看行程。',
    explore: '去发现路线',
  },
};

export const FAVORITES_END = '已展示全部收藏';
export const FAVORITES_PRIVATE = '收藏只对你可见';

/** 地点页签依次翻的三种类型(同 `FavoritesState.PLACE_TYPES`)。 */
export const PLACE_TYPES: FavoriteType[] = ['SHOP', 'SCENIC', 'HOTEL'];

/** 地点的游标写成「类型:后端游标」,一种类型翻完接着下一种(同 `FavoritesState.decodePlaceCursor`)。 */
export function decodePlaceCursor(cursor: string | null): {
  type: FavoriteType;
  inner: string | null;
} {
  if (cursor == null) {
    return { type: PLACE_TYPES[0]!, inner: null };
  }
  const i = cursor.indexOf(':');
  const head = i < 0 ? cursor : cursor.slice(0, i);
  const type = (PLACE_TYPES as string[]).includes(head)
    ? (head as FavoriteType)
    : PLACE_TYPES[0]!;
  const inner = i < 0 ? '' : cursor.slice(i + 1);
  return { type, inner: inner || null };
}

export async function placesPage(
  cursor: string | null,
  limit: number,
): Promise<Page<FavoriteItem>> {
  const { type, inner } = decodePlaceCursor(cursor);
  const page = await bizApi.favorites(type, { cursor: inner, limit });
  const nextType = PLACE_TYPES[PLACE_TYPES.indexOf(type) + 1];
  const next = page.nextCursor
    ? `${type}:${page.nextCursor}`
    : nextType
    ? `${nextType}:`
    : null;
  return { items: page.items, nextCursor: next };
}

/** 封面右上角的类型小标(小程序 `favorite-card__type`)。 */
export const TYPE_LABEL: Record<FavoriteType, string> = {
  SHOP: '店铺',
  SCENIC: '景区',
  HOTEL: '酒店',
  ROUTE: '路线',
};

/**
 * 我的收藏(登记名 XhFavorites),照线上小程序 `subpackages/account/favorites/screen`:顶上等分页签(选中加粗、
 * 品牌色短下划线),双列卡(1:1 封面、右上类型小标、名字、实心心、收藏时间),末尾「已展示全部收藏」;
 * 空态心形图标、一句话、「去发现 ›」。心点了取消收藏(成功从列表拿掉并提示「已取消收藏」)。
 * 小程序顶上的搜索框原型里没有,不画;原型的「收藏只对你可见」写在末尾。
 */
export function FavoritesPage() {
  const m = useMini();
  const [tab, setTab] = useState<Tab>('Places');
  const places = useMemo(() => new Pager(placesPage), []);
  const routes = useMemo(
    () =>
      new Pager<FavoriteItem>((c, l) =>
        bizApi.favorites('ROUTE', { cursor: c, limit: l }),
      ),
    [],
  );
  const pager = tab === 'Places' ? places : routes;
  return (
    <View
      testID="favorites"
      style={[styles.fill, { backgroundColor: m.color.page }]}
    >
      <XhTopBar title="我的收藏" background={m.color.page} />
      <View
        style={[
          styles.tabs,
          { marginBottom: m.space.xl, marginTop: m.space.sm },
        ]}
      >
        {TABS.map(t => {
          const on = t.value === tab;
          return (
            <Pressable
              key={t.value}
              testID={`fav-tab-${t.value}`}
              accessibilityRole="tab"
              accessibilityState={{ selected: on }}
              onPress={() => setTab(t.value)}
              style={({ pressed }) => [
                styles.tab,
                { height: m.touch },
                pressed && styles.pressed,
              ]}
            >
              <Text
                style={[
                  styles.tabText,
                  on ? styles.tabOn : null,
                  { color: on ? m.color.text : m.color.secondary },
                ]}
              >
                {t.label}
              </Text>
              <View
                testID={on ? 'fav-tab-indicator' : undefined}
                style={[
                  styles.indicator,
                  on ? { backgroundColor: m.color.brand } : null,
                ]}
              />
            </Pressable>
          );
        })}
      </View>
      <FavoriteGrid key={tab} pager={pager} tab={tab} />
    </View>
  );
}

function FavoriteGrid({
  pager,
  tab,
}: {
  pager: Pager<FavoriteItem>;
  tab: Tab;
}) {
  const m = useMini();
  const insets = useSafeAreaInsets();
  const state = usePagerState(pager);
  React.useEffect(() => {
    if (state.items.length === 0 && !state.endReached && !state.error) {
      pager.loadMore();
    }
    // 只在换页签挂上时补取首页
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pager]);
  const remove = async (item: FavoriteItem) => {
    try {
      await bizApi.setFavorite(item.type, item.targetId, false);
      pager.remove(i => i.type === item.type && i.targetId === item.targetId);
      toast('已取消收藏');
    } catch (e) {
      toast(errorText(e));
    }
  };
  const empty = !state.loading && state.endReached && !state.items.length;
  const status = initialLoading(state) ? (
    <LoadingState />
  ) : initialError(state) ? (
    <ErrorState error={state.error} onRetry={() => pager.retry()} />
  ) : empty ? (
    <FavoriteEmpty m={m} tab={tab} />
  ) : null;
  return (
    <FlatList
      testID="fav-list"
      data={status ? [] : (state.items as FavoriteItem[])}
      keyExtractor={f => `${f.type}:${f.targetId}`}
      numColumns={2}
      columnWrapperStyle={{ gap: m.space.md }}
      ItemSeparatorComponent={RowGap}
      renderItem={({ item }) => (
        <FavoriteCard
          m={m}
          item={item}
          onPress={() => nav.open(favoriteTarget(item.type, item.targetId))}
          onRemove={() => remove(item)}
        />
      )}
      ListEmptyComponent={status}
      ListFooterComponent={
        status ? null : (
          <View style={[styles.center, { paddingTop: m.space.lg }]}>
            {state.error != null ? (
              <Pressable
                testID="pager-retry"
                accessibilityRole="button"
                onPress={() => pager.retry()}
                style={[styles.center, { minHeight: m.touch }]}
              >
                <Text style={[styles.caption, { color: m.color.brand }]}>
                  加载失败，点击重试
                </Text>
              </Pressable>
            ) : state.loading ? (
              <Spinner size="small" />
            ) : state.endReached ? (
              <Text style={[styles.caption, { color: m.color.muted }]}>
                {FAVORITES_END}
              </Text>
            ) : null}
            <Text
              style={[
                styles.caption,
                { color: m.color.muted, marginTop: m.space.xs },
              ]}
            >
              {FAVORITES_PRIVATE}
            </Text>
          </View>
        )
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
          paddingHorizontal: m.space.lg,
          paddingBottom: insets.bottom + m.space.xl,
        },
      ]}
    />
  );
}

function RowGap() {
  return <View style={styles.rowGap} />;
}

/** 一张收藏卡(小程序 `favorite-card`):8 内边距、卡片底、细边、16 圆角;1:1 封面 12 圆角。 */
function FavoriteCard({
  m,
  item,
  onPress,
  onRemove,
}: {
  m: Mini;
  item: FavoriteItem;
  onPress: () => void;
  onRemove: () => void;
}) {
  const title =
    item.title ?? (item.type === 'ROUTE' ? '未命名路线' : '收藏地点');
  const Cover = item.type === 'SHOP' ? ShopCover : NetImage;
  return (
    <Pressable
      testID={`fav-${item.type}-${item.targetId}`}
      accessibilityRole="button"
      accessibilityLabel={`打开${TYPE_LABEL[item.type]}${title}，已收藏`}
      onPress={onPress}
      style={({ pressed }) => [
        styles.card,
        {
          padding: m.space.sm,
          borderRadius: m.radius.lg,
          backgroundColor: m.color.surface,
          borderColor: m.color.border,
        },
        pressed && styles.cardPressed,
      ]}
    >
      <View style={styles.media}>
        <Cover
          url={item.coverUrl}
          radius={m.radius.md}
          style={StyleSheet.absoluteFill}
          accessibilityLabel={title}
        />
        {item.coverUrl || item.type === 'SHOP' ? null : (
          <View style={[StyleSheet.absoluteFill, styles.center]}>
            <XhIcon
              name={item.type === 'ROUTE' ? 'route' : 'pin'}
              size={24}
              color={m.color.brand}
            />
          </View>
        )}
        <View
          style={[
            styles.typeTag,
            { backgroundColor: m.color.scrim, borderRadius: m.radius.sm },
          ]}
        >
          <Text style={[styles.typeText, { color: m.color.inverse }]}>
            {TYPE_LABEL[item.type]}
          </Text>
        </View>
      </View>
      <View style={[styles.content, { marginTop: m.space.sm }]}>
        <Text
          numberOfLines={1}
          style={[styles.title, styles.fill, { color: m.color.text }]}
        >
          {title}
        </Text>
        <Pressable
          testID={`fav-remove-${item.targetId}`}
          accessibilityRole="button"
          accessibilityLabel={`取消收藏${title}`}
          hitSlop={12}
          onPress={onRemove}
          style={({ pressed }) => [styles.heart, pressed && styles.cardPressed]}
        >
          <XhIcon
            name="heart"
            color={m.color.brand}
            fill={m.color.brand}
            size={22}
          />
        </Pressable>
      </View>
      <Text
        numberOfLines={1}
        style={[styles.caption, styles.time, { color: m.color.muted }]}
      >
        {favoriteTime(item.createdAt)}
      </Text>
    </Pressable>
  );
}

/** 空态(小程序 `favorite-empty`):品牌色心、标题 14/22 500、说明 12/18 弱色、浅橙胶囊「去发现 ›」。 */
function FavoriteEmpty({ m, tab }: { m: Mini; tab: Tab }) {
  const e = EMPTY[tab];
  return (
    <View
      testID="empty-state"
      style={[
        styles.center,
        styles.emptyPad,
        { gap: m.space.sm, paddingHorizontal: m.space.lg },
      ]}
    >
      <XhIcon name="heart" size={24} color={m.color.brand} />
      <Text style={[styles.title, { color: m.color.text }]}>{e.title}</Text>
      <Text
        style={[styles.caption, styles.centerText, { color: m.color.muted }]}
      >
        {e.hint}
      </Text>
      <Pressable
        testID="fav-explore"
        accessibilityRole="button"
        accessibilityLabel={e.explore}
        onPress={() => nav.tab('Discover')}
        style={({ pressed }) => [
          styles.explore,
          {
            marginTop: m.space.md,
            minHeight: m.touch,
            paddingHorizontal: m.space.md,
            backgroundColor: m.color.accentSoft,
          },
          pressed && styles.cardPressed,
        ]}
      >
        <Text style={[styles.exploreText, { color: m.color.brand }]}>
          去发现
        </Text>
        <XhIcon name="chevron" size={16} color={m.color.brand} />
      </Pressable>
    </View>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1, minWidth: 0 },
  grow: { flexGrow: 1 },
  center: { alignItems: 'center', justifyContent: 'center' },
  centerText: { textAlign: 'center' },
  pressed: { opacity: 0.72 },
  cardPressed: { opacity: 0.72 },
  tabs: { flexDirection: 'row' },
  tab: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  tabText: { fontSize: 14, lineHeight: 22 },
  tabOn: { fontWeight: '600' },
  emptyPad: { paddingVertical: 32 },
  indicator: {
    position: 'absolute',
    bottom: 0,
    width: 24,
    height: 3,
    borderRadius: 999,
  },
  rowGap: { height: 20 },
  card: { flex: 1, maxWidth: '50%', borderWidth: 0.5, overflow: 'hidden' },
  media: { width: '100%', aspectRatio: 1 },
  typeTag: {
    position: 'absolute',
    top: 8,
    right: 8,
    minHeight: 20,
    paddingHorizontal: 8,
    justifyContent: 'center',
  },
  typeText: { fontSize: 12, lineHeight: 20, fontWeight: '500' },
  content: { flexDirection: 'row', alignItems: 'flex-end', gap: 4 },
  title: { fontSize: 14, lineHeight: 22, fontWeight: '500' },
  heart: {
    height: 22,
    width: 44,
    alignItems: 'flex-end',
    justifyContent: 'center',
  },
  caption: { fontSize: 12, lineHeight: 18 },
  time: { marginTop: 4, minHeight: 18 },
  explore: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    borderRadius: 999,
    minWidth: 76,
    justifyContent: 'center',
  },
  exploreText: { fontSize: 12, fontWeight: '500' },
});
