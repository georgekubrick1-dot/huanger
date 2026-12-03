import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import type { DependencyList } from 'react';
import { Pager, loading, ready, settle } from './paging';
import { cacheOwner, peekCached, readCached, writeCached } from './loadCache';
import type { Loadable, PageLoader, PageState } from './paging';

/**
 * 一个分页列表:依赖变了(换城市、搜索词、排序)就建新的 Pager 从第一页重来,第一次挂上先取首页(同 PagerEffects)。
 * 列表滑到底的预取交给 `XhPagedList`。
 *
 *   const { pager, state } = usePager((c, l) => bizApi.shops({ city, cursor: c, limit: l }), [city]);
 */
export function usePager<T>(
  load: PageLoader<T>,
  deps: DependencyList,
  pageSize?: number,
  cache?: LoadCacheOptions,
): { pager: Pager<T>; state: PageState<T> } {
  const key = cache?.key ?? null;
  const persist = cache?.persist === true;
  const pager = useMemo(() => {
    const from = cacheOwner();
    const p = new Pager<T>(
      key == null
        ? load
        : (cursor, limit) =>
            load(cursor, limit).then(page => {
              // 第一页记下来,下次进来先摆上(Pager.prime),后端第一页回来整页换掉
              if (cursor == null) {
                writeCached(key, page.items, persist, from);
              }
              return page;
            }),
      pageSize,
    );
    if (key != null) {
      const hit = peekCached<T[]>(key);
      if (hit !== undefined) {
        p.prime(hit);
      }
    }
    return p;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [...deps, key, persist]);
  const state = useSyncExternalStore(pager.subscribe, pager.getState);
  useEffect(() => {
    if (key != null && pager.state.items.length === 0) {
      readCached<T[]>(key, persist).then(v => {
        if (v !== undefined && Array.isArray(v)) {
          pager.prime(v);
        }
      });
    }
    pager.loadMore();
    if (pager.state.items.length > 0 && !pager.state.loading) {
      // 摆着内存里的缓存:loadMore 不翻页,这里取第一页换掉
      pager.revalidate();
    }
  }, [pager, key, persist]);
  return { pager, state };
}

/** 订阅一个已有的 Pager(状态放在页面外、或几个页签各一个时)。 */
export function usePagerState<T>(pager: Pager<T>): PageState<T> {
  return useSyncExternalStore(pager.subscribe, pager.getState);
}

/** `useLoadable` 的缓存选项。 */
export type LoadCacheOptions = {
  /**
   * 缓存键(依赖变了键也要跟着变,如 `route:${id}`):有了它,进页面先摆上次取到的(内存或本机缓存),后台静默重取,
   * 回来整份换掉;重取失败留着摆着的,不出错页。没有缓存时照旧从加载中开始。
   */
  key: string;
  /** 也存到本机(App 重开后还有;按账号分,退出登录清空)。键须是小写字母、数字、`-`。 */
  persist?: boolean;
};

type Slot<T> = { key: string | null; value: Loadable<T> };

/**
 * 一次性加载:挂上和依赖变化时取一次;`reload` 重取(出错页的「重新加载」)。卸载后回来的结果丢掉。
 * 给了 `cache` 时先显示缓存、后台静默刷新(见 [LoadCacheOptions])。
 *
 *   const { value, reload } = useLoadable(() => bizApi.shop(id), [id], { key: `shop:${id}` });
 */
export function useLoadable<T>(
  load: () => Promise<T>,
  deps: DependencyList,
  cache?: LoadCacheOptions,
): { value: Loadable<T>; reload: () => void; set: (v: Loadable<T>) => void } {
  const key = cache?.key ?? null;
  const persist = cache?.persist === true;
  const [slot, setSlot] = useState<Slot<T>>(() => ({
    key,
    value: initial<T>(key),
  }));
  const slotRef = useRef(slot);
  slotRef.current = slot;
  const [tick, setTick] = useState(0);
  // 键变了(换了一条详情):当场换成新键的缓存或加载中,不把上一条的内容摆在新页上
  const value: Loadable<T> = slot.key === key ? slot.value : initial<T>(key);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const run = useCallback(load, deps);
  useEffect(() => {
    let alive = true;
    const from = cacheOwner();
    const prev = slotRef.current;
    let shown: boolean;
    if (key != null && prev.key === key && prev.value.kind === 'ready') {
      shown = true;
    } else {
      const v = initial<T>(key);
      shown = v.kind === 'ready';
      setSlot({ key, value: v });
    }
    if (key != null && !shown) {
      readCached<T>(key, persist).then(v => {
        if (alive && v !== undefined) {
          setSlot(cur =>
            cur.key === key && cur.value.kind !== 'ready'
              ? { key, value: ready(v) }
              : cur,
          );
        }
      });
    }
    settle(run()).then(v => {
      if (!alive) {
        return;
      }
      if (v.kind === 'ready') {
        if (key != null) {
          writeCached(key, v.value, persist, from);
        }
        setSlot({ key, value: v });
      } else {
        // 后台重取失败:摆着的(缓存或上次的)留着,只有什么都没有时才出错页
        setSlot(cur =>
          key != null && cur.key === key && cur.value.kind === 'ready'
            ? cur
            : { key, value: v },
        );
      }
    });
    return () => {
      alive = false;
    };
  }, [run, tick, key, persist]);
  const reload = useCallback(() => setTick(t => t + 1), []);
  const set = useCallback(
    (v: Loadable<T>) => {
      if (key != null && v.kind === 'ready') {
        writeCached(key, v.value, persist);
      }
      setSlot({ key, value: v });
    },
    [key, persist],
  );
  return { value, reload, set };
}

function initial<T>(key: string | null): Loadable<T> {
  if (key == null) {
    return loading;
  }
  const hit = peekCached<T>(key);
  return hit === undefined ? loading : ready(hit);
}
