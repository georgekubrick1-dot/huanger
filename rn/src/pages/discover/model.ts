/**
 * 发现页的状态,照 Compose 的 `DiscoverState`(app/.../ui/biz/BizStates.kt):城市、搜索词、排序、四个页签,
 * 各页签一个分页;换城市、搜索词、排序时从第一页重来。不依赖 React,单测直接跑;页面用 ./useDiscover.ts。
 *
 * 和 Compose 一样,各分页在建好时都还没取:哪个页签显示了才取它的第一页(DiscoverPage 里)。
 * 「宝藏机位」(0.7.3.3)只有 RN 有,Compose 回退页和宿主的 `DiscoverTab` 枚举不加。
 */
import { Pager } from '../../api/paging';
import type { PageLoader } from '../../api/paging';
import type {
  City,
  GeoPoint,
  PlaceSort,
  RouteItem,
  RouteSort,
  ShopItem,
  SpotItem,
  UserItem,
} from '../../api/models';

/**
 * 四个页签。Shops / Routes / People 同 Compose `DiscoverTab`(BizNav.kt),值就是 Kotlin 枚举名(宿主传 tabRequest 时用);
 * Spots「宝藏机位」排第二,只在 RN,先用服务器的景区数据(`/v1/places/spots?type=scenic`)。
 */
export type DiscoverTab = 'Shops' | 'Spots' | 'Routes' | 'People';
export const DISCOVER_TABS: ReadonlyArray<{
  value: DiscoverTab;
  label: string;
}> = [
  { value: 'Shops', label: '宝藏店铺' },
  { value: 'Spots', label: '宝藏机位' },
  { value: 'Routes', label: '今日路线' },
  { value: 'People', label: '找晃友' },
];

/**
 * 今日路线的四个排序,照小程序搭子广场 `pages/route-square/filters.ts` 的 SORT_OPTIONS;
 * 标题、副文案照 `route-square/screen.wxml` 的 list-head。
 * 排序交给后端 `/v1/routes?sort=`(useDiscover 把 `routeSort` 带上)。
 */
export const ROUTE_SORTS: ReadonlyArray<{
  value: RouteSort;
  label: string;
  title: string;
  hint: string;
}> = [
  {
    value: 'recommended',
    label: '推荐',
    title: '为你推荐',
    hint: '发现适合当前筛选条件的旅行计划',
  },
  {
    value: 'latest',
    label: '最新发布',
    title: '新鲜发布',
    hint: '看看刚刚公开的新路线',
  },
  {
    value: 'departure',
    label: '即将出发',
    title: '近期出发',
    hint: '优先发现快要集合的队伍',
  },
  {
    value: 'popular',
    label: '人气最高',
    title: '人气同行',
    hint: '和更多同路人一起出发',
  },
];

export const isDiscoverTab = (v: unknown): v is DiscoverTab =>
  v === 'Shops' || v === 'Spots' || v === 'Routes' || v === 'People';

export type Filters = {
  readonly tab: DiscoverTab;
  readonly city: City | null;
  readonly query: string;
  readonly sort: PlaceSort;
  /** 今日路线的排序(推荐 / 最新发布 / 即将出发 / 人气最高),只影响路线页签。 */
  readonly routeSort: RouteSort;
  /** 「离我最近」定到的位置;定不到时排序保持原样。 */
  readonly at: GeoPoint | null;
  /** 宝藏机位的排序(同店铺四种),和店铺各记各的。 */
  readonly spotSort: PlaceSort;
  /** 宝藏机位「离我最近」定到的位置。 */
  readonly spotAt: GeoPoint | null;
};

/** 兜底城市:武汉。城市列表取不到、定不到位、也没记住上次选的时用它。 */
export const WUHAN: City = Object.freeze({ code: 'wuhan', name: '武汉' });

/** 城市还没定(取列表、读上次选的、定位)时 city 为 null,店铺和路线先不取。 */
export const initialFilters: Filters = Object.freeze({
  tab: 'Shops',
  city: null,
  query: '',
  sort: 'Recommend',
  routeSort: 'recommended',
  at: null,
  spotSort: 'Recommend',
  spotAt: null,
});

/** 离 at 最近的城市(按市中心直线距离);没有带中心点的城市为 null。 */
export function nearestCity(
  cities: readonly City[],
  at: GeoPoint,
): City | null {
  const rad = Math.PI / 180;
  let best: City | null = null;
  let bestD = Infinity;
  for (const c of cities) {
    if (!c.center) {
      continue;
    }
    const x =
      (c.center.lng - at.lng) * Math.cos(((c.center.lat + at.lat) / 2) * rad);
    const y = c.center.lat - at.lat;
    const d = x * x + y * y;
    if (d < bestD) {
      bestD = d;
      best = c;
    }
  }
  return best;
}

/** 发现页用到的数据来源(页面里接 bizApi、原生桥;单测里换假的)。 */
export type DiscoverSource = {
  shops: (
    f: Filters,
    cursor: string | null,
    limit: number,
  ) => Promise<{ items: ShopItem[]; nextCursor: string | null }>;
  /** 宝藏机位:先用服务器的景区列表。 */
  spots: (
    f: Filters,
    cursor: string | null,
    limit: number,
  ) => Promise<{ items: SpotItem[]; nextCursor: string | null }>;
  routes: (
    f: Filters,
    cursor: string | null,
    limit: number,
  ) => Promise<{
    items: RouteItem[];
    nextCursor: string | null;
    total?: number | null;
  }>;
  users: (
    f: Filters,
    cursor: string | null,
    limit: number,
  ) => Promise<{ items: UserItem[]; nextCursor: string | null }>;
  cities: () => Promise<City[]>;
  location: () => Promise<GeoPoint | null>;
  /** 用户上次自己选的城市 code(本机、按账号);没有为 null。 */
  savedCity?: () => Promise<string | null>;
  /** 记住用户这次选的城市。 */
  saveCity?: (code: string) => void;
  /** 一次性提示(Compose 的 notice → toast)。 */
  say: (text: string) => void;
};

export type DiscoverSnapshot = {
  readonly filters: Filters;
  readonly cities: readonly City[];
  /** 默认城市已经定下(filters.city 不为 null)。 */
  readonly cityReady: boolean;
  readonly shops: Pager<ShopItem>;
  readonly spots: Pager<SpotItem>;
  readonly routes: Pager<RouteItem>;
  readonly people: Pager<UserItem>;
};

/** 「离我最近」没定到位时的提示,同 Compose。 */
export const NO_LOCATION = '没有拿到位置，请在系统设置里允许定位后再试';

const sameCity = (a: City | null, b: City | null) =>
  a === b || (a != null && b != null && a.code === b.code && a.name === b.name);

export class DiscoverModel {
  private snap: DiscoverSnapshot;
  private listeners = new Set<() => void>();
  private readonly cache = new Map<string, Pager<unknown>>();
  /** 宿主最近一次要求切到的页签(会员中心「参加路线」「逛店」),同一个请求只认一次。 */
  lastTabRequest: string | null = null;
  /** 搜索框里还没提交的字(同 Compose 搜索框的 rememberSaveable,切走再回来还在)。 */
  draft = '';

  constructor(private readonly src: DiscoverSource) {
    this.snap = {
      filters: initialFilters,
      cities: [],
      cityReady: false,
      shops: this.newPager(src.shops, initialFilters),
      spots: this.newPager(src.spots, initialFilters),
      routes: this.newPager(src.routes, initialFilters),
      people: this.newPager(src.users, initialFilters),
    };
  }

  subscribe = (l: () => void): (() => void) => {
    this.listeners.add(l);
    return () => {
      this.listeners.delete(l);
    };
  };

  getSnapshot = (): DiscoverSnapshot => this.snap;

  get filters(): Filters {
    return this.snap.filters;
  }

  /**
   * 取已开放的城市并定默认城市:上次自己选的(还开着) → 定位最近的 → 武汉。
   * 列表取不到或为空时只有武汉。用户在这之前已经自己选过就不再改。
   */
  async loadCities(): Promise<void> {
    let cities = await this.src.cities().catch((): City[] => []);
    if (cities.length === 0) {
      cities = [WUHAN];
    }
    const find = (code: string | null | undefined) =>
      code ? cities.find(c => c.code === code) ?? null : null;
    const cur = this.snap.filters.city;
    let city = cur ? find(cur.code) : null;
    if (city == null) {
      city = find(await (this.src.savedCity?.() ?? null)?.catch(() => null));
    }
    if (city == null) {
      const at = await this.src.location().catch(() => null);
      city = at ? nearestCity(cities, at) : null;
    }
    // 定位、读记录期间用户自己选了城市:听用户的
    const picked = this.snap.filters.city;
    if (picked != null && picked !== cur && find(picked.code)) {
      city = picked;
    }
    city = city ?? find(WUHAN.code) ?? cities[0] ?? WUHAN;
    this.set({ cities, cityReady: true });
    this.applyCity(city);
  }

  selectTab(tab: DiscoverTab): void {
    if (this.snap.filters.tab !== tab) {
      this.setFilters({ tab });
    }
  }

  /** 用户在城市菜单里选:换城市并记住。 */
  selectCity(city: City | null): void {
    if (city != null) {
      this.src.saveCity?.(city.code);
    }
    this.applyCity(city);
  }

  private applyCity(city: City | null): void {
    if (sameCity(this.snap.filters.city, city)) {
      return;
    }
    const filters = { ...this.snap.filters, city };
    this.set({ filters, ...this.places(filters) });
  }

  /** 搜索框提交:各页签都按这个词重搜(找晃友搜昵称)。 */
  search(q: string): void {
    const query = q.trim();
    if (this.snap.filters.query === query) {
      return;
    }
    const filters = { ...this.snap.filters, query };
    this.set({
      filters,
      ...this.places(filters),
      people: this.newPager(this.src.users, filters),
    });
  }

  async selectSort(sort: PlaceSort): Promise<void> {
    if (this.snap.filters.sort === sort && sort !== 'Distance') {
      return;
    }
    const pending = this.placeAt(sort);
    // 不是「离我最近」不等待:换排序当下就生效
    const at = pending instanceof Promise ? await pending : pending;
    if (at !== undefined) {
      const filters: Filters = { ...this.snap.filters, sort, at };
      this.set({ filters, shops: this.newPager(this.src.shops, filters) });
    }
  }

  /** 宝藏机位换排序:只重取机位;「离我最近」同店铺,要先定到位。 */
  async selectSpotSort(spotSort: PlaceSort): Promise<void> {
    if (this.snap.filters.spotSort === spotSort && spotSort !== 'Distance') {
      return;
    }
    const pending = this.placeAt(spotSort);
    const spotAt = pending instanceof Promise ? await pending : pending;
    if (spotAt !== undefined) {
      const filters: Filters = { ...this.snap.filters, spotSort, spotAt };
      this.set({ filters, spots: this.newPager(this.src.spots, filters) });
    }
  }

  /** 今日路线换排序:只重取路线。 */
  selectRouteSort(routeSort: RouteSort): void {
    if (this.snap.filters.routeSort === routeSort) {
      return;
    }
    const filters = { ...this.snap.filters, routeSort };
    this.set({ filters, routes: this.newPager(this.src.routes, filters) });
  }

  /**
   * 排序要带的位置:不是「离我最近」直接为 null(不是 Promise,调用方不用等);
   * 定不到位提示并返回 undefined,排序保持原样(没有位置就排不出远近)。
   */
  private placeAt(
    sort: PlaceSort,
  ): GeoPoint | null | Promise<GeoPoint | undefined> {
    if (sort !== 'Distance') {
      return null;
    }
    return this.src
      .location()
      .catch(() => null)
      .then(at => {
        if (at == null) {
          this.src.say(NO_LOCATION);
          return undefined;
        }
        return at;
      });
  }

  private places(f: Filters) {
    return {
      shops: this.newPager(this.src.shops, f),
      spots: this.newPager(this.src.spots, f),
      routes: this.newPager(this.src.routes, f),
    };
  }

  private newPager<T>(
    load: (
      f: Filters,
      c: string | null,
      l: number,
    ) => Promise<{
      items: T[];
      nextCursor: string | null;
      total?: number | null;
    }>,
    f: Filters,
  ): Pager<T> {
    const kind =
      load === this.src.shops
        ? 'shops'
        : load === this.src.spots
        ? 'spots'
        : load === this.src.routes
        ? 'routes'
        : 'people';
    const key = JSON.stringify([
      kind,
      f.query,
      kind === 'people' ? null : f.city?.code,
      kind === 'shops'
        ? f.sort
        : kind === 'spots'
        ? f.spotSort
        : kind === 'routes'
        ? f.routeSort
        : null,
      kind === 'shops' ? f.at : kind === 'spots' ? f.spotAt : null,
    ]);
    const cached = this.cache.get(key) as Pager<T> | undefined;
    if (cached) {
      this.cache.delete(key);
      this.cache.set(key, cached as Pager<unknown>);
      return cached;
    }
    const loader: PageLoader<T> = (c, l) => load(f, c, l);
    const pager = new Pager(loader);
    this.cache.set(key, pager as Pager<unknown>);
    // 四个页签各一份,约留最近四组条件
    while (this.cache.size > 16) {
      this.cache.delete(this.cache.keys().next().value!);
    }
    return pager;
  }

  private setFilters(part: Partial<Filters>) {
    this.set({ filters: { ...this.snap.filters, ...part } });
  }

  private set(part: Partial<DiscoverSnapshot>) {
    this.snap = { ...this.snap, ...part };
    this.listeners.forEach(l => l());
  }
}
