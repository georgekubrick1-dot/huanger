import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  View,
  useWindowDimensions,
} from 'react-native';
import { bizApi, errorText, usePagerState, PLACE_SORTS } from '../../api';
import type {
  City,
  Pager,
  RouteItem,
  ShopItem,
  SpotItem,
  UserItem,
} from '../../api';
import { followLabel } from '../../biz/copy';
import { levelLabel } from '../../biz/levelLabel';
import { nav, bizPage } from '../../nav';
import { LoadingState, XhIcon, XhPagedList, toast, useMini } from '../../ui';
import { TabBackdrop, tabPageColor } from '../../ui/TabBackdrop';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { MiniAppearanceContext } from '../../ui/miniapp';
import { useDiscoverAppearance } from './appearance';
import { CompactBuddyCard as DiscoverBuddyCard } from './CompactBuddyCard';
import type { Mini } from '../../ui';
import { CityPicker } from './CityPicker';
import { DISCOVER_TABS, ROUTE_SORTS, WUHAN } from './model';
import type { DiscoverModel, DiscoverSource, Filters } from './model';
import {
  DiscoverRouteCard,
  DiscoverShopCard,
  DiscoverSpotCard,
  useCardFavorites,
  useRouteCoverRefresh,
} from './libCards';
import { useDiscover } from './useDiscover';

export type DiscoverProps = {
  /** 兼容宿主属性；发现缓存跟账号会话，不跟此临时标识失效。 */
  host?: string | null;
  /** 宿主要求切到的页签,`<Shops|Spots|Routes|People>#<序号>`(会员中心「参加路线」「逛店」),同一个只认一次。 */
  tabRequest?: string | null;
  /** 单测里换数据来源。 */
  source?: DiscoverSource;
};

/**
 * 景区 / 酒店 / 精选榜单入口这一版先不显示(用户拍板);页面、路由、入口代码都留着,改回 true 就恢复。
 */
export const SHOW_PLACE_ENTRIES = false;

/** 小程序首页店铺网格:两列,列宽最多 165(`--jy-scene-home-shop-width` 330rpx),列距 10。 */
const SHOP_GAP = 10;
const SHOP_MAX = 165;
/**
 * 店铺网格列数与列宽:窄屏(手机竖屏)同小程序两列、列宽最多 165;宽屏(平板、折叠屏展开、横屏)
 * 按每列 165 放下几列就放几列,列宽平分铺满,不在右边留大片空白。
 */
export function shopGrid(width: number): { columns: number; cell: number } {
  const inner = width - INSET * 2;
  const columns = Math.max(
    2,
    Math.floor((inner + SHOP_GAP) / (SHOP_MAX + SHOP_GAP)),
  );
  const fit = (inner - SHOP_GAP * (columns - 1)) / columns;
  return { columns, cell: fit };
}

/** 路线卡、晃友卡在手机上是整行宽;宽屏时每列不超过这个宽度(大屏手机竖屏的整行宽),多放几列。 */
const WIDE_CARD_MAX = 420;

/** 单列卡片(路线、晃友)在当前宽度下放几列:手机竖屏 1 列,宽屏按每列最多 420 多放。 */
export function cardColumns(width: number): number {
  const inner = width - INSET * 2;
  return Math.max(
    1,
    Math.ceil((inner + SHOP_GAP) / (WIDE_CARD_MAX + SHOP_GAP)),
  );
}

/** 多列时每格的固定宽度:最后一行不满时卡片也不被拉宽。 */
export function cardCell(width: number, columns: number): number {
  return (width - INSET * 2 - SHOP_GAP * (columns - 1)) / columns;
}

/** 分区左右 16、分区标题上下各 10(`--jy-scene-home-landing-*`)。 */
const INSET = 16;

/**
 * 找晃友搜索占位字。稿子是「搜名字或兴趣，遇见合拍的人」，但 `/v1/social/users` 只按昵称匹配，
 * 不写「兴趣」，免得搜兴趣词搜不到人。
 */
export const PEOPLE_SEARCH_HINT = '搜名字，遇见合拍的人';

/** 宝藏机位搜索占位字;机位先用景区数据,按景区名、地址匹配。 */
export const SPOT_SEARCH_HINT = '搜景点、地标或街区';

/** 今日路线搜索占位字(11/16 深色稿 15)；路线搜索按标题、城市、站点匹配。 */
export const ROUTE_SEARCH_HINT = '搜路线或目的地，一起出发';

/** 发现局部外观按 Figma 09/10；保留各分类各自的数据、排序与导航行为。 */
export function DiscoverPage({ host, tabRequest, source }: DiscoverProps) {
  const { model, snap, me } = useDiscover(host, tabRequest, source);
  const m = useDiscoverAppearance();
  const insets = useSafeAreaInsets();
  const f = snap.filters;
  return (
    <MiniAppearanceContext.Provider value={m}>
      <View
        testID="discover-screen"
        style={[styles.fill, { backgroundColor: tabPageColor(m.isDark) }]}
      >
        {/* 发现、安排、晃友同一张窗影图(0.6.18.4) */}
        <TabBackdrop testID="discover-backdrop" />
        <View
          testID="discover"
          style={[styles.fill, { paddingTop: insets.top }]}
        >
          <DiscoverHead model={model} filters={f} cities={snap.cities} m={m} />
          {f.tab !== 'People' && !snap.cityReady ? (
            // 默认城市还在定(城市列表、上次选的、定位):先不取店铺和路线,免得先按武汉取一遍又换
            <LoadingState style={styles.fill} />
          ) : f.tab === 'Shops' ? (
            <ShopsTab
              key="shops"
              model={model}
              filters={f}
              pager={snap.shops}
            />
          ) : f.tab === 'Spots' ? (
            <SpotsTab
              key="spots"
              model={model}
              filters={f}
              pager={snap.spots}
            />
          ) : f.tab === 'Routes' ? (
            <RoutesTab
              key="routes"
              model={model}
              filters={f}
              pager={snap.routes}
            />
          ) : (
            <PeopleTab key="people" pager={snap.people} me={me} />
          )}
        </View>
      </View>
    </MiniAppearanceContext.Provider>
  );
}

/** 搜索在左、城市在右；安全区由页面负责，不额外画「发现」标题。 */
function DiscoverHead({
  model,
  filters,
  cities,
  m,
}: {
  model: DiscoverModel;
  filters: Filters;
  cities: readonly City[];
  m: Mini;
}) {
  const [text, setText] = useState(() => model.draft || filters.query);
  const [pick, setPick] = useState(false);
  const change = (v: string) => {
    setText(v);
    model.draft = v;
  };
  const cityName = filters.city?.name ?? (cities.length ? '' : WUHAN.name);
  return (
    <View testID="discover-head">
      <View style={[styles.head, styles.searchRow]}>
        <Pressable
          testID="discover-city"
          accessibilityRole="button"
          accessibilityLabel={`城市：${cityName}`}
          onPress={() => setPick(true)}
          // 搜索框按回车后 Android 会把焦点交给下一个可聚焦的控件并画灰色焦点底;城市按钮不参与键盘焦点
          focusable={false}
          hitSlop={8}
          style={({ pressed }) => [styles.city, pressed && styles.pressed]}
        >
          <Text
            numberOfLines={1}
            style={[styles.cityText, { color: m.color.secondary }]}
          >
            {cityName}
          </Text>
          <View style={styles.cityChevron}>
            <XhIcon name="chevron" size={12} color={m.color.secondary} />
          </View>
        </Pressable>
        <View
          testID="discover-search"
          style={[
            styles.search,
            {
              backgroundColor: m.home.searchField,
              borderColor: m.color.surface,
            },
          ]}
        >
          <XhIcon name="search" size={18} color={m.color.secondary} />
          <TextInput
            testID="discover-search-input"
            value={text}
            onChangeText={change}
            placeholder={
              filters.tab === 'People'
                ? PEOPLE_SEARCH_HINT
                : filters.tab === 'Routes'
                ? ROUTE_SEARCH_HINT
                : filters.tab === 'Spots'
                ? SPOT_SEARCH_HINT
                : '搜店名、美食或街区'
            }
            placeholderTextColor={m.color.muted}
            selectionColor={m.color.brand}
            cursorColor={m.color.brand}
            returnKeyType="search"
            submitBehavior="blurAndSubmit"
            onSubmitEditing={() => model.search(text)}
            style={[styles.input, { color: m.home.ink }]}
          />
          {text.length > 0 ? (
            <Pressable
              testID="discover-search-clear"
              accessibilityRole="button"
              accessibilityLabel="清空"
              hitSlop={10}
              onPress={() => {
                change('');
                model.search('');
              }}
            >
              <XhIcon name="close" size={14} color={m.color.secondary} />
            </Pressable>
          ) : null}
        </View>
      </View>
      <View style={styles.tabs}>
        {DISCOVER_TABS.map(tab => (
          <Pressable
            key={tab.value}
            testID={`discover-tab-${tab.value}`}
            accessibilityRole="tab"
            accessibilityState={{ selected: filters.tab === tab.value }}
            onPress={() => model.selectTab(tab.value)}
            style={styles.mainTab}
          >
            <Text
              style={[
                styles.mainTabText,
                filters.tab === tab.value && styles.sortTextOn,
                {
                  color:
                    filters.tab === tab.value
                      ? m.color.brand
                      : m.color.secondary,
                },
              ]}
            >
              {tab.label}
            </Text>
            {filters.tab === tab.value ? (
              <View
                style={[
                  styles.mainUnderline,
                  { backgroundColor: m.color.brand },
                ]}
              />
            ) : null}
          </Pressable>
        ))}
      </View>
      {/* 列已开放的城市(GET /v1/cities,顺序照接口),当前城市高亮;不再有「全部城市」 */}
      <CityPicker
        open={pick}
        onClose={() => setPick(false)}
        cities={cities}
        current={filters.city?.code}
        onPick={city => model.selectCity(city)}
      />
    </View>
  );
}

/**
 * 页签显示出来时,列表还空就取第一页(同 Compose 的 PagerEffects:一条没有时 nearEnd 为真)。
 * 切回来时已经有的就不再多取一页。
 */
function useFirstPage<T>(pager: Pager<T>) {
  useEffect(() => {
    if (pager.state.items.length === 0) {
      pager.loadMore();
    }
  }, [pager]);
  return usePagerState(pager);
}

/** 店铺与路线共用09/10筛选胶囊外观；仅换样式，不改变已有排序项与事件。 */
function SortTabs<T extends string>({
  items,
  value,
  onChange,
  testID,
  m,
}: {
  items: ReadonlyArray<{ value: T; label: string }>;
  value: T;
  onChange: (v: T) => void;
  testID: string;
  m: Mini;
}) {
  return (
    <View style={styles.sortRow} testID={`${testID}s`}>
      {items.map(s => {
        const on = value === s.value;
        return (
          <Pressable
            key={s.value}
            testID={`${testID}-${s.value}`}
            accessibilityRole="tab"
            accessibilityState={{ selected: on }}
            accessibilityLabel={`按${s.label}排序`}
            onPress={() => onChange(s.value)}
            style={({ pressed }) => [
              styles.sort,
              on && { backgroundColor: m.color.accentSoft },
              pressed && styles.pressed,
            ]}
          >
            <Text
              style={[
                styles.sortText,
                on && styles.sortTextOn,
                {
                  color: on
                    ? m.color.brand
                    : m.isDark
                    ? m.color.text
                    : m.color.secondary,
                },
              ]}
            >
              {s.label}
            </Text>
          </Pressable>
        );
      })}
    </View>
  );
}

function ShopsTab({
  model,
  filters,
  pager,
}: {
  model: DiscoverModel;
  filters: Filters;
  pager: Pager<ShopItem>;
}) {
  const m = useMini();
  const state = useFirstPage(pager);
  const favs = useCardFavorites(
    'SHOP',
    state.items.map(x => x.id),
  );
  const { width } = useWindowDimensions();
  const { columns, cell } = shopGrid(width);
  const entries = [
    {
      id: 'discover-scenic',
      label: '景区',
      open: () => nav.open(bizPage.spots('Scenic')),
    },
    {
      id: 'discover-hotel',
      label: '酒店',
      open: () => nav.open(bizPage.spots('Hotel')),
    },
    {
      id: 'discover-curations',
      label: '精选榜单',
      open: () => nav.open(bizPage.curations(filters.city?.code)),
    },
  ];
  const header = (
    <View style={styles.shopHeader}>
      {SHOW_PLACE_ENTRIES ? (
        <ScrollView
          horizontal
          showsHorizontalScrollIndicator={false}
          contentContainerStyle={styles.chipRow}
          testID="discover-entries"
        >
          {entries.map(e => (
            <Pressable
              key={e.id}
              testID={e.id}
              accessibilityRole="button"
              accessibilityLabel={e.label}
              onPress={e.open}
              style={({ pressed }) => [
                styles.chip,
                {
                  backgroundColor: m.color.surface,
                  borderColor: m.color.border,
                },
                pressed && styles.pressed,
              ]}
            >
              <Text style={[styles.chipText, { color: m.color.text }]}>
                {e.label}
              </Text>
            </Pressable>
          ))}
        </ScrollView>
      ) : null}
      <SortTabs
        items={PLACE_SORTS}
        value={filters.sort}
        onChange={v => {
          model.selectSort(v);
        }}
        testID="discover-sort"
        m={m}
      />
    </View>
  );
  return (
    <XhPagedList
      testID="discover-shops"
      pager={pager}
      state={state}
      columns={columns}
      rowJustify={columns > 2 ? 'space-evenly' : 'center'}
      rememberScroll
      header={header}
      background="transparent"
      keyOf={s => s.id}
      renderItem={({ item }) => (
        <DiscoverShopCard
          shop={item}
          favorite={favs.of(item.id, item.name, item.coverUrl)}
          onPress={() => nav.open(bizPage.shop(item.id))}
          width={cell}
        />
      )}
      emptyText="当前城市暂无店铺"
      endText="已经看完当前城市的店铺"
      contentStyle={[styles.noGap, { paddingHorizontal: INSET }]}
    />
  );
}

/**
 * 宝藏机位(排第二):先用服务器的景区数据(`/v1/places/spots?type=scenic`,跟着城市、搜索词),
 * 卡片、双列网格、四种排序同宝藏店铺;点卡进景区详情,收藏记成景区。
 */
function SpotsTab({
  model,
  filters,
  pager,
}: {
  model: DiscoverModel;
  filters: Filters;
  pager: Pager<SpotItem>;
}) {
  const m = useMini();
  const state = useFirstPage(pager);
  const favs = useCardFavorites(
    'SCENIC',
    state.items.map(x => x.id),
  );
  const { width } = useWindowDimensions();
  const { columns, cell } = shopGrid(width);
  return (
    <XhPagedList
      testID="discover-spots"
      pager={pager}
      state={state}
      columns={columns}
      rowJustify={columns > 2 ? 'space-evenly' : 'center'}
      rememberScroll
      header={
        <SortTabs
          items={PLACE_SORTS}
          value={filters.spotSort}
          onChange={v => {
            model.selectSpotSort(v);
          }}
          testID="discover-spot-sort"
          m={m}
        />
      }
      background="transparent"
      keyOf={s => s.id}
      renderItem={({ item }) => (
        <DiscoverSpotCard
          spot={item}
          favorite={favs.of(item.id, item.name, item.coverUrl)}
          onPress={() => nav.open(bizPage.spot(item.type, item.id))}
          width={cell}
        />
      )}
      emptyText="当前城市暂无机位"
      endText="已经看完当前城市的机位"
      contentStyle={[styles.noGap, { paddingHorizontal: INSET }]}
    />
  );
}

/**
 * 今日路线的排序页签:推荐 / 最新发布 / 即将出发 / 人气最高,后端 `/v1/routes?sort=` 排好。
 * 11/16 深色稿(15 · 发现－今日路线)排序下面直接接卡片，不再画「为你推荐 / N 条」列表头。
 * 筛选胶囊(全部 / 城市 / 日期 / 时长 / 玩法主题)用户拍板不加。
 */
function RouteListHead({
  model,
  filters,
}: {
  model: DiscoverModel;
  filters: Filters;
}) {
  const m = useMini();
  return (
    <SortTabs
      items={ROUTE_SORTS}
      value={filters.routeSort}
      onChange={v => model.selectRouteSort(v)}
      testID="discover-route-sort"
      m={m}
    />
  );
}

/** 今日路线为空时的入口(需求 27):回晃儿,把这句话填进输入框。 */
export const ASK_ROUTE_LABEL = '让晃儿帮你排一条';
export const ASK_ROUTE_TEXT = '帮我排一条今天能去的路线';

function RoutesTab({
  model,
  filters,
  pager,
}: {
  model: DiscoverModel;
  filters: Filters;
  pager: Pager<RouteItem>;
}) {
  const state = useFirstPage(pager);
  const onCoverError = useRouteCoverRefresh(pager);
  const favs = useCardFavorites(
    'ROUTE',
    state.items.map(x => x.id),
  );
  const winWidth = useWindowDimensions().width;
  const cols = cardColumns(winWidth);
  const cellStyle = { width: cardCell(winWidth, cols) };
  return (
    <XhPagedList
      testID="discover-routes"
      pager={pager}
      state={state}
      columns={cols}
      rowJustify="space-evenly"
      refreshable={false}
      header={<RouteListHead model={model} filters={filters} />}
      background="transparent"
      keyOf={r => r.id}
      renderItem={({ item, index }) => (
        <View
          style={
            cols > 1
              ? cellStyle
              : [
                  // 小程序首页路线卡左右各留 32rpx(按屏宽换算)
                  { marginHorizontal: (winWidth * 32) / 750 - INSET },
                  // 小程序首页 .home-route-list gap：--jy-scene-home-landing-route-list-gap 20rpx
                  index > 0 && { marginTop: (winWidth * 20) / 750 },
                ]
          }
        >
          <DiscoverRouteCard
            route={item}
            favorite={favs.of(item.id, item.title, item.coverUrl)}
            onPress={() => nav.open(bizPage.route(item.id))}
            onCoverError={onCoverError}
          />
        </View>
      )}
      emptyText="暂时没有正在招募的路线"
      emptyAction={{
        testID: 'discover-routes-ask',
        label: ASK_ROUTE_LABEL,
        onPress: () => nav.askHuanger(ASK_ROUTE_TEXT),
      }}
      contentStyle={[{ paddingHorizontal: INSET }, cols > 1 && styles.noGap]}
    />
  );
}

/**
 * 找晃友:组件库找晃友卡,右边的箭头换成关注胶囊;关注先改界面、失败改回来并提示原因;请求在途时不重复点
 * (同 Compose `FollowRows`)。自己那张没有关注按钮。
 */
export function buddyLayout(width: number) {
  const columns = cardColumns(width);
  const designWidth = Math.min(452, (width - 10 * (columns - 1)) / columns);
  const scale = designWidth / 375;
  return {
    columns,
    scale,
    inset: 16 * scale,
    cell: (width - 32 * scale - 10 * (columns - 1)) / columns,
  };
}

function PeopleTab({
  pager,
  me,
}: {
  pager: Pager<UserItem>;
  me: string | null;
}) {
  const m = useMini();
  const state = useFirstPage(pager);
  const toggle = useFollowToggle(pager, me);
  const winWidth = useWindowDimensions().width;
  const { columns: cols, scale, inset, cell } = buddyLayout(winWidth);
  const cellStyle = { width: cell };
  return (
    <XhPagedList
      testID="discover-people"
      pager={pager}
      state={state}
      columns={cols}
      rowJustify="space-evenly"
      refreshable={false}
      header={
        <View style={{ marginHorizontal: INSET - inset }}>
          <SortTabs
            items={[{ value: 'Recommend', label: '推荐' }]}
            value="Recommend"
            onChange={() => {}}
            testID="discover-people-sort"
            m={m}
          />
        </View>
      }
      background="transparent"
      keyOf={u => u.accountId}
      renderItem={({ item, index }) => (
        <View
          style={[
            cols > 1 && cellStyle,
            index >= cols && { marginTop: 12 * scale },
          ]}
        >
          <DiscoverBuddyCard
            scale={scale}
            id={item.accountId}
            testID={`discover-user-${item.accountId}`}
            name={item.displayName}
            avatarUrl={item.avatarUrl}
            tags={item.level != null ? [levelLabel(item.level)] : []}
            bio={item.signature}
            onPress={() => nav.open(bizPage.user(item.accountId))}
            follow={
              item.accountId !== me
                ? {
                    label: followLabel(item.relation),
                    on: item.relation.following,
                    busy: toggle.busy.has(item.accountId),
                    onPress: () => toggle.run(item),
                  }
                : undefined
            }
          />
        </View>
      )}
      emptyText="没有找到晃友"
      contentStyle={[{ paddingHorizontal: inset }, cols > 1 && styles.noGap]}
    />
  );
}

export function useFollowToggle(pager: Pager<UserItem>, me: string | null) {
  const inFlight = useRef(new Set<string>());
  const [busy, setBusy] = useState<ReadonlySet<string>>(() => new Set());
  const sync = () => setBusy(new Set(inFlight.current));
  const run = useCallback(
    (u: UserItem) => {
      const id = u.accountId;
      if (inFlight.current.has(id) || id === me) {
        return;
      }
      const target = !u.relation.following;
      const apply = (following: boolean) =>
        pager.update(it =>
          it.accountId === id
            ? { ...it, relation: { ...it.relation, following } }
            : it,
        );
      apply(target);
      inFlight.current.add(id);
      sync();
      (target ? bizApi.follow(id) : bizApi.unfollow(id))
        .catch(e => {
          apply(!target);
          toast(errorText(e));
        })
        .finally(() => {
          inFlight.current.delete(id);
          sync();
        });
    },
    [pager, me],
  );
  return { run, busy };
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  pressed: { opacity: 0.72 },
  head: { paddingHorizontal: INSET },
  // Figma 09/10：搜索在左，城市在右；44pt 触控行中居中39pt搜索胶囊。
  searchRow: {
    flexDirection: 'row-reverse',
    alignItems: 'center',
    gap: 8,
    paddingTop: 16,
  },
  city: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    minHeight: 44,
    maxWidth: 96,
  },
  cityText: { fontSize: 12, lineHeight: 18, fontWeight: '400', flexShrink: 1 },
  cityChevron: { transform: [{ rotate: '90deg' }] },
  search: {
    borderWidth: 1,
    flex: 1,
    height: 39,
    borderRadius: 999,
    paddingHorizontal: 16,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
  },
  input: {
    flex: 1,
    fontSize: 13,
    paddingVertical: 0,
    paddingHorizontal: 0,
  },
  tabs: {
    marginTop: 12,
    marginHorizontal: INSET,
    flexDirection: 'row',
    height: 56,
  },
  mainTab: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  // 11/16 导出稿：主 tab 都是 14/20 半粗，选中只换品牌色(加了「宝藏机位」后四个平分)。
  mainTabText: { fontSize: 14, lineHeight: 20, fontWeight: '600' },
  mainUnderline: {
    position: 'absolute',
    bottom: 4,
    width: 16,
    height: 2,
    borderRadius: 999,
  },
  chipRow: { gap: 4, paddingTop: 8 },
  chip: {
    height: 36,
    paddingHorizontal: 8,
    borderRadius: 10,
    borderWidth: 0.5,
    alignItems: 'center',
    justifyContent: 'center',
  },
  chipText: { fontSize: 12, lineHeight: 18, fontWeight: '600' },
  // 09/10 通用筛选胶囊；排序项目与回调不变。
  sortRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
    paddingVertical: 18,
  },
  sort: {
    minHeight: 32,
    paddingHorizontal: 12,
    borderRadius: 999,
    justifyContent: 'center',
    alignItems: 'center',
  },
  // 11/16 深色稿 15：排序字 13 半粗；深色下没选中的用正文色(浅色仍照 09/10 用次要色)。
  sortText: { fontSize: 13, lineHeight: 18, fontWeight: '600' },
  sortTextOn: { fontWeight: '600' },
  // 搭子广场 route-list gap 12rpx
  // 搭子广场 route-list 左右各外扩 8(list-inline-outset 16rpx):卡片离屏幕边 8,不是列表内距 16
  buddyGap: { marginTop: 12 },
  peopleTop: { height: 8 },
  // 行距只用 XhPagedList 双列的 10 分隔(小程序 `--jy-scene-home-shop-gap`),不再叠内容区的 gap
  shopHeader: { paddingBottom: 0 },
  noGap: { gap: 0 },
});
