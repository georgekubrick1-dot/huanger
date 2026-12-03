/**
 * 分页与一次性加载,语义照 Compose 的 `Pager` / `PageState` / `Loadable`(app/.../ui/biz/BizPaging.kt):
 *  - 游标分页:`loadMore` 取下一页(加载中、到底、出错、刷新中时不重复发),`retry` 清错再取,`refresh` 丢掉在途的那次从头取;
 *  - 后端统一 `{items, nextCursor}`,没有 nextCursor 就是到底了;团购另带 total、note(首页带回来,翻页不丢);
 *  - `update` / `remove` 本地改几条(关注、收藏之后不用整页重取)。
 * 不依赖 React,单测直接跑;页面用 `usePager` / `useLoadable`(./hooks.ts)。
 */
import { BizError, asBizError } from './errors';
import { DEFAULT_LIMIT } from './client';

/** 一页。 */
export type Page<T> = {
  items: T[];
  nextCursor: string | null;
  /** 团购:过滤前在售总数。 */
  total?: number | null;
  /** 团购:说明(如「价格以美团实时为准」)。 */
  note?: string | null;
};

/** 一个分页列表此刻的样子。 */
export type PageState<T> = {
  readonly items: readonly T[];
  /** 正在取首页或下一页。 */
  readonly loading: boolean;
  /** 下拉刷新中。 */
  readonly refreshing: boolean;
  /** 后端说没有下一页了。 */
  readonly endReached: boolean;
  /** 最近一次失败;retry 清掉。 */
  readonly error: BizError | null;
  readonly total: number | null;
  readonly note: string | null;
};

export const emptyPageState: PageState<never> = Object.freeze({
  items: [],
  loading: false,
  refreshing: false,
  endReached: false,
  error: null,
  total: null,
  note: null,
});

/** 首屏:还一条没有就在取。 */
export const initialLoading = (s: PageState<unknown>): boolean =>
  s.loading && s.items.length === 0;
/** 取完了且一条没有。 */
export const isEmpty = (s: PageState<unknown>): boolean =>
  s.endReached && s.items.length === 0 && s.error == null;
/** 首屏就失败了:整页显示出错和重试。 */
export const initialError = (s: PageState<unknown>): boolean =>
  s.error != null && s.items.length === 0;

export type PageLoader<T> = (
  cursor: string | null,
  limit: number,
) => Promise<Page<T>>;

const idOf = (x: unknown): unknown =>
  typeof x === 'object' && x !== null ? (x as { id?: unknown }).id : undefined;

/**
 * 接下一页时去掉已经有的条目(按 id)。后端多是偏移分页,翻页之间有新数据插到前面时,下一页开头会重复上一页最后几条,
 * 列表 key 重复会报错、还会显示两遍。没有 id 的条目照常接上。
 */
export function appendUnique<T>(have: readonly T[], next: readonly T[]): T[] {
  const seen = new Set(have.map(idOf).filter(id => id != null));
  return [
    ...have,
    ...next.filter(x => {
      const id = idOf(x);
      if (id == null) {
        return true;
      }
      if (seen.has(id)) {
        return false;
      }
      seen.add(id);
      return true;
    }),
  ];
}

export class Pager<T> {
  private _state: PageState<T> = emptyPageState;
  private cursor: string | null = null;
  /** 每发一次加一;回来的结果代数不对(被 refresh 取代了)就丢掉。 */
  private generation = 0;
  private retryReplace = false;
  /** 正在从头重取(refresh / revalidate / 重试首页)。 */
  private revalidating = false;
  /** 摆着的是本机缓存(prime),还没换成后端的。 */
  private primed = false;
  /** 后端已经回过一页(之后再到的缓存不摆,哪怕后端给的是空的)。 */
  private loaded = false;
  private listeners = new Set<() => void>();

  constructor(
    private readonly load: PageLoader<T>,
    readonly pageSize: number = DEFAULT_LIMIT,
  ) {}

  get state(): PageState<T> {
    return this._state;
  }

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };

  getState = (): PageState<T> => this._state;

  loadMore(): void {
    const s = this._state;
    if (
      s.loading ||
      s.endReached ||
      s.error != null ||
      s.refreshing ||
      this.revalidating ||
      this.primed
    ) {
      return;
    }
    this.fetch(false);
  }

  /**
   * 先摆上上次存下的第一页(本机缓存),等后端的第一页回来整页换掉。只在还一条没有时生效;
   * 摆上之后、真数据回来之前不往下翻(游标不是这份的)。
   */
  prime(items: readonly T[]): void {
    if (this.loaded || this._state.items.length > 0 || items.length === 0) {
      return;
    }
    this.primed = true;
    this.set({ ...this._state, items: [...items] });
  }

  retry(): void {
    if (this._state.loading) {
      return;
    }
    this.set({ ...this._state, error: null });
    this.fetch(this.retryReplace);
  }

  refresh(): void {
    this.generation++;
    this.set({ ...this._state, refreshing: true, loading: false, error: null });
    this.cursor = null;
    this.fetch(true);
  }

  /**
   * 后台重取第一页(先显示上次的、再换成新的):已有条目时不进刷新态、不清列表,取回来整页替换,失败留着旧的只记错误;
   * 还一条没有就照常取首页(上次取完是空的也后台重取一次)。已经在后台重取时不再发一次;`force` 时作废在途的那次重发
   * (宿主报数据变了,在途那次可能是变之前的)。
   */
  revalidate(force = false): void {
    const s = this._state;
    if (s.items.length === 0 && !(s.endReached && s.error == null)) {
      if (s.error != null) {
        this.retry();
      } else if (force && s.loading) {
        this.cursor = null;
        this.fetch(false);
      } else {
        this.loadMore();
      }
      return;
    }
    if ((this.revalidating && !force) || s.refreshing) {
      return;
    }
    this.cursor = null;
    this.fetch(true);
  }

  /** 本地改一条。 */
  update(transform: (item: T) => T): void {
    this.set({ ...this._state, items: this._state.items.map(transform) });
  }

  /** 本地拿掉几条。 */
  remove(predicate: (item: T) => boolean): void {
    this.set({
      ...this._state,
      items: this._state.items.filter(i => !predicate(i)),
    });
  }

  private set(next: PageState<T>) {
    this._state = next;
    this.listeners.forEach(l => l());
  }

  private fetch(replace: boolean) {
    this.retryReplace = replace;
    this.revalidating = replace;
    const from = replace ? null : this.cursor;
    const gen = ++this.generation;
    this.set({ ...this._state, loading: !replace, error: null });
    this.load(from, this.pageSize).then(
      page => {
        if (gen !== this.generation) {
          return;
        }
        this.revalidating = false;
        this.cursor = page.nextCursor ?? null;
        const s = this._state;
        // 第一页(没有游标)回来时摆着的缓存整页换掉
        const whole = replace || (from == null && this.primed);
        this.primed = false;
        this.loaded = true;
        this.set({
          items: whole ? page.items : appendUnique(s.items, page.items),
          loading: false,
          refreshing: false,
          endReached: page.nextCursor == null,
          error: null,
          total: page.total ?? (whole ? null : s.total),
          note: page.note ?? (whole ? null : s.note),
        });
      },
      e => {
        if (gen !== this.generation) {
          return;
        }
        this.revalidating = false;
        this.set({
          ...this._state,
          loading: false,
          refreshing: false,
          error: asBizError(e),
        });
      },
    );
  }
}

/** 一次性取一份数据(详情页、不分页的列表)。 */
export type Loadable<T> =
  | { readonly kind: 'loading' }
  | { readonly kind: 'ready'; readonly value: T }
  | { readonly kind: 'failed'; readonly error: BizError };

export const loading: Loadable<never> = Object.freeze({ kind: 'loading' });
export const ready = <T>(value: T): Loadable<T> => ({ kind: 'ready', value });
export const failed = (e: unknown): Loadable<never> => ({
  kind: 'failed',
  error: asBizError(e),
});

/** 跑一份加载,结果写成 Loadable。 */
export async function settle<T>(p: Promise<T>): Promise<Loadable<T>> {
  try {
    return ready(await p);
  } catch (e) {
    return failed(e);
  }
}
